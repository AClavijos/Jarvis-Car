package dev.atlas.juke

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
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
import androidx.core.net.toUri
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * La pantalla de Atlas en el coche (diseño "B") y el modo conversación.
 *
 * Conversación: después de cada respuesta Atlas vuelve a escucharte, hasta que te despides
 * ("gracias gordito", "ya está"…), pasan 15 segundos sin que digas nada o pulsas Parar.
 * Mientras dura, Atlas ocupa la tarjeta de música del lateral ([TarjetaAtlas]) y Spotify se
 * pausa; al acabar, Spotify vuelve. Así se puede hablar con Waze delante.
 *
 * Micrófono: con esta pantalla delante, el del coche; en segundo plano, el del móvil (Android
 * Auto no da el del coche a una app que no está en pantalla).
 *
 * Además ejecuta lo que pide el servidor (navegación, contestar mensajes), lee en voz alta los
 * mensajes que llegan y pide confirmación antes de enviar una respuesta.
 */
class AtlasScreen(carContext: CarContext) : Screen(carContext), DefaultLifecycleObserver {

    private enum class Estado(@param:DrawableRes val icono: Int, val nombre: String) {
        CONECTANDO(R.drawable.ic_estado_piensa, "Conectando…"),
        HABLANDO(R.drawable.ic_estado_habla, "Atlas"),
        ESCUCHANDO(R.drawable.ic_estado_escucha, "Te escucho…"),
        PENSANDO(R.drawable.ic_estado_piensa, "Pensando…"),
        ESPERANDO(R.drawable.ic_estado_espera, "Atlas"),
    }

    /** Un mensaje preparado que espera tu sí antes de enviarse. */
    private data class Envio(val conv: Conversacion, val texto: String)

    private var estado = Estado.CONECTANDO

    /** Si estamos en una conversación (Atlas vuelve a escuchar tras cada respuesta). */
    private var enConversacion = false

    /** Lo último que ha dicho Atlas. */
    private var ultimaRespuesta = ""

    /** Lo último que has dicho tú. */
    private var ultimaPregunta = ""

    /** Sube cada vez que se pregunta o se pulsa Parar: una respuesta de una consulta anterior se descarta. */
    private var consulta = 0

    /** Respuesta a un mensaje esperando confirmación. */
    private var porConfirmar: Envio? = null

    /** Mensajes recibidos pendientes de leer; el booleano dice si después hay que escucharte. */
    private val avisos = ArrayDeque<Pair<String, Boolean>>()

    private val principal = Handler(Looper.getMainLooper())
    private val cliente = ClienteAtlas(BuildConfig.SERVIDOR_URL)
    private val voz = Voz(carContext, lifecycleScope, cliente::voz)
    private val oido = Oido(carContext)
    private val alLlegar: (Conversacion, List<MensajeRecibido>) -> Unit = ::alLlegarMensajes
    private val alPulsarTarjeta: (TarjetaAtlas.Boton) -> Unit = ::alPulsarTarjeta

    init {
        lifecycle.addObserver(this)
    }

