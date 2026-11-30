package dev.jarvis.juke

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** Error con un mensaje que se puede decir en voz alta tal cual. */
class ErrorServidor(mensaje: String) : Exception(mensaje)

/** Habla con el servidor de Jarvis (rutas /sesion y /mensaje). */
class ClienteJarvis(private val urlBase: String) {

    private var sesionId: Int? = null

    /** Abre una conversación nueva y devuelve el saludo. */
    suspend fun abrirSesion(): String {
        val r = post("/sesion", JSONObject())
        sesionId = r.getInt("sesion_id")
        return r.getString("respuesta")
    }

    /** Manda lo que ha dicho el usuario y devuelve la respuesta de Jarvis. */
    suspend fun enviar(texto: String): String {
        val cuerpo = JSONObject().put("texto", texto)
        sesionId?.let { cuerpo.put("sesion_id", it) }
        val r = post("/mensaje", cuerpo)
        // El servidor puede pasar a otra sesión si la conversación se ha hecho muy larga.
        sesionId = r.getInt("sesion_id")
        return r.getString("respuesta")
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
