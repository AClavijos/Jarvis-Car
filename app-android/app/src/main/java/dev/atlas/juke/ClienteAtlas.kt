package dev.atlas.juke

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.Base64
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Error con un mensaje que se puede decir en voz alta tal cual. */
class ErrorServidor(mensaje: String) : Exception(mensaje)

/**
 * Lo que contesta Atlas: el texto que se dice, lo que hay que hacer después y, si el servidor
 * tiene la voz de Google, el audio en MP3 (si no, el móvil lo dice con su voz).
 */
data class Respuesta(val texto: String, val acciones: List<Accion>, val audio: ByteArray? = null)

/** Algo que el servidor pide hacer en el móvil (la música la hace el propio servidor). */
sealed interface Accion {
    data class Navegar(val destino: String) : Accion
    data class Parada(val lugar: String) : Accion
    data class Responder(val conversacion: String, val texto: String) : Accion
    data class Llamar(val contacto: String) : Accion

    companion object {
        /** null si es una acción que esta versión de la app no conoce. */
        fun de(j: JSONObject): Accion? = when (j.optString("accion")) {
            "navegar" -> Navegar(j.getString("destino"))
            "anadir_parada" -> Parada(j.getString("lugar"))
            "llamar" -> Llamar(j.getString("contacto"))
            "responder_mensaje" -> Responder(j.getString("conversacion"), j.getString("texto"))
            else -> null
        }
    }
}

private val HORA = DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.systemDefault())

/** Habla con el servidor de Atlas (rutas /sesion y /mensaje). */
class ClienteAtlas(private val urlBase: String) {

    private var sesionId: Int? = null

    /**
     * Empieza una conversación nueva y devuelve el saludo (con el tiempo y de quién hay mensajes
     * si es el primero del viaje). El servidor crea la conversación con el primer mensaje.
     */
    suspend fun abrirSesion(posicion: Punto?, mensajesDe: List<String>): Respuesta {
        val cuerpo = JSONObject().put("con_voz", true)
        posicion?.let { cuerpo.put("posicion", it.json()) }
        if (mensajesDe.isNotEmpty()) cuerpo.put("mensajes_de", JSONArray(mensajesDe.take(20).map { it.take(100) }))
        val r = post("/sesion", cuerpo)
        sesionId = null
        return Respuesta(r.getString("respuesta"), emptyList(), audio(r))
    }

    /** Un texto con la voz de Google (MP3), o null si el servidor no la tiene. */
    suspend fun voz(texto: String): ByteArray? =
        if (sinVoz) {
            null
        } else if (texto.length <= CORTA) {
            cacheVoz[texto] ?: vozDelServidor(texto)?.also { if (cacheVoz.size < 100) cacheVoz[texto] = it }
        } else {
            vozDelServidor(texto)
        }

    /** Frases cortas que se repiten ("Dime.", "A mandar."): se guardan para que suenen al instante. */
    private val cacheVoz = java.util.concurrent.ConcurrentHashMap<String, ByteArray>()

    private suspend fun vozDelServidor(texto: String): ByteArray? = withContext(Dispatchers.IO) {
        runCatching {
            val con = URL(urlBase.trimEnd('/') + "/voz").openConnection() as HttpURLConnection
            con.requestMethod = "POST"
            con.connectTimeout = 4_000
            con.readTimeout = 10_000
            con.doOutput = true
            con.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            try {
                con.outputStream.use { it.write(JSONObject().put("texto", texto).toString().toByteArray()) }
                when (con.responseCode) {
                    200 -> con.inputStream.use { it.readBytes() }
                    503 -> null.also { sinVoz = true } // el servidor no tiene clave de Google
                    else -> null
                }
            } finally {
                con.disconnect()
            }
        }.getOrNull()
    }

    /** El servidor no tiene la voz de Google: no se vuelve a pedir en esta sesión de la app. */
    @Volatile private var sinVoz = false

    private companion object {
        const val CORTA = 40
    }

    /**
     * Manda lo que ha dicho el usuario, junto con los mensajes que han llegado al móvil desde la
     * última vez, y devuelve la respuesta de Atlas.
     */
    suspend fun enviar(
        texto: String,
        recibidos: List<Pair<Conversacion, MensajeRecibido>>,
        posicion: Punto? = null,
        destino: Punto? = null,
    ): Respuesta {
        val cuerpo = JSONObject().put("texto", texto).put("con_voz", true)
        sesionId?.let { cuerpo.put("sesion_id", it) }
        posicion?.let { cuerpo.put("posicion", it.json()) }
        destino?.let { cuerpo.put("destino", it.json()) }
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
        sesionId = if (r.isNull("sesion_id")) sesionId else r.getInt("sesion_id")
        val acciones = r.optJSONArray("acciones") ?: JSONArray()
        return Respuesta(
            r.getString("respuesta"),
            (0 until acciones.length()).mapNotNull { Accion.de(acciones.getJSONObject(it)) },
            audio(r),
        )
    }

    private fun audio(r: JSONObject): ByteArray? =
        r.optString("audio").takeIf { it.isNotEmpty() && !r.isNull("audio") }
            ?.let { runCatching { Base64.getDecoder().decode(it) }.getOrNull() }

    private fun Punto.json() = JSONObject().put("latitud", latitud).put("longitud", longitud)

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
                    // FastAPI devuelve {"detail": "..."}; el servidor de Atlas lo escribe para decirlo en voz alta.
                    val detalle = runCatching { JSONObject(texto).opt("detail") as? String }.getOrNull()
                    throw ErrorServidor(detalle ?: "El servidor ha dado un error.")
                }
                JSONObject(texto)
            } catch (e: IOException) {
                throw ErrorServidor("No llego al servidor de Atlas. Revisa la conexión.")
            } finally {
                con.disconnect()
            }
        }
}
