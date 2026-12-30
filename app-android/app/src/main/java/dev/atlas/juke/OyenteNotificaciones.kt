package dev.atlas.juke

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationCompat

/**
 * Lee las notificaciones de las apps de mensajería ([Buzon.APPS]) y pasa los mensajes al [Buzon].
 * Necesita que actives "Acceso a notificaciones" para Atlas en los ajustes del móvil.
 */
class OyenteNotificaciones : NotificationListenerService() {

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (sbn.packageName !in Buzon.APPS) return
        val n = sbn.notification
        // El resumen de grupo ("5 mensajes de 3 chats") y los avisos fijos no son mensajes.
        if (n.flags and (Notification.FLAG_GROUP_SUMMARY or Notification.FLAG_ONGOING_EVENT) != 0) return
        if (esAvisoDeSistema(sbn.packageName, n)) return

        val responder = botonResponder(n)
        val estilo = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(n)
        val titulo = n.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()

        if (estilo != null) {
            val yo = estilo.user
            val mensajes = estilo.messages.mapNotNull { m ->
                val persona = m.person ?: return@mapNotNull null // sin remitente: lo has escrito tú
                if (persona.key != null && persona.key == yo.key) return@mapNotNull null
                if (persona.name != null && persona.name == yo.name) return@mapNotNull null
                val texto = m.text?.toString()?.trim().orEmpty()
                if (texto.isEmpty()) return@mapNotNull null
                MensajeRecibido(persona.name?.toString() ?: titulo, texto, m.timestamp)
            }
            if (mensajes.isEmpty()) return
            val grupo = estilo.isGroupConversation
            val chat = estilo.conversationTitle?.toString()?.takeIf { it.isNotBlank() }
                ?: if (grupo) titulo else mensajes.last().de
            Buzon.recibir(sbn.packageName, chat, grupo, mensajes, responder)
        } else {
            // Notificación sencilla: título = quién, texto = qué.
            val texto = (n.extras.getCharSequence(Notification.EXTRA_BIG_TEXT)
                ?: n.extras.getCharSequence(Notification.EXTRA_TEXT))?.toString()?.trim().orEmpty()
            if (titulo.isBlank() || texto.isEmpty()) return
            Buzon.recibir(
                sbn.packageName, titulo, false,
                listOf(MensajeRecibido(titulo, texto, sbn.postTime)), responder,
            )
        }
    }

    /**
     * Avisos de la propia app que no son mensajes de nadie: "Checking for new messages" de
     * WhatsApp, "Te has unido al canal de voz" de Discord, llamadas, subidas, copias…
     */
    private fun esAvisoDeSistema(paquete: String, n: Notification): Boolean {
        if (n.category in CATEGORIAS_DE_SISTEMA) return true
        val titulo = n.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val texto = n.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        // Con el nombre de la app como título no hay remitente: es la app hablando.
        val nombreApp = Buzon.APPS[paquete]
        if (nombreApp != null && titulo.equals(nombreApp, ignoreCase = true)) return true
        return AVISOS.any { it.containsMatchIn(texto) }
    }

    private companion object {
        val CATEGORIAS_DE_SISTEMA = setOf(
            Notification.CATEGORY_SERVICE, Notification.CATEGORY_PROGRESS, Notification.CATEGORY_STATUS,
            Notification.CATEGORY_CALL, Notification.CATEGORY_MISSED_CALL, Notification.CATEGORY_SYSTEM,
        )
        val AVISOS = listOf(
            Regex("^checking for new (messages|calls)", RegexOption.IGNORE_CASE),
            Regex("buscando (mensajes|llamadas) nuev", RegexOption.IGNORE_CASE),
            Regex("canal de voz|voice channel", RegexOption.IGNORE_CASE),
            Regex("^🔊"),
            Regex("copia de seguridad|backup", RegexOption.IGNORE_CASE),
        )
    }

    /** El botón "Responder" de la notificación, si lo tiene. */
    private fun botonResponder(n: Notification): Notification.Action? {
        val acciones = n.actions ?: return null
        val conTexto = acciones.filter { a -> a.remoteInputs?.any { it.allowFreeFormInput } == true }
        return conTexto.firstOrNull { it.semanticAction == Notification.Action.SEMANTIC_ACTION_REPLY }
            ?: conTexto.firstOrNull()
    }
}
