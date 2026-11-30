package dev.jarvis.juke

import android.Manifest
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import androidx.annotation.RequiresPermission
import androidx.car.app.CarContext
import androidx.car.app.media.CarAudioRecord
import kotlin.concurrent.thread
import kotlin.math.max
import kotlin.math.sqrt

/** Resultado de escuchar una frase. */
sealed interface Escucha {
    data class Texto(val texto: String) : Escucha
    data object Nada : Escucha
    data class Fallo(val motivo: String) : Escucha
}

/**
 * Escucha por el micrófono del coche (CarAudioRecord) y pasa la voz a texto con el
 * reconocimiento de Android.
 *
 * El audio del coche se le pasa al reconocedor por una tubería (EXTRA_AUDIO_SOURCE, Android 13+).
 * En ese modo el reconocedor no decide cuándo has terminado de hablar: la frase acaba cuando se
 * cierra la tubería. Por eso aquí se detecta el silencio ([DetectorDeSilencio]) y se cierra.
 */
class Oido(private val carContext: CarContext) {

    private val principal = Handler(Looper.getMainLooper())
    private val audio = carContext.getSystemService(AudioManager::class.java)

    private val atributos = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANT)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    private val foco = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
        .setAudioAttributes(atributos)
        .setOnAudioFocusChangeListener { cambio ->
            if (cambio == AudioManager.AUDIOFOCUS_LOSS) parar()
        }
        .build()

    private var reconocedor: SpeechRecognizer? = null
    private var lectura: ParcelFileDescriptor? = null
    private var alTerminar: ((Escucha) -> Unit)? = null
    private val trozos = mutableListOf<String>()
    private var turno = 0

    @Volatile
    private var grabando = false

    val escuchando: Boolean get() = alTerminar != null

    /** Empieza a escuchar. [alTerminar] se llama una sola vez, en el hilo principal. */
    @RequiresPermission(Manifest.permission.RECORD_AUDIO)
    fun escuchar(alTerminar: (Escucha) -> Unit) {
        if (escuchando) return
        if (!SpeechRecognizer.isRecognitionAvailable(carContext)) {
            alTerminar(Escucha.Fallo("El reconocimiento de voz no está disponible en el móvil."))
            return
        }

        val micro = try {
            CarAudioRecord.create(carContext)
        } catch (e: Exception) {
            Log.e(TAG, "No se pudo abrir el micrófono del coche", e)
            alTerminar(Escucha.Fallo("No puedo abrir el micrófono del coche."))
            return
        }

        this.alTerminar = alTerminar
        trozos.clear()
        val miTurno = ++turno
        audio.requestAudioFocus(foco)

        val (extremoLectura, extremoEscritura) = ParcelFileDescriptor.createPipe()
        lectura = extremoLectura

        val r = SpeechRecognizer.createSpeechRecognizer(carContext)
        reconocedor = r
        r.setRecognitionListener(oyente)
        r.startListening(
            Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "es-ES")
                putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, extremoLectura)
                putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                putExtra(
                    RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE,
                    CarAudioRecord.AUDIO_CONTENT_SAMPLING_RATE,
                )
                // Sesión por segmentos: termina cuando se cierra el audio que le pasamos.
                putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_AUDIO_SOURCE)
            },
        )

        grabando = true
        thread(name = "jarvis-micro") { grabar(micro, extremoEscritura, miTurno) }
    }

    /** Deja de escuchar ya; lo dicho hasta ahora se reconoce igualmente. */
    fun parar() {
        grabando = false
    }

    /** Cancela sin devolver resultado (al cerrar la app). */
    fun cancelar() {
        grabando = false
        alTerminar = null
        turno++ // la espera de resultado del turno cancelado ya no hace nada
        limpiar()
    }

    private fun grabar(micro: CarAudioRecord, escritura: ParcelFileDescriptor, miTurno: Int) {
        val salida = ParcelFileDescriptor.AutoCloseOutputStream(escritura)
        val buffer = ByteArray(CarAudioRecord.AUDIO_CONTENT_BUFFER_SIZE)
        val detector = DetectorDeSilencio()
        try {
            micro.startRecording()
            while (grabando) {
                val leidos = micro.read(buffer, 0, buffer.size)
                if (leidos < 0) break // se ha cerrado el micro desde la pantalla del coche
                salida.write(buffer, 0, leidos)
                if (detector.haTerminado(buffer, leidos)) break
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error grabando", e)
        } finally {
            grabando = false
            runCatching { micro.stopRecording() }
            runCatching { salida.close() } // al cerrar, el reconocedor da el resultado
            // Por si el reconocedor no contesta tras cerrar el audio.
            principal.postDelayed({ if (turno == miTurno) terminar(resultado()) }, ESPERA_RESULTADO_MS)
        }
    }

    private val oyente = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onPartialResults(partialResults: Bundle?) {}
        override fun onEvent(eventType: Int, params: Bundle?) {}

        override fun onSegmentResults(segmentResults: Bundle) {
            mejorTexto(segmentResults)?.let { trozos += it }
        }

        override fun onEndOfSegmentedSession() {
            terminar(resultado())
        }

        override fun onResults(results: Bundle?) {
            mejorTexto(results)?.let { trozos += it }
            terminar(resultado())
        }

        override fun onError(error: Int) {
            Log.w(TAG, "Error del reconocedor: $error")
            terminar(
                when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> resultado()
                    else -> if (trozos.isNotEmpty()) resultado()
                    else Escucha.Fallo("El reconocimiento de voz ha fallado.")
                },
            )
        }
    }

    private fun mejorTexto(resultados: Bundle?): String? =
        resultados?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            ?.firstOrNull()
            ?.trim()
            ?.takeIf { it.isNotEmpty() }

    private fun resultado(): Escucha =
        if (trozos.isEmpty()) Escucha.Nada else Escucha.Texto(trozos.joinToString(" "))

    private fun terminar(resultado: Escucha) {
        val callback = alTerminar ?: return
        alTerminar = null
        turno++
        grabando = false
        limpiar()
        callback(resultado)
    }

    private fun limpiar() {
        reconocedor?.let {
            runCatching { it.cancel() }
            it.destroy()
        }
        reconocedor = null
        runCatching { lectura?.close() }
        lectura = null
        audio.abandonAudioFocusRequest(foco)
    }

    private companion object {
        const val TAG = "JarvisOido"
        const val ESPERA_RESULTADO_MS = 8_000L
    }
}