    /**
     * PRUEBA (solo versión de depuración): manda a la navegación la URI que llegue por adb.
     * `adb shell am broadcast -a dev.atlas.juke.PRUEBA_NAVEGAR --es uri "geo:0,0?q=..."`
     */
    private val pruebaNavegar = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val uri = intent.getStringExtra("uri") ?: return
            Log.i(TAG, "PRUEBA navegar con $uri")
            try {
                carContext.startCarApp(Intent(CarContext.ACTION_NAVIGATE, uri.toUri()))
            } catch (e: Exception) {
                Log.w(TAG, "PRUEBA: no se pudo", e)
            }
        }
    }

    override fun onCreate(owner: LifecycleOwner) {
        if (BuildConfig.DEBUG) {
            ContextCompat.registerReceiver(
                carContext, pruebaNavegar, IntentFilter(PRUEBA_NAVEGAR), ContextCompat.RECEIVER_EXPORTED,
            )
        }
        val mensajesDe = Buzon.empezar()
        Buzon.alLlegar = alLlegar
        TarjetaAtlas.alPulsar = alPulsarTarjeta
        lifecycleScope.launch {
            delay(MARGEN_AL_ABRIR_MS)
            try {
                // Para el tiempo del saludo vale una posición vieja: no hace falta esperar al GPS.
                val saludo = cliente.abrirSesion(Ubicacion.ultima(carContext, Long.MAX_VALUE), mensajesDe)
                var texto = saludo.texto
                if (!Buzon.tieneAcceso(carContext)) texto += " Me falta el acceso a las notificaciones."
                enConversacion = true
                // y después te escucha: empieza la conversación
                decir(texto, audio = saludo.audio.takeIf { texto == saludo.texto })
            } catch (e: ErrorServidor) {
                decir(e.message.orEmpty())
            }
        }
    }

    /** Al volver a la pantalla de Atlas (tocando su icono, o desde Waze), te escucha. */
    override fun onStart(owner: LifecycleOwner) {
        Log.i(TAG, "Pantalla de Atlas delante (estado $estado, conversación $enConversacion)")
        alAbrir()
    }

    /**
     * Atlas se abre o vuelve a primer plano: si no está ya en una conversación, dice "Dime" y te
     * escucha. Con un pequeño margen para que el asistente de Google suelte el micro si ha sido
     * él quien lo ha abierto.
     */
    fun alAbrir() {
        if (enConversacion || estado != Estado.ESPERANDO) return
        val miConsulta = consulta
        principal.postDelayed({
            if (!enConversacion && estado == Estado.ESPERANDO && miConsulta == consulta) {
                enConversacion = true
                decir("Dime.") // y después te escucha
            }
        }, MARGEN_AL_ABRIR_MS)
    }

    /**
     * Al irte a otra app, Android Auto cierra el micro del coche. Si estaba escuchando, sigue
     * escuchando con el del móvil.
     */
    override fun onStop(owner: LifecycleOwner) {
        if (estado == Estado.ESCUCHANDO && oido.conMicroDelCoche) {
            Log.i(TAG, "A segundo plano escuchando: se pasa al micro del móvil")
            oido.cancelar()
            escucharYa(reintentar = true)
        }
    }

    override fun onDestroy(owner: LifecycleOwner) {
        if (BuildConfig.DEBUG) carContext.unregisterReceiver(pruebaNavegar)
        if (Buzon.alLlegar === alLlegar) Buzon.alLlegar = null
        if (TarjetaAtlas.alPulsar === alPulsarTarjeta) TarjetaAtlas.alPulsar = null
        TarjetaAtlas.quitar(carContext)
        oido.cancelar()
        voz.liberar()
    }

    override fun onGetTemplate(): Template {
        val envio = porConfirmar
        val mensaje = when {
            envio != null && estado == Estado.ESCUCHANDO -> "¿Lo envío?\nA ${envio.conv.chat}: «${envio.texto}»"
            estado == Estado.CONECTANDO -> "Conectando…"
            estado == Estado.ESCUCHANDO -> "Te escucho…"
            estado == Estado.PENSANDO -> "Pensando…\nTú: $ultimaPregunta"
            else -> ultimaRespuesta.ifBlank { "Pulsa Hablar cuando quieras." }
        }

        val (principal, secundaria) = if (envio != null) {
            boton("Enviar", primario = true) { alResolverEnvio(enviar = true) } to
                boton("No enviar") { alResolverEnvio(enviar = false) }
        } else {
            boton(
                if (estado == Estado.ESCUCHANDO) "Listo" else "Hablar",
                primario = true,
                dibujo = R.drawable.ic_mic,
            ) { alPulsarHablar() } to boton("Parar") { alPulsarParar() }
        }

        val cabecera = Header.Builder()
            .setTitle("Atlas")
            .setStartHeaderAction(Action.APP_ICON)
            .build()

        return MessageTemplate.Builder(mensaje)
            .setHeader(cabecera)
            .setIcon(icono(estado.icono))
            .addAction(principal)
            .addAction(secundaria)
            .build()
    }

    private fun boton(
        titulo: String,
        primario: Boolean = false,
        @DrawableRes dibujo: Int? = null,
        alPulsar: () -> Unit,
    ): Action =
        Action.Builder()
            .setTitle(titulo)
            .apply {
                dibujo?.let { setIcon(icono(it)) }
                if (primario) setFlags(Action.FLAG_PRIMARY)
            }
            .setOnClickListener { alPulsar() }
            .build()

    private fun icono(@DrawableRes id: Int): CarIcon =
        CarIcon.Builder(IconCompat.createWithResource(carContext, id)).build()

    // ---------- Botones (pantalla y tarjeta del lateral) ----------

    private fun alPulsarHablar() {
        if (estado == Estado.ESCUCHANDO) {
            oido.parar() // ya has terminado: se procesa lo dicho
        } else {
            escuchar() // si está hablando o pensando, se le corta y te escucha
        }
    }

    /** Corta lo que esté haciendo y termina la conversación. */
    private fun alPulsarParar() {
        consulta++
        voz.callar()
        oido.cancelar()
        porConfirmar = null
        avisos.clear()
        terminarConversacion()
    }

    private fun alPulsarTarjeta(boton: TarjetaAtlas.Boton) {
        when (boton) {
            TarjetaAtlas.Boton.HABLAR -> alPulsarHablar()
            TarjetaAtlas.Boton.PARAR -> alPulsarParar()
            TarjetaAtlas.Boton.EMPEZAR -> if (!enConversacion) escuchar()
        }
    }

    private fun alResolverEnvio(enviar: Boolean) {
        consulta++
        voz.callar()
        oido.cancelar()
        if (enviar) enviarRespuesta() else cancelarEnvio("Vale, no lo mando.")
    }

    // ---------- Estados y conversación ----------

    private fun cambiar(nuevo: Estado) {
        estado = nuevo
        invalidate()
        if (enConversacion) actualizarTarjeta()
    }

    /** La tarjeta del lateral: el estado y, como mucho, lo que has dicho tú. */
    private fun actualizarTarjeta() {
        val titulo = if (porConfirmar != null && estado == Estado.ESCUCHANDO) "¿Lo envío?" else estado.nombre
        val subtitulo = if (ultimaPregunta.isNotBlank() && estado != Estado.ESCUCHANDO) "Tú: $ultimaPregunta" else "Atlas"
        TarjetaAtlas.mostrar(carContext, titulo, subtitulo, estado.icono)
    }

    private fun terminarConversacion() {
        enConversacion = false
        ultimaPregunta = ""
        TarjetaAtlas.quitar(carContext)
        cambiar(Estado.ESPERANDO)
    }

    /** Dice el texto y, al acabar, hace [despues] (por defecto, seguir con la conversación). */
    /** Dice el texto (con [audio], el MP3 de la voz de Google, si lo hay) y después hace [despues]. */
    private fun decir(texto: String, audio: ByteArray? = null, despues: () -> Unit = ::seguir) {
        ultimaRespuesta = texto
        cambiar(Estado.HABLANDO)
        voz.hablar(texto, despues, audio)
    }

    /**
     * Tras decir algo: primero los mensajes que hayan llegado mientras tanto; después, si estamos
     * en una conversación, te vuelve a escuchar; si no, espera.
     */
    private fun seguir() {
        val siguiente = avisos.removeFirstOrNull()
        if (siguiente != null) {
            val (aviso, escucharDespues) = siguiente
            // Tras leer un mensaje de una persona te escucha por si quieres contestar.
            if (escucharDespues) enConversacion = true
            decir(aviso)
            return
        }
        if (enConversacion) escuchar() else cambiar(Estado.ESPERANDO)
    }

    private fun enPantalla() = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)

    // ---------- Escuchar y preguntar ----------

    private fun escuchar() {
        consulta++
        voz.callar()
        enConversacion = true
        if (tienePermisoMicro()) {
            escucharYa()
            return
        }
        // Android Auto pide el permiso en la pantalla del móvil.
        carContext.requestPermissions(listOf(Manifest.permission.RECORD_AUDIO)) { concedidos, _ ->
            if (Manifest.permission.RECORD_AUDIO in concedidos) {
                escucharYa()
            } else {
                porConfirmar = null
                enConversacion = false
                decir("Necesito permiso para usar el micrófono.")
            }
        }
    }

    @SuppressLint("MissingPermission") // comprobado en escuchar()
    /**
     * Escucha ahora. Con [reintentar], si el reconocedor falla nada más empezar se prueba otra vez
     * (pasa a veces al cambiar del micro del coche al del móvil, al irte a Waze).
     */
    private fun escucharYa(reintentar: Boolean = false) {
        cambiar(Estado.ESCUCHANDO)
        val conCoche = enPantalla()
        val miConsulta = consulta
        oido.escuchar(microDelCoche = conCoche, sinVozMs = SIN_VOZ_MS) { resultado ->
            Log.i(TAG, "Escuchado (micro del ${if (conCoche) "coche" else "móvil"}): $resultado")
            if (resultado is Escucha.Fallo && reintentar) {
                Log.i(TAG, "Falla al cambiar de micro: se vuelve a intentar")
                principal.postDelayed({
                    if (miConsulta == consulta && estado == Estado.ESCUCHANDO && !oido.escuchando) escucharYa()
                }, REINTENTO_MS)
                return@escuchar
            }
            val esperandoSi = porConfirmar != null
            when (resultado) {
                is Escucha.Texto -> when {
                    esperandoSi -> alContestarConfirmacion(resultado.texto)
                    Despedida.es(resultado.texto) -> {
                        enConversacion = false
                        decir(Despedida.respuesta()) { terminarConversacion() }
                    }
                    else -> preguntar(resultado.texto)
                }
                // Silencio: si esperaba un sí, no envía; si no, se acaba la conversación.
                Escucha.Nada ->
                    if (esperandoSi) cancelarEnvio("No te he oído, así que no lo mando.") else terminarConversacion()
                is Escucha.Fallo -> {
                    porConfirmar = null
                    enConversacion = false
                    decir(resultado.motivo) { terminarConversacion() }
                }
            }
        }
    }

    private fun preguntar(texto: String) {
        ultimaPregunta = texto
        cambiar(Estado.PENSANDO)
        val miConsulta = ++consulta
        val recibidos = Buzon.pendientes()
        lifecycleScope.launch {
            val respuesta = try {
                cliente.enviar(
                    texto,
                    recibidos,
                    // Sin una posición reciente (sin Waze navegando), se pide una, como mucho 3 s.
                    Ubicacion.ultima(carContext) ?: Ubicacion.actual(carContext, maxMs = 3_000),
                    destinoVigente(),
                )
                    .also { Buzon.enviados(recibidos) }
            } catch (e: ErrorServidor) {
                Respuesta(e.message.orEmpty(), emptyList())
            }
            // Si mientras tanto has pulsado Parar o Hablar, esta respuesta ya no interesa.
            if (miConsulta == consulta) atender(respuesta)
        }
    }

    /** Dice la respuesta y después hace lo que haya pedido el servidor. */
    private fun atender(respuesta: Respuesta) {
        val envio = respuesta.acciones.filterIsInstance<Accion.Responder>().firstOrNull()
        val destino = respuesta.acciones.filterIsInstance<Accion.Navegar>().firstOrNull()?.destino
        val parada = respuesta.acciones.filterIsInstance<Accion.Parada>().firstOrNull()?.lugar
        val llamada = respuesta.acciones.filterIsInstance<Accion.Llamar>().firstOrNull()?.contacto

        // Llamar: se busca el contacto antes de decir "Llamando", por si no está.
        if (llamada != null) {
            val contacto = Contactos.buscar(carContext, llamada)
            when {
                !Contactos.tienePermiso(carContext) -> decir("Me falta el permiso de contactos.")
                contacto == null -> decir("No encuentro a $llamada en tus contactos.")
                else -> decir("Llamando a ${contacto.nombre}.", despues = { llamar(contacto) })
            }
            return
        }

        // Para contestar un mensaje basta con la pregunta de confirmación.
        if (envio != null && destino == null && parada == null) {
            pedirConfirmacion(envio)
            return
        }
        // Las coordenadas del destino se buscan mientras Atlas habla.
        val punto = destino?.let { d ->
            lifecycleScope.async { Lugares.buscar(carContext, d, cerca = Ubicacion.ultima(carContext, Long.MAX_VALUE)) }
        }
        decir(respuesta.texto, audio = respuesta.audio, despues = {
            if (destino == null && parada == null) {
                seguir()
                return@decir
            }
            lifecycleScope.launch {
                var problema = destino?.let { navegar(it, punto?.await()) }
                if (problema == null && parada != null) {
                    // Destino y parada a la vez: primero que Waze arranque la ruta.
                    if (destino != null) delay(ESPERA_PARADA_MS)
                    problema = anadirParada(parada)
                }
                when {
                    problema != null -> decir(problema)
                    envio != null -> pedirConfirmacion(envio)
                    else -> seguir()
                }
            }
        })
    }

    /**
     * Abre la app de navegación del coche (Waze). Con coordenadas arranca la ruta directamente;
     * sin ellas, Waze enseña los resultados de buscar el destino.
     * Devuelve null si ha ido bien, o lo que hay que decir si no.
     */
    /** Adónde vas, para buscar gasolineras de camino (se olvida pasadas unas horas). */
    private var destinoActual: Pair<Punto, Long>? = null

    private fun destinoVigente(): Punto? =
        destinoActual?.takeIf { System.currentTimeMillis() - it.second < DESTINO_VALIDO_MS }?.first

    private fun navegar(destino: String, punto: Punto?): String? {
        destinoActual = punto?.let { it to System.currentTimeMillis() }
        val uri = if (punto != null) {
            String.format(Locale.US, "geo:%.6f,%.6f", punto.latitud, punto.longitud)
        } else {
            "geo:0,0?q=" + Uri.encode(destino)
        }
        Log.i(TAG, "Navegar a '$destino' con $uri")
        return abrirNavegacion(uri)
    }

    /**
     * Añade una parada a la ruta en marcha. Va por nombre, no por coordenadas: con coordenadas
     * Waze cambia el destino sin preguntar; con un nombre pregunta "viaje nuevo o parada" y hay
     * que tocar "Añadir parada". Google Maps, con `intent=add_a_stop`, la añade sin preguntar.
     */
    private fun anadirParada(lugar: String): String? {
        val uri = "geo:0,0?q=" + Uri.encode(lugar) + "&intent=add_a_stop"
        Log.i(TAG, "Parada en '$lugar' con $uri")
        return abrirNavegacion(uri)
    }

    /** Abre la llamada en el teléfono del coche (Android Auto la enseña en pantalla). */
    private fun llamar(contacto: Contactos.Contacto) {
        try {
            Log.i(TAG, "Llamar a ${contacto.nombre}")
            carContext.startCarApp(Intent(Intent.ACTION_DIAL, Contactos.uriLlamada(contacto)))
            // En una llamada no tiene sentido seguir escuchando.
            terminarConversacion()
        } catch (e: Exception) {
            Log.w(TAG, "No se pudo llamar", e)
            decir("No he podido llamar.")
        }
    }

    /** Manda la orden a la app de navegación. Devuelve null si ha ido bien, o lo que hay que decir. */
    private fun abrirNavegacion(uri: String): String? = try {
        carContext.startCarApp(Intent(CarContext.ACTION_NAVIGATE, uri.toUri()))
        null
    } catch (e: Exception) {
        Log.w(TAG, "No se pudo abrir la navegación", e)
        "No he podido abrir la navegación."
    }

    // ---------- Mensajes ----------

    private fun alLlegarMensajes(conv: Conversacion, nuevos: List<MensajeRecibido>) {
        avisos.addLast(anuncio(conv, nuevos) to !conv.grupo)
        if (estado == Estado.ESPERANDO) seguir()
    }

    private fun anuncio(conv: Conversacion, nuevos: List<MensajeRecibido>): String {
        val texto = if (conv.grupo) {
            "En ${conv.chat}, por ${conv.app}. " + nuevos.joinToString(" ") { "${it.de}: ${limpiar(it.texto)}." }
        } else if (nuevos.size == 1) {
            "Mensaje de ${conv.chat} por ${conv.app}: ${limpiar(nuevos[0].texto)}"
        } else {
            "${conv.chat} te ha mandado ${nuevos.size} mensajes por ${conv.app}: " +
                nuevos.joinToString(" ") { limpiar(it.texto) + "." }
        }
        return if (texto.length <= MAX_ANUNCIO) texto else texto.take(MAX_ANUNCIO).substringBeforeLast(' ') + "… y sigue."
    }

    /** Quita emojis y símbolos, que la voz lee mal ("🎤 Mensaje de voz" → "Mensaje de voz"). */
    private fun limpiar(texto: String): String =
        texto.filter { c ->
            !Character.isSurrogate(c) && Character.getType(c) != Character.OTHER_SYMBOL.toInt()
        }.replace(Regex("\\s+"), " ").trim()

    private fun pedirConfirmacion(envio: Accion.Responder) {
        val conv = Buzon.conversacion(envio.conversacion)
        if (conv?.responder == null) {
            decir("A esa conversación no puedo contestar desde aquí.")
            return
        }
        porConfirmar = Envio(conv, envio.texto)
        enConversacion = true
        decir("¿Le mando a ${conv.chat}: ${envio.texto}?") // y te escucha para el sí o el no
    }

    private fun alContestarConfirmacion(texto: String) {
        when (Confirmacion.de(texto)) {
            Confirmacion.SI -> enviarRespuesta()
            Confirmacion.NO -> cancelarEnvio("Vale, no lo mando.")
            // "No, dile mejor que…": se lo pasa a Atlas como una petición nueva.
            Confirmacion.OTRA -> {
                porConfirmar = null
                preguntar(texto)
            }
        }
    }

    private fun enviarRespuesta() {
        val envio = porConfirmar ?: return
        porConfirmar = null
        val ok = Buzon.responder(carContext, envio.conv, envio.texto)
        decir(if (ok) "Enviado." else "No he podido enviarlo. Puede que ya hayas leído ese chat en el móvil.")
    }

    private fun cancelarEnvio(frase: String) {
        porConfirmar = null
        decir(frase)
    }

    private fun tienePermisoMicro() =
        ContextCompat.checkSelfPermission(carContext, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    private companion object {
        const val TAG = "AtlasPantalla"
        const val MAX_ANUNCIO = 400
        const val PRUEBA_NAVEGAR = "dev.atlas.juke.PRUEBA_NAVEGAR"

        /** Espera antes de volver a escuchar si el reconocedor falla al cambiar de micro. */
        const val REINTENTO_MS = 400L

        /** Tras abrir un destino nuevo, espera antes de mandar la parada (si no, Waze la pierde). */
        const val ESPERA_PARADA_MS = 4_000L

        /** El destino que se mandó a Waze se da por bueno durante este tiempo. */
        const val DESTINO_VALIDO_MS = 3 * 60 * 60 * 1000L

        /** En una conversación, si no dices nada en este tiempo, Atlas se calla y suelta el lateral. */
        const val SIN_VOZ_MS = 15_000L

        /** Espera al abrir Atlas antes de escuchar, por si el asistente de Google aún tiene el micro. */
        const val MARGEN_AL_ABRIR_MS = 700L
    }
}
