package dev.jarvis.juke

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.CancellationSignal
import android.util.Log
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/** Dónde está el móvil, sin Google Play Services: con el LocationManager de Android. */
object Ubicacion {

    private const val TAG = "JarvisUbicacion"

    fun tienePermiso(context: Context): Boolean =
        context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    /** Con permiso "todo el tiempo" (hace falta para guardar dónde aparcas al bajar del coche). */
    fun tienePermisoSiempre(context: Context): Boolean =
        tienePermiso(context) &&
            context.checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED

    /**
     * La última posición conocida, al instante (null si no hay o no hay permiso). Yendo en el
     * coche con Waze abierto, el GPS está activo y la última es de hace un momento.
     */
    fun ultima(context: Context, maxEdadMs: Long = 2 * 60 * 1000L): Punto? {
        if (!tienePermiso(context)) return null
        val lm = context.getSystemService(LocationManager::class.java)
        val mejor = try {
            listOf(LocationManager.FUSED_PROVIDER, LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
                .mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }
                .maxByOrNull { it.time }
        } catch (e: SecurityException) {
            Log.w(TAG, "Sin permiso de ubicación", e)
            null
        } ?: return null
        if (System.currentTimeMillis() - mejor.time > maxEdadMs) return null
        return mejor.punto()
    }

    /** Una posición nueva (espera hasta [maxMs]); si no llega, la última conocida aunque sea vieja. */
    suspend fun actual(context: Context, maxMs: Long = 10_000L): Punto? {
        if (!tienePermiso(context)) return null
        val lm = context.getSystemService(LocationManager::class.java)
        val nueva = withTimeoutOrNull(maxMs) {
            suspendCancellableCoroutine<Location?> { cont ->
                val cancelar = CancellationSignal()
                cont.invokeOnCancellation { cancelar.cancel() }
                try {
                    lm.getCurrentLocation(LocationManager.FUSED_PROVIDER, cancelar, context.mainExecutor) {
                        if (cont.isActive) cont.resume(it)
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "No se pudo pedir la ubicación", e)
                    if (cont.isActive) cont.resume(null)
                }
            }
        }
        return nueva?.punto() ?: ultima(context, maxEdadMs = Long.MAX_VALUE)
    }

    private fun Location.punto() = Punto(latitude, longitude)
}
