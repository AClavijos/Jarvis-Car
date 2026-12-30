package dev.jarvis.juke

import java.text.Normalizer

/**
 * Detecta que das la conversación por terminada ("gracias gordito", "ya está", "nada más"…).
 * Solo cuenta si la frase es eso y poco más: "gracias, y pon Estopa" no es una despedida.
 */
object Despedida {

    private val FRASES = setOf(
        "gracias", "ya esta", "ya", "nada mas", "nada", "eso es todo", "eso es", "deja de escuchar",
        "para de escuchar", "adios", "hasta luego", "luego hablamos", "para", "callate", "listo",
    )

    // Palabras que acompañan sin cambiar el sentido: "vale, gracias gordito", "muchas gracias, tío".
    private val RELLENO = setOf(
        "gordito", "jarvis", "tio", "colega", "crack", "hermano", "vale", "ok", "okey", "venga", "bueno",
        "pues", "muchas", "mil", "ya", "de", "momento", "por", "ahora", "nada",
    )

    fun es(texto: String): Boolean {
        val palabras = Normalizer.normalize(texto.lowercase(), Normalizer.Form.NFD)
            .replace(Regex("\\p{Mn}+"), "") // quita tildes
            .replace(Regex("[^a-z0-9ñ ]"), " ")
            .split(' ')
            .filter { it.isNotBlank() }
        if (palabras.isEmpty() || palabras.size > 6) return false
        // Se quitan las frases de despedida (las largas primero) y lo que sobra tiene que ser relleno.
        var resto = " ${palabras.joinToString(" ")} "
        var alguna = false
        for (frase in FRASES.sortedByDescending { it.length }) {
            while (" $frase " in resto) {
                resto = resto.replaceFirst(" $frase ", " ")
                alguna = true
            }
        }
        return alguna && resto.split(' ').filter { it.isNotBlank() }.all { it in RELLENO }
    }

    private val RESPUESTAS = listOf("A mandar.", "De nada.", "Aquí estoy si me necesitas.", "Hecho, cualquier cosa me dices.")

    fun respuesta(): String = RESPUESTAS.random()
}
