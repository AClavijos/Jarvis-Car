package dev.jarvis.juke

import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log
import androidx.core.app.NotificationManagerCompat

/** Un mensaje que ha llegado al móvil. [hora] en milisegundos. */
data class MensajeRecibido(val de: String, val texto: String, val hora: Long)

/** Un chat de WhatsApp, Telegram, Discord… del que han llegado mensajes. */
class Conversacion(
    /** Id corto que ve Claude ("c1", "c2"…). */
    val id: String,
    /** Nombre de la app ("WhatsApp"). */
    val app: String,
    /** Persona o grupo. */
    val chat: String,
    val grupo: Boolean,
) {
    /** Botón "Responder" de la última notificación; null si la app no lo ofrece. */
    var responder: Notification.Action? = null
    internal var ultimaHora = 0L
}

/**
 * Los mensajes que llegan al móvil, solo en memoria (no se guardan en ningún sitio).
 * Lo rellena [OyenteNotificaciones] y lo usa la pantalla de Jarvis. Todo en el hilo principal.
 */
object Buzon {

    /** Apps cuyos mensajes se leen: paquete → nombre que se dice. */
    val APPS = mapOf(
        "com.whatsapp" to "WhatsApp",
        "com.whatsapp.w4b" to "WhatsApp Business",
        "org.telegram.messenger" to "Telegram",
        "com.discord" to "Discord",
        "org.thoughtcrime.securesms" to "Signal",
    )

    private const val TAG = "JarvisBuzon"
    private const val MAX_SIN_ENVIAR = 30
    private const val OLVIDAR_TRAS_MS = 6 * 60 * 60 * 1000L
    private const val RECIENTES_MS = 2 * 60 * 60 * 1000L

    private val conversaciones = LinkedHashMap<String, Conversacion>()
    private val porId = HashMap<String, Conversacion>()
    private var siguienteId = 1

    /** Mensajes que aún no se han pasado al servidor. */
    private val sinEnviar = ArrayDeque<Pair<Conversacion, MensajeRecibido>>()

    /** Se llama con cada tanda de mensajes nuevos de una conversación. */
    var alLlegar: ((Conversacion, List<MensajeRecibido>) -> Unit)? = null

    fun tieneAcceso(context: Context): Boolean =
        context.packageName in NotificationManagerCompat.getEnabledListenerPackages(context)

    /**
     * Al abrir Jarvis: se olvida lo que llegó hace más de [RECIENTES_MS]; lo reciente se queda
     * pendiente (va al servidor con la siguiente pregunta, por si dices "léemelos").
     * Devuelve de quién es, para el saludo ("Mensajes de Laura y Marc").
     */
    fun empezar(): List<String> {
        val limite = System.currentTimeMillis() - RECIENTES_MS
        sinEnviar.removeAll { (_, m) -> m.hora < limite }
        return sinEnviar.map { (conv, _) -> conv.chat }.distinct()
    }

    fun conversacion(id: String): Conversacion? = porId[id]

    internal fun recibir(
        paquete: String,
        chat: String,
        grupo: Boolean,
        mensajes: List<MensajeRecibido>,
        responder: Notification.Action?,
    ) {
        val app = APPS[paquete] ?: return
        olvidarViejas()
        val conv = conversaciones.getOrPut("$paquete|$chat") {
            Conversacion("c${siguienteId++}", app, chat, grupo).also { porId[it.id] = it }
        }
        if (responder != null) conv.responder = responder

        // Las apps repiten en cada notificación los mensajes sin leer: solo cuentan los posteriores.
        val nuevos = mensajes.filter { it.hora > conv.ultimaHora }.sortedBy { it.hora }
        if (nuevos.isEmpty()) return
        conv.ultimaHora = nuevos.last().hora

        nuevos.forEach { sinEnviar.addLast(conv to it) }
        while (sinEnviar.size > MAX_SIN_ENVIAR) sinEnviar.removeFirst()
        alLlegar?.invoke(conv, nuevos)
    }

    /** Lo que hay que mandar al servidor con la próxima pregunta. */
    fun pendientes(): List<Pair<Conversacion, MensajeRecibido>> = sinEnviar.toList()

    /** El servidor ya los tiene. */
    fun enviados(lista: List<Pair<Conversacion, MensajeRecibido>>) {
        sinEnviar.removeAll(lista.toSet())
    }

    /** Contesta por texto con el botón "Responder" de la notificación. */
    fun responder(context: Context, conv: Conversacion, texto: String): Boolean {
        val accion = conv.responder ?: return false
        val entradas = accion.remoteInputs?.takeIf { it.isNotEmpty() } ?: return false
        val intent = Intent()
        val datos = Bundle().apply { entradas.forEach { putCharSequence(it.resultKey, texto) } }
        RemoteInput.addResultsToIntent(entradas, intent, datos)
        return try {
            accion.actionIntent.send(context, 0, intent)
            true
        } catch (e: PendingIntent.CanceledException) {
            // La notificación ya no existe (por ejemplo, has leído el chat en el móvil).
            Log.w(TAG, "Botón de responder caducado en ${conv.app}", e)
            conv.responder = null
            false
        }
    }

    private fun olvidarViejas() {
        val limite = System.currentTimeMillis() - OLVIDAR_TRAS_MS
        val viejas = conversaciones.filterValues { it.ultimaHora in 1 until limite }
        viejas.forEach { (clave, conv) ->
            conversaciones.remove(clave)
            porId.remove(conv.id)
        }
    }
}