/**
 * Decide cuándo has terminado de hablar mirando el volumen del audio (PCM 16 bits, 16 kHz).
 * Estima el ruido de fondo antes de que hables y considera voz lo que lo supera con claridad.
 */
private class DetectorDeSilencio {
    private var muestras = 0L
    private var hayVoz = false
    private var ultimaVozMs = 0L
    private var ruido = 300.0

    /** Devuelve true cuando hay que dejar de escuchar. */
    fun haTerminado(buffer: ByteArray, bytes: Int): Boolean {
        val n = bytes / 2
        if (n == 0) return false
        var suma = 0.0
        for (i in 0 until n) {
            val s = ((buffer[2 * i + 1].toInt() shl 8) or (buffer[2 * i].toInt() and 0xFF)).toShort().toDouble()
            suma += s * s
        }
        val volumen = sqrt(suma / n)

        muestras += n
        val ahoraMs = muestras * 1000 / CarAudioRecord.AUDIO_CONTENT_SAMPLING_RATE

        if (volumen > max(UMBRAL_MINIMO, ruido * FACTOR_VOZ)) {
            hayVoz = true
            ultimaVozMs = ahoraMs
        } else if (!hayVoz) {
            ruido = ruido * 0.95 + volumen * 0.05
        }

        return ahoraMs > MAXIMO_MS ||
            (!hayVoz && ahoraMs > SIN_VOZ_MS) ||
            (hayVoz && ahoraMs - ultimaVozMs > SILENCIO_FINAL_MS)
    }

    companion object {
        const val UMBRAL_MINIMO = 600.0
        const val FACTOR_VOZ = 3.0
        const val SILENCIO_FINAL_MS = 1_300L // silencio tras hablar que da la frase por terminada
        const val SIN_VOZ_MS = 7_000L // si no dices nada en este tiempo, deja de escuchar
        const val MAXIMO_MS = 20_000L // tope de una frase
    }
}
