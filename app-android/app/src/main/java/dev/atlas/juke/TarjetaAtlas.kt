@file:Suppress("DEPRECATION") // androidx.media: más sencilla que Media3 para una sesión sin reproductor

package dev.atlas.juke

import android.content.Context
import android.graphics.Bitmap
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Bundle
import android.support.v4.media.MediaBrowserCompat
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import android.util.Log
import androidx.annotation.DrawableRes
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toBitmap
import androidx.media.MediaBrowserServiceCompat

/**
 * Atlas en la tarjeta de música del lateral de Android Auto, mientras dura la conversación.
 *
 * Atlas se presenta también como app de música: al empezar la conversación pasa a ser "lo que
 * suena" (toma el foco de audio y Spotify se pausa) y la tarjeta del lateral cambia a Atlas, con
 * su estado y lo que has dicho. Al acabar suelta el foco: Spotify vuelve a sonar y recupera la
 * tarjeta. Waze no se mueve en ningún momento.
 */
object TarjetaAtlas {

    /** Botones de la tarjeta. */
    enum class Boton { HABLAR, PARAR, EMPEZAR }

    /** Lo que hacer al pulsar un botón de la tarjeta (lo pone la pantalla de Atlas). */
    var alPulsar: ((Boton) -> Unit)? = null

    private const val TAG = "AtlasTarjeta"
    private var sesion: MediaSessionCompat? = null
    private var foco: AudioFocusRequest? = null
    private var visible = false
    private val imagenes = HashMap<Int, Bitmap?>()

    fun sesion(context: Context): MediaSessionCompat =
        sesion ?: MediaSessionCompat(context.applicationContext, "Atlas").also { s ->
            s.setCallback(object : MediaSessionCompat.Callback() {
                override fun onPlay() = pulsar(Boton.EMPEZAR)
                override fun onPlayFromSearch(query: String?, extras: Bundle?) = pulsar(Boton.EMPEZAR)
                override fun onPause() = pulsar(Boton.PARAR)
                override fun onStop() = pulsar(Boton.PARAR)
                override fun onCustomAction(action: String, extras: Bundle?) =
                    pulsar(if (action == HABLAR) Boton.HABLAR else Boton.PARAR)
            })
            s.setPlaybackState(if (alPulsar == null) sinPantalla() else estado(PlaybackStateCompat.STATE_STOPPED))
            sesion = s
        }

    private fun pulsar(boton: Boton) {
        Log.i(TAG, "Pulsado $boton")
        val accion = alPulsar
        if (accion == null) {
            // Se ha entrado por la parte de música sin la pantalla de Atlas: los botones no
            // pueden hacer nada (el micro y la conversación viven en la pantalla). Se avisa.
            sesion?.setPlaybackState(sinPantalla())
            return
        }
        accion(boton)
    }

    /** Al abrir la parte de música: si no está la pantalla de Atlas, el aviso sale ya. */
    fun comprobarPantalla() {
        if (alPulsar == null && !visible) sesion?.setPlaybackState(sinPantalla())
    }

    /** Estado de error que Android Auto enseña en el reproductor, en vez de quedarse muerto. */
    private fun sinPantalla() = PlaybackStateCompat.Builder()
        .setState(PlaybackStateCompat.STATE_ERROR, 0, 0f)
        .setErrorMessage(PlaybackStateCompat.ERROR_CODE_APP_ERROR, "Abre Atlas desde su icono, no desde la música.")
        .setActions(PlaybackStateCompat.ACTION_PLAY)
        .build()

    /** Pone (o actualiza) a Atlas en la tarjeta del lateral. */
    fun mostrar(context: Context, titulo: String, subtitulo: String, @DrawableRes icono: Int) {
        val s = sesion(context)
        val imagen = imagenes.getOrPut(icono) { ContextCompat.getDrawable(context, icono)?.toBitmap(320, 320) }
        s.setMetadata(
            MediaMetadataCompat.Builder()
                .putString(MediaMetadataCompat.METADATA_KEY_TITLE, titulo)
                .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, subtitulo)
                .putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, imagen)
                .putBitmap(MediaMetadataCompat.METADATA_KEY_DISPLAY_ICON, imagen)
                .build(),
        )
        if (visible) return
        visible = true
        s.setPlaybackState(estado(PlaybackStateCompat.STATE_PLAYING))
        s.isActive = true
        // Foco de audio pasajero: Spotify se pausa ahora y vuelve a sonar al soltarlo.
        val f = foco ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            // Oyente propio para que Android no la confunda con las peticiones de la voz de Atlas.
            .setOnAudioFocusChangeListener { cambio -> Log.i(TAG, "Foco de la tarjeta: $cambio") }
            .build().also { foco = it }
        context.getSystemService(AudioManager::class.java).requestAudioFocus(f)
    }

    /** Fin de la conversación: Atlas suelta la tarjeta y Spotify vuelve. */
    fun quitar(context: Context) {
        if (!visible) return
        visible = false
        sesion?.let {
            it.setPlaybackState(estado(PlaybackStateCompat.STATE_STOPPED))
            it.isActive = false
        }
        foco?.let { context.getSystemService(AudioManager::class.java).abandonAudioFocusRequest(it) }
    }

    private const val HABLAR = "hablar"
    private const val PARAR = "parar"

    private fun estado(estado: Int) = PlaybackStateCompat.Builder()
        .setState(estado, 0, 1f)
        .setActions(
            PlaybackStateCompat.ACTION_PLAY or PlaybackStateCompat.ACTION_PAUSE or
                PlaybackStateCompat.ACTION_STOP or PlaybackStateCompat.ACTION_PLAY_FROM_SEARCH,
        )
        .addCustomAction(PlaybackStateCompat.CustomAction.Builder(HABLAR, "Hablar", R.drawable.ic_mic).build())
        .addCustomAction(PlaybackStateCompat.CustomAction.Builder(PARAR, "Parar", R.drawable.ic_estado_espera).build())
        .build()
}

/** La parte de "app de música" de Atlas: Android Auto la usa para encontrar su sesión. */
class AtlasMedia : MediaBrowserServiceCompat() {

    override fun onCreate() {
        super.onCreate()
        sessionToken = TarjetaAtlas.sesion(this).sessionToken
    }

    override fun onGetRoot(clientPackageName: String, clientUid: Int, rootHints: Bundle?): BrowserRoot {
        TarjetaAtlas.comprobarPantalla()
        return BrowserRoot("raiz", null)
    }

    override fun onLoadChildren(parentId: String, result: Result<MutableList<MediaBrowserCompat.MediaItem>>) {
        result.sendResult(mutableListOf())
    }
}
