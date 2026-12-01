package dev.jarvis.juke

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Error con un mensaje que se puede decir en voz alta tal cual. */
class ErrorServidor(mensaje: String) : Exception(mensaje)

/** Lo que contesta Jarvis: el texto que se dice y lo que hay que hacer después. */
data class Respuesta(val texto: String, val acciones: List<Accion>)

/** Algo que el servidor pide hacer en el móvil (la música la hace el propio servidor). */
sealed interface Accion {
    data class Navegar(val destino: String) : Accion
    data class Parada(val lugar: String) : Accion
    data class Responder(val conversacion: String, val texto: String) : Accion

    companion object {
        /** null si es una acción que esta versión de la app no conoce. */
        fun de(j: JSONObject): Accion? = when (j.optString("accion")) {
            "navegar" -> Navegar(j.getString("destino"))
            "anadir_parada" -> Parada(j.getString("lugar"))
            "responder_mensaje" -> Responder(j.getString("conversacion"), j.getString("texto"))
            else -> null
        }
    }
}

private val HORA = DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.systemDefault())

/** Habla con el servidor de Jarvis (rutas /sesion y /mensaje). */
class ClienteJarvis(private val urlBase: String) {

    private var sesionId: Int? = null

    /** Abre una conversación nueva y devuelve el saludo. */
    suspend fun abrirSesion(): String {
        val r = post("/sesion", JSONObject())
        sesionId = r.getInt("sesion_id")
        return r.getString("respuesta")
    }

    /**
     * Manda lo que ha dicho el usuario, junto con los mensajes que han llegado al móvil desde la
     * última vez, y devuelve la respuesta de Jarvis.
     */
    suspend fun enviar(texto: String, recibidos: List<Pair<Conversacion, MensajeRecibido>>): Respuesta {
        val cuerpo = JSONObject().put("texto", texto)
        sesionId?.let { cuerpo.put("sesion_id", it) }
        if (recibidos.isNotEmpty()) {
            val lista = JSONArray()
            recibidos.forEach { (conv, m) ->
                lista.put(
                    JSONObject()
                        .put("conversacion", conv.id)
                        .put("app", conv.app)
                        .put("chat", conv.chat.take(200))
                        .put("grupo", conv.grupo)
                        .put("de", m.de.take(200))
                        .put("texto", m.texto.take(2000))
                        .put("hora", HORA.format(Instant.ofEpochMilli(m.hora)))
                        .put("se_puede_responder", conv.responder != null),
                )
            }
            cuerpo.put("recibidos", lista)
        }
        val r = post("/mensaje", cuerpo)
        // El servidor puede pasar a otra sesión si la conversación se ha hecho muy larga.
        sesionId = r.getInt("sesion_id")
        val acciones = r.optJSONArray("acciones") ?: JSONArray()
        return Respuesta(
            r.getString("respuesta"),
            (0 until acciones.length()).mapNotNull { Accion.de(acciones.getJSONObject(it)) },
        )
    }

    private suspend fun post(ruta: String, cuerpo: JSONObject): JSONObject =
        withContext(Dispatchers.IO) {
            val con = URL(urlBase.trimEnd('/') + ruta).openConnection() as HttpURLConnection
            con.requestMethod = "POST"
            con.connectTimeout = 8_000
            con.readTimeout = 60_000
            con.doOutput = true
            con.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            try {
                con.outputStream.use { it.write(cuerpo.toString().toByteArray(Charsets.UTF_8)) }
                val codigo = con.responseCode
                val flujo = if (codigo in 200..299) con.inputStream else con.errorStream
                val texto = flujo?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                if (codigo !in 200..299) {
                    // FastAPI devuelve {"detail": "..."}; el servidor de Jarvis lo escribe para decirlo en voz alta.
                    val detalle = runCatching { JSONObject(texto).opt("detail") as? String }.getOrNull()
                    throw ErrorServidor(detalle ?: "El servidor ha dado un error.")
                }
                JSONObject(texto)
            } catch (e: IOException) {
                throw ErrorServidor("No llego al servidor de Jarvis. Revisa la conexión.")
            } finally {
                con.disconnect()
            }
        }
}
