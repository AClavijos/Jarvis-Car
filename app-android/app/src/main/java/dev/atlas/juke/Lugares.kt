package dev.atlas.juke

import android.content.Context
import android.location.Address
import android.location.Geocoder
import android.util.Log
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.math.cos
import kotlin.math.hypot

/** Un punto del mapa. */
data class Punto(val latitud: Double, val longitud: Double)

/**
 * Pasa un destino dicho de palabra ("Mercadona Torrejón de Ardoz") a coordenadas con el
 * geocodificador de Android (gratis, sin clave). Con coordenadas, Waze arranca la ruta
 * directamente; con texto, a veces elige lo que no es (llegó a mandar a casa al pedir
 * "el pabellón de Les Franqueses").
 */
object Lugares {

    private const val TAG = "AtlasLugares"

    /**
     * null si no lo encuentra o tarda demasiado. Con `cerca`, de los resultados se queda con el
     * más cercano: "Mercadona Granollers" o "el pabellón" suelen tener varios.
     */
    suspend fun buscar(context: Context, destino: String, cerca: Punto? = null): Punto? {
        if (!Geocoder.isPresent()) return null
        val direcciones = withTimeoutOrNull(5_000) {
            suspendCancellableCoroutine { cont ->
                Geocoder(context, Locale.forLanguageTag("es-ES")).getFromLocationName(
                    destino, 5,
                    // Solo en España (península, Baleares y Canarias) y Andorra.
                    27.6, -18.2, 43.8, 4.4,
                    object : Geocoder.GeocodeListener {
                        override fun onGeocode(direcciones: MutableList<Address>) {
                            if (cont.isActive) cont.resume(direcciones.toList())
                        }

                        override fun onError(mensaje: String?) {
                            Log.w(TAG, "Geocoder: $mensaje")
                            if (cont.isActive) cont.resume(emptyList())
                        }
                    },
                )
            }
        }.orEmpty()
        val puntos = direcciones.map { Punto(it.latitude, it.longitude) }
        val elegido = if (cerca != null) puntos.minByOrNull { km(cerca, it) } else puntos.firstOrNull()
        Log.i(
            TAG,
            "'$destino' → ${direcciones.size} resultados; elegido " +
                (direcciones.getOrNull(puntos.indexOf(elegido))?.getAddressLine(0) ?: "ninguno"),
        )
        return elegido
    }

    private fun km(a: Punto, b: Punto): Double {
        val x = (b.longitud - a.longitud) * 111.32 * cos(Math.toRadians(a.latitud))
        val y = (b.latitud - a.latitud) * 110.57
        return hypot(x, y)
    }
}
