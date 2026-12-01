package dev.jarvis.juke

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import java.util.Locale

/** Lee las respuestas en voz alta con el TextToSpeech de Android, por los altavoces del coche. */
class Voz(context: Context) {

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
            hablar(texto, despues)
        }
    }

    /** Dice el texto y llama a [despues] al acabar (en el hilo principal). */
    fun hablar(texto: String, despues: () -> Unit) {
        if (!lista) {
            pendiente = texto to despues
            return
        }
        alTerminar = despues
        audio.requestAudioFocus(foco)
        tts.speak(texto, TextToSpeech.QUEUE_FLUSH, null, "jarvis-${contador++}")
    }

    /** Corta lo que esté diciendo, sin llamar a la acción de después. */
    fun callar() {
        alTerminar = null
        pendiente = null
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
