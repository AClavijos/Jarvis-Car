package dev.jarvis.juke

import android.content.Context
import android.location.Address
import android.location.Geocoder
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import kotlin.coroutines.resume

/** Un punto del mapa. */
data class Punto(val latitud: Double, val longitud: Double)

/**
 * Pasa un destino dicho de palabra ("Mercadona Torrejón de Ardoz") a coordenadas con el
 * geocodificador de Android (gratis, sin clave). Con coordenadas, Waze arranca la ruta
 * directamente en vez de enseñar una lista de resultados.
 */
object Lugares {

    /** null si no lo encuentra o tarda demasiado. */
    suspend fun buscar(context: Context, destino: String): Punto? {
        if (!Geocoder.isPresent()) return null
        return withTimeoutOrNull(5_000) {
            suspendCancellableCoroutine { cont ->
                Geocoder(context, Locale.forLanguageTag("es-ES")).getFromLocationName(
                    destino, 1,
                    // Solo en España (península, Baleares y Canarias).
                    27.6, -18.2, 43.8, 4.4,
                    object : Geocoder.GeocodeListener {
                        override fun onGeocode(direcciones: MutableList<Address>) {
                            val d = direcciones.firstOrNull()
                            if (cont.isActive) cont.resume(d?.let { Punto(it.latitude, it.longitude) })
                        }

                        override fun onError(mensaje: String?) {
                            if (cont.isActive) cont.resume(null)
                        }
                    },
                )
            }
        }
    }
}
