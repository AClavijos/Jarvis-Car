package dev.atlas.juke

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.util.Log
import java.text.Normalizer

/** Busca un contacto de la agenda por cómo lo dice ("Alex flan", "mamá"). */
object Contactos {

    private const val TAG = "AtlasContactos"

    data class Contacto(val nombre: String, val numero: String)

    fun tienePermiso(context: Context) =
        context.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

    /** El contacto que más se parece a lo dicho, o null. */
    fun buscar(context: Context, dicho: String): Contacto? {
        if (!tienePermiso(context)) return null
        val buscadas = palabras(dicho)
        if (buscadas.isEmpty()) return null
        // Todos los que tengan teléfono; la agenda de un móvil cabe de sobra en memoria.
        val todos = mutableListOf<Contacto>()
        context.contentResolver.query(
            Phone.CONTENT_URI,
            arrayOf(Phone.DISPLAY_NAME, Phone.NUMBER, Phone.IS_SUPER_PRIMARY),
            null, null, "${Phone.IS_SUPER_PRIMARY} DESC",
        )?.use { c ->
            while (c.moveToNext()) {
                val nombre = c.getString(0) ?: continue
                val numero = c.getString(1) ?: continue
                todos += Contacto(nombre, numero)
            }
        }
        val elegido = todos
            .map { it to parecido(buscadas, palabras(it.nombre)) }
            .filter { it.second > 0.0 }
            .maxByOrNull { it.second }
            ?.first
        Log.i(TAG, "'$dicho' → ${elegido?.nombre ?: "ninguno"} (de ${todos.size})")
        return elegido
    }

    fun uriLlamada(contacto: Contacto): Uri = Uri.parse("tel:" + Uri.encode(contacto.numero))

    /** Parte de las palabras dichas que están en el nombre, con algo de manga ancha. */
    private fun parecido(dichas: List<String>, nombre: List<String>): Double {
        if (nombre.isEmpty()) return 0.0
        val aciertos = dichas.count { d -> nombre.any { n -> n == d || (d.length >= 3 && (n.startsWith(d) || d.startsWith(n))) } }
        if (aciertos == 0) return 0.0
        // Mejor si coinciden todas las dichas y sobran pocas del nombre.
        return aciertos.toDouble() / dichas.size + 0.1 * aciertos / nombre.size
    }

    private fun palabras(texto: String): List<String> =
        Normalizer.normalize(texto.lowercase(), Normalizer.Form.NFD)
            .replace(Regex("\\p{M}"), "")
            .split(Regex("[^a-z0-9ñ]+"))
            .filter { it.isNotBlank() }
}
