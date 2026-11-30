package dev.jarvis.juke

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import androidx.annotation.DrawableRes
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.CarIcon
import androidx.car.app.model.Header
import androidx.car.app.model.MessageTemplate
import androidx.car.app.model.Template
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

/**
 * La única pantalla de Jarvis en el coche (diseño "B"): un icono grande que cambia con el estado,
 * el texto de lo que está pasando y dos botones, Hablar (o Listo mientras escucha) y Parar.
 * Al abrirse saluda y se pone a escuchar.
 *
 * Siempre es la misma plantilla (MessageTemplate) con la misma cabecera, para que Android Auto
 * trate cada cambio como un refresco de la pantalla y no como una pantalla nueva.
 */
class JarvisScreen(carContext: CarContext) : Screen(carContext), DefaultLifecycleObserver {

    private enum class Estado(@param:DrawableRes val icono: Int) {
        CONECTANDO(R.drawable.ic_estado_piensa),
        HABLANDO(R.drawable.ic_estado_habla),
        ESCUCHANDO(R.drawable.ic_estado_escucha),
        PENSANDO(R.drawable.ic_estado_piensa),
        ESPERANDO(R.drawable.ic_estado_espera),
    }

    private var estado = Estado.CONECTANDO

    /** Lo último que ha dicho Jarvis. */
    private var ultimaRespuesta = ""

    /** Lo último que has dicho tú. */
    private var ultimaPregunta = ""

    /** Sube cada vez que se pregunta o se pulsa Parar: una respuesta de una consulta anterior se descarta. */
    private var consulta = 0

    private val cliente = ClienteJarvis(BuildConfig.SERVIDOR_URL)
    private val voz = Voz(carContext)
    private val oido = Oido(carContext)

    init {
        lifecycle.addObserver(this)
    }

    override fun onCreate(owner: LifecycleOwner) {
        lifecycleScope.launch {
            try {
                decir(cliente.abrirSesion(), escucharDespues = true)
            } catch (e: ErrorServidor) {
                decir(e.message.orEmpty(), escucharDespues = false)
            }
        }
    }

    /**
     * Al irte a otra app (Waze, música…) Jarvis queda en segundo plano: termina de decir lo que
     * estaba diciendo, pero deja de escuchar para no tener el micro abierto sin que lo veas.
     */
    override fun onStop(owner: LifecycleOwner) {
        if (estado == Estado.ESCUCHANDO) {
            oido.cancelar()
            cambiar(Estado.ESPERANDO)
        }
    }

    override fun onDestroy(owner: LifecycleOwner) {
        oido.cancelar()
        voz.liberar()
    }

    override fun onGetTemplate(): Template {
        val mensaje = when (estado) {
            Estado.CONECTANDO -> "Conectando…"
            Estado.ESCUCHANDO -> "Te escucho…"
            Estado.PENSANDO -> "Pensando…\nTú: $ultimaPregunta"
            Estado.HABLANDO, Estado.ESPERANDO -> ultimaRespuesta.ifBlank { "Pulsa Hablar cuando quieras." }
        }

        val principal = Action.Builder()
            .setTitle(if (estado == Estado.ESCUCHANDO) "Listo" else "Hablar")
            .setIcon(icono(R.drawable.ic_mic))
            .setFlags(Action.FLAG_PRIMARY)
            .setOnClickListener { alPulsarHablar() }
            .build()

        val parar = Action.Builder()
            .setTitle("Parar")
            .setOnClickListener { alPulsarParar() }
            .build()

        val cabecera = Header.Builder()
            .setTitle("Jarvis")
            .setStartHeaderAction(Action.APP_ICON)
            .build()

        return MessageTemplate.Builder(mensaje)
            .setHeader(cabecera)
            .setIcon(icono(estado.icono))
            .addAction(principal)
            .addAction(parar)
            .build()
    }

    private fun icono(@DrawableRes id: Int): CarIcon =
        CarIcon.Builder(IconCompat.createWithResource(carContext, id)).build()

    private fun alPulsarHablar() {
        if (estado == Estado.ESCUCHANDO) {
            oido.parar() // ya has terminado: se procesa lo dicho
        } else {
            escuchar() // si está hablando o pensando, se le corta y te escucha
        }
    }

    /** Corta lo que esté haciendo (hablar, escuchar o esperar respuesta) y se queda esperando. */
    private fun alPulsarParar() {
        consulta++
        voz.callar()
        oido.cancelar()
        cambiar(Estado.ESPERANDO)
    }

    private fun cambiar(nuevo: Estado) {
        estado = nuevo
        invalidate()
    }

    private fun decir(texto: String, escucharDespues: Boolean) {
        ultimaRespuesta = texto
        cambiar(Estado.HABLANDO)
        voz.hablar(texto) {
            if (escucharDespues) escuchar() else cambiar(Estado.ESPERANDO)
        }
    }

    private fun escuchar() {
        consulta++
        voz.callar()
        if (tienePermisoMicro()) {
            escucharYa()
            return
        }
        // Android Auto pide el permiso en la pantalla del móvil.
        carContext.requestPermissions(listOf(Manifest.permission.RECORD_AUDIO)) { concedidos, _ ->
            if (Manifest.permission.RECORD_AUDIO in concedidos) {
                escucharYa()
            } else {
                decir("Necesito permiso para usar el micrófono.", escucharDespues = false)
            }
        }
    }

    @SuppressLint("MissingPermission") // comprobado en escuchar()
    private fun escucharYa() {
        cambiar(Estado.ESCUCHANDO)
        oido.escuchar { resultado ->
            when (resultado) {
                is Escucha.Texto -> preguntar(resultado.texto)
                Escucha.Nada -> cambiar(Estado.ESPERANDO)
                is Escucha.Fallo -> decir(resultado.motivo, escucharDespues = false)
            }
        }
    }

    private fun preguntar(texto: String) {
        ultimaPregunta = texto
        cambiar(Estado.PENSANDO)
        val miConsulta = ++consulta
        lifecycleScope.launch {
            val respuesta = try {
                cliente.enviar(texto)
            } catch (e: ErrorServidor) {
                e.message.orEmpty()
            }
            // Si mientras tanto has pulsado Parar o Hablar, esta respuesta ya no interesa.
            if (miConsulta == consulta) decir(respuesta, escucharDespues = false)
        }
    }

    private fun tienePermisoMicro() =
        ContextCompat.checkSelfPermission(carContext, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
}
