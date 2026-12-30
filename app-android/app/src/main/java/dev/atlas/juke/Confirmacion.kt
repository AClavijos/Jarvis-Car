package dev.jarvis.juke

import java.text.Normalizer

/** Cómo has contestado a "¿Le mando…?": sí, no u otra cosa (por ejemplo, "no, dile mejor que…"). */
enum class Confirmacion {
    SI, NO, OTRA;

    companion object {
        private val SI_PALABRAS = setOf(
            "si", "vale", "venga", "dale", "envialo", "envia", "enviar", "mandalo", "manda",
            "mandar", "claro", "correcto", "perfecto", "ok", "okey", "adelante", "exacto", "eso",
        )
        private val NO_PALABRAS = setOf(
            "no", "cancela", "cancelar", "dejalo", "deja", "espera", "olvidalo", "nada", "para",
        )

        fun de(texto: String): Confirmacion {
            val palabras = Normalizer.normalize(texto.lowercase(), Normalizer.Form.NFD)
                .replace(Regex("\\p{Mn}+"), "") // quita tildes
                .replace(Regex("[^a-z0-9ñ ]"), " ")
                .split(' ')
                .filter { it.isNotBlank() }
            if (palabras.isEmpty()) return OTRA
            val hayNo = palabras.any { it in NO_PALABRAS }
            val empiezaSi = palabras.first() in SI_PALABRAS && palabras.size <= 4 // "sí, mándalo"
            val cortaConSi = palabras.size <= 2 && palabras.any { it in SI_PALABRAS } // "que sí"
            return when {
                palabras.size <= 4 && palabras.first() in NO_PALABRAS -> NO
                !hayNo && (empiezaSi || cortaConSi) -> SI
                else -> OTRA // ante la duda no se envía: Jarvis lo trata como una petición nueva
            }
        }
    }
}
