package dev.atlas.juke

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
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
 * Escucha una frase y la pasa a texto con el reconocimiento de Android.
 *
 * - Con la pantalla de Atlas delante usa el micrófono del coche (CarAudioRecord).
 * - En segundo plano (con Waze o Spotify delante), Android Auto no da el micrófono del coche, así
 *   que usa el del móvil, con un servicio en primer plano ([ServicioEscucha]) que lo permite.
 *
 * El audio se le pasa al reconocedor por una tubería (EXTRA_AUDIO_SOURCE, Android 13+). En ese
 * modo el reconocedor no decide cuándo has terminado de hablar: la frase acaba cuando se cierra la
 * tubería. Por eso aquí se detecta el silencio ([DetectorDeSilencio]) y se cierra.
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
    @Volatile
    private var turno = 0

    @Volatile
    private var grabando = false

    val escuchando: Boolean get() = alTerminar != null

    /** Si la escucha en curso usa el micrófono del coche (si no, el del móvil). */
    var conMicroDelCoche = false
        private set

    /**
     * Empieza a escuchar. [alTerminar] se llama una sola vez, en el hilo principal.
     * [microDelCoche]: true con la pantalla de Atlas delante. [sinVozMs]: si no hablas en ese
     * tiempo, deja de escuchar.
     */
    @RequiresPermission(Manifest.permission.RECORD_AUDIO)
    fun escuchar(microDelCoche: Boolean, sinVozMs: Long, alTerminar: (Escucha) -> Unit) {
        if (escuchando) return
        if (!SpeechRecognizer.isRecognitionAvailable(carContext)) {
            alTerminar(Escucha.Fallo("El reconocimiento de voz no está disponible en el móvil."))
            return
        }

        val fuente: FuenteAudio = if (microDelCoche) {
            try {
                MicroDelCoche(CarAudioRecord.create(carContext))
            } catch (e: Exception) {
                Log.e(TAG, "No se pudo abrir el micrófono del coche", e)
                alTerminar(Escucha.Fallo("No puedo abrir el micrófono del coche."))
                return
            }
        } else {
            ServicioEscucha.arrancar(carContext)
            MicroDelMovil(carContext)
        }
        conMicroDelCoche = microDelCoche

        this.alTerminar = alTerminar
        trozos.clear()
        val miTurno = ++turno
        audio.requestAudioFocus(foco)

        val (extremoLectura, extremoEscritura) = ParcelFileDescriptor.createPipe()
        lectura = extremoLectura

        val r = SpeechRecognizer.createSpeechRecognizer(carContext)
        reconocedor = r
        r.setRecognitionListener(oyente(miTurno))
        r.startListening(
            Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "es-ES")
                // Que entienda "Atlas" en vez de "a las" y parecidos.
                putExtra(RecognizerIntent.EXTRA_BIASING_STRINGS, arrayListOf("Atlas"))
                putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, extremoLectura)
                putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, FRECUENCIA)
                // Sesión por segmentos: termina cuando se cierra el audio que le pasamos.
                putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_AUDIO_SOURCE)
            },
        )

        grabando = true
        thread(name = "atlas-micro") { grabar(fuente, extremoEscritura, miTurno, sinVozMs) }
    }

    /** Deja de escuchar ya; lo dicho hasta ahora se reconoce igualmente. */
    fun parar() {
        grabando = false
    }

    /** Cancela sin devolver resultado. */
    fun cancelar() {
        grabando = false
        alTerminar = null
        turno++ // la espera de resultado del turno cancelado ya no hace nada
        limpiar()
    }

    private fun grabar(fuente: FuenteAudio, escritura: ParcelFileDescriptor, miTurno: Int, sinVozMs: Long) {
        val salida = ParcelFileDescriptor.AutoCloseOutputStream(escritura)
        val buffer = ByteArray(CarAudioRecord.AUDIO_CONTENT_BUFFER_SIZE)
        val detector = DetectorDeSilencio(sinVozMs)
        var total = 0L
        var motivo = "parado"
        try {
            fuente.empezar()
            Log.i(TAG, "Micro abierto (${fuente.nombre})")
            // Se para al cancelar o al empezar otra escucha (cambia el turno).
            while (grabando && turno == miTurno) {
                val leidos = fuente.leer(buffer)
                if (leidos < 0) {
                    motivo = "se ha cerrado el micro ($leidos)"
                    break
                }
                total += leidos
                salida.write(buffer, 0, leidos)
                if (detector.haTerminado(buffer, leidos)) {
                    motivo = "silencio o tope"
                    break
                }
            }
        } catch (e: Exception) {
            motivo = "error: ${e.javaClass.simpleName}: ${e.message}"
            Log.w(TAG, "Error grabando", e)
        } finally {
            Log.i(
                TAG,
                "Micro cerrado (${fuente.nombre}, $motivo): ${total * 1000 / 2 / FRECUENCIA} ms, " +
                    "volumen máximo ${detector.volumenMaximo.toInt()}, voz ${detector.huboVoz}",
            )
            grabando = false
            runCatching { fuente.parar() }
            runCatching { salida.close() } // al cerrar, el reconocedor da el resultado
            // Por si el reconocedor no contesta tras cerrar el audio.
            principal.postDelayed({ if (turno == miTurno) terminar(resultado()) }, ESPERA_RESULTADO_MS)
        }
    }

    /**
     * Oyente de un turno: lo que llegue de un reconocedor de un turno anterior (cancelado al
     * pasar al micro del móvil, por ejemplo) se ignora, para que no corte la escucha nueva.
     */
    private fun oyente(miTurno: Int) = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onPartialResults(partialResults: Bundle?) {}
        override fun onEvent(eventType: Int, params: Bundle?) {}

        override fun onSegmentResults(segmentResults: Bundle) {
            if (turno != miTurno) return
            mejorTexto(segmentResults)?.let { trozos += it }
        }

        override fun onEndOfSegmentedSession() {
            if (turno == miTurno) terminar(resultado())
        }

        override fun onResults(results: Bundle?) {
            if (turno != miTurno) return
            mejorTexto(results)?.let { trozos += it }
            terminar(resultado())
        }

        override fun onError(error: Int) {
            if (turno != miTurno) {
                Log.i(TAG, "Error del reconocedor de un turno anterior, ignorado: $error")
                return
            }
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
        const val TAG = "AtlasOido"
        const val ESPERA_RESULTADO_MS = 8_000L

        /** Las dos fuentes dan PCM de 16 bits, mono, a 16 kHz. */
        const val FRECUENCIA = CarAudioRecord.AUDIO_CONTENT_SAMPLING_RATE
    }
}

