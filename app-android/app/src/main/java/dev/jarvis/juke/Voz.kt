package dev.jarvis.juke

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale

/**
 * Dice las respuestas en voz alta por los altavoces del coche: con la voz de Google (el MP3 que
 * manda el servidor) si la hay, y si no con el TextToSpeech de Android.
 */
class Voz(
    private val context: Context,
    private val ambito: CoroutineScope,
    /** Pide al servidor el MP3 de un texto con la voz de Google; null si no se puede. */
    private val sintetizar: suspend (String) -> ByteArray?,
) {

    private val principal = Handler(Looper.getMainLooper())
    private val audio = context.getSystemService(AudioManager::class.java)

    private val atributos = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANT)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    // MAY_DUCK: si suena música, baja el volumen mientras habla Jarvis en vez de pararla.
    // Con oyente propio: sin él, Android la confunde con la petición de la tarjeta del lateral
    // (mismo identificador) y al soltar esta se soltaba también aquella.
    private val foco = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        .setAudioAttributes(atributos)
        .setOnAudioFocusChangeListener { }
        .build()

    private var lista = false
    private var pendiente: Pair<String, () -> Unit>? = null
    private var alTerminar: (() -> Unit)? = null
    private var contador = 0
    private var reproductor: MediaPlayer? = null

    /** Sube al callar o al decir otra cosa: un audio que llega tarde ya no suena. */
    private var generacion = 0
    private var fichero: File? = null

    private val tts: TextToSpeech = TextToSpeech(context) { estado ->
        principal.post { alIniciar(estado == TextToSpeech.SUCCESS) }
    }

    private fun alIniciar(ok: Boolean) {
        if (!ok) {
            Log.e(TAG, "No se pudo iniciar el TextToSpeech")
            pendiente?.second?.invoke()
            pendiente = null
            return
        }
        val idioma = tts.setLanguage(Locale.forLanguageTag("es-ES"))
        if (idioma < TextToSpeech.LANG_AVAILABLE) Log.w(TAG, "Voz en castellano no disponible: $idioma")
        tts.setAudioAttributes(atributos)
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) {
                principal.post { terminar() }
            }
            @Deprecated("Obligatorio en la clase base")
            override fun onError(utteranceId: String?) {
                principal.post { terminar() }
            }
        })
        lista = true
        pendiente?.let { (texto, despues) ->
            pendiente = null
            decirYa(texto, despues, null)
        }
    }

    /**
     * Dice el texto y llama a [despues] al acabar (en el hilo principal). Con [audio] (MP3 de la
     * voz de Google) lo reproduce; si no hay o falla, usa la voz del móvil.
     */
    fun hablar(texto: String, despues: () -> Unit, audio: ByteArray? = null) {
        pararReproductor()
        if (lista) tts.stop() // como antes con QUEUE_FLUSH: lo nuevo corta lo anterior
        val miGeneracion = ++generacion
        if (audio != null) {
            decirYa(texto, despues, audio)
            return
        }
        // Frases del propio móvil ("Dime.", los mensajes que te lee): se pide el audio al servidor.
        alTerminar = despues
        ambito.launch {
            val mp3 = sintetizar(texto)
            if (miGeneracion == generacion) decirYa(texto, despues, mp3)
        }
    }

    private fun decirYa(texto: String, despues: () -> Unit, mp3: ByteArray?) {
        if (mp3 != null && reproducir(texto, mp3, despues)) return
        if (!lista) {
            pendiente = texto to despues
            return
        }
        alTerminar = despues
        audio.requestAudioFocus(foco)
        tts.speak(texto, TextToSpeech.QUEUE_FLUSH, null, "jarvis-${contador++}")
    }

    private fun reproducir(texto: String, mp3: ByteArray, despues: () -> Unit): Boolean = try {
        val f = File(context.cacheDir, "voz-${contador++}.mp3").apply { writeBytes(mp3) }
        fichero = f
        alTerminar = despues
        reproductor = MediaPlayer().apply {
            setAudioAttributes(atributos)
            setDataSource(f.path)
            setOnPreparedListener { it.start() }
            setOnCompletionListener {
                pararReproductor()
                terminar()
            }
            setOnErrorListener { _, que, extra ->
                Log.w(TAG, "No se pudo reproducir la voz de Google ($que, $extra): voz del móvil")
                val luego = alTerminar ?: {}
                pararReproductor()
                decirYa(texto, luego, null)
                true
            }
        }
        audio.requestAudioFocus(foco)
        reproductor?.prepareAsync()
        true
    } catch (e: Exception) {
        Log.w(TAG, "No se pudo preparar la voz de Google", e)
        pararReproductor()
        false
    }

    private fun pararReproductor() {
        reproductor?.let {
            runCatching { it.stop() }
            it.release()
        }
        reproductor = null
        fichero?.delete()
        fichero = null
    }

    /** Corta lo que esté diciendo, sin llamar a la acción de después. */
    fun callar() {
        generacion++
        alTerminar = null
        pendiente = null
        pararReproductor()
        if (lista) tts.stop()
        audio.abandonAudioFocusRequest(foco)
    }

    fun liberar() {
        callar()
        tts.shutdown()
    }

    private fun terminar() {
        audio.abandonAudioFocusRequest(foco)
        val despues = alTerminar
        alTerminar = null
        despues?.invoke()
    }

    private companion object {
        const val TAG = "JarvisVoz"
    }
}
