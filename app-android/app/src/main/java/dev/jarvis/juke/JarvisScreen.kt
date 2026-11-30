package dev.jarvis.juke

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.CarIcon
import androidx.car.app.model.Pane
import androidx.car.app.model.PaneTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

/**
 * La única pantalla de Jarvis en el coche: muestra qué está haciendo y lo último que se ha dicho,
 * con un botón para hablar. Al abrirse saluda y se pone a escuchar.
 *
 * La estructura de la plantilla (título, una fila y un botón) no cambia nunca: así Android Auto
 * trata cada cambio como un refresco de la misma pantalla y no como una pantalla nueva.
 */
class JarvisScreen(carContext: CarContext) : Screen(carContext), DefaultLifecycleObserver {

    private enum class Estado(val texto: String) {
        CONECTANDO("Conectando…"),
        HABLANDO("Jarvis"),
        ESCUCHANDO("Te escucho…"),
        PENSANDO("Pensando…"),
        ESPERANDO("Pulsa Hablar para seguir"),
    }

    private var estado = Estado.CONECTANDO
    private var ultimoTexto = ""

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

    override fun onDestroy(owner: LifecycleOwner) {
        oido.cancelar()
        voz.liberar()
    }

    override fun onGetTemplate(): Template {
        val fila = Row.Builder().setTitle(estado.texto)
        if (ultimoTexto.isNotBlank()) fila.addText(ultimoTexto)

        val hablar = Action.Builder()
            .setTitle("Hablar")
            .setIcon(
                CarIcon.Builder(IconCompat.createWithResource(carContext, R.drawable.ic_mic)).build(),
            )
            .setFlags(Action.FLAG_PRIMARY)
            .setOnClickListener { alPulsarHablar() }
            .build()

        val panel = Pane.Builder()
            .addRow(fila.build())
            .addAction(hablar)
            .build()

        return PaneTemplate.Builder(panel)
            .setTitle("Jarvis")
            .setHeaderAction(Action.APP_ICON)
            .build()
    }

    private fun alPulsarHablar() {
        when (estado) {
            Estado.ESCUCHANDO -> oido.parar() // ya has terminado: se procesa lo dicho
            Estado.PENSANDO -> Unit // espera a la respuesta
            else -> escuchar() // si está hablando, se le corta y te escucha
        }
    }

    private fun cambiar(nuevo: Estado) {
        estado = nuevo
        invalidate()
    }

    private fun decir(texto: String, escucharDespues: Boolean) {
        ultimoTexto = texto
        cambiar(Estado.HABLANDO)
        voz.hablar(texto) {
            if (escucharDespues) escuchar() else cambiar(Estado.ESPERANDO)
        }
    }

    private fun escuchar() {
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
        ultimoTexto = "Tú: $texto"
        cambiar(Estado.PENSANDO)
        lifecycleScope.launch {
            val respuesta = try {
                cliente.enviar(texto)
            } catch (e: ErrorServidor) {
                e.message.orEmpty()
            }
            decir(respuesta, escucharDespues = false)
        }
    }

    private fun tienePermisoMicro() =
        ContextCompat.checkSelfPermission(carContext, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
}