/** De dónde sale el audio: el micro del coche o el del móvil. Todo en el hilo de grabación. */
private interface FuenteAudio {
    val nombre: String
    fun empezar()
    fun leer(buffer: ByteArray): Int
    fun parar()
}

private class MicroDelCoche(private val micro: CarAudioRecord) : FuenteAudio {
    override val nombre = "coche"
    override fun empezar() = micro.startRecording()
    override fun leer(buffer: ByteArray) = micro.read(buffer, 0, buffer.size)
    override fun parar() = micro.stopRecording()
}

/** Micro del móvil. Se crea en el hilo de grabación cuando [ServicioEscucha] ya está en marcha. */
private class MicroDelMovil(private val context: Context) : FuenteAudio {
    override val nombre = "móvil"
    private var micro: AudioRecord? = null

    @SuppressLint("MissingPermission") // el permiso se comprueba antes de escuchar
    override fun empezar() {
        // Android solo deja usar el micro en segundo plano con el servicio ya en primer plano.
        ServicioEscucha.esperarListo(2_000)
        val minimo = AudioRecord.getMinBufferSize(
            CarAudioRecord.AUDIO_CONTENT_SAMPLING_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
        )
        val m = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION, CarAudioRecord.AUDIO_CONTENT_SAMPLING_RATE,
            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
            max(minimo, CarAudioRecord.AUDIO_CONTENT_BUFFER_SIZE) * 2,
        )
        micro = m
        m.startRecording()
    }

    override fun leer(buffer: ByteArray) = micro?.read(buffer, 0, buffer.size) ?: -1

    override fun parar() {
        micro?.let {
            runCatching { it.stop() }
            it.release()
        }
        micro = null
        ServicioEscucha.parar(context)
    }
}

/**
 * Decide cuándo has terminado de hablar mirando el volumen del audio (PCM 16 bits, 16 kHz).
 * Estima el ruido de fondo antes de que hables y considera voz lo que lo supera con claridad.
 */
private class DetectorDeSilencio(private val sinVozMs: Long) {
    private var muestras = 0L
    private var hayVoz = false
    private var ultimaVozMs = 0L
    private var ruido = 300.0

    // Para el registro: si todo llega a 0, no está llegando audio.
    var volumenMaximo = 0.0
        private set
    val huboVoz get() = hayVoz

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
        volumenMaximo = max(volumenMaximo, volumen)

        muestras += n
        val ahoraMs = muestras * 1000 / CarAudioRecord.AUDIO_CONTENT_SAMPLING_RATE

        if (volumen > max(UMBRAL_MINIMO, ruido * FACTOR_VOZ)) {
            hayVoz = true
            ultimaVozMs = ahoraMs
        } else if (!hayVoz) {
            ruido = ruido * 0.95 + volumen * 0.05
        }

        return ahoraMs > MAXIMO_MS ||
            (!hayVoz && ahoraMs > sinVozMs) ||
            (hayVoz && ahoraMs - ultimaVozMs > SILENCIO_FINAL_MS)
    }

    companion object {
        const val UMBRAL_MINIMO = 600.0
        const val FACTOR_VOZ = 3.0
        const val SILENCIO_FINAL_MS = 1_300L // silencio tras hablar que da la frase por terminada
        const val MAXIMO_MS = 20_000L // tope de una frase
    }
}
