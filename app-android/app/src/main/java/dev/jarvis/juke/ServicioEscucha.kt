package dev.jarvis.juke

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.util.Log
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Servicio en primer plano de tipo micrófono: mientras está en marcha, Android deja a Jarvis usar
 * el micro del móvil aunque su pantalla no esté delante (con Waze o Spotify en el coche).
 * Muestra el aviso "Jarvis te escucha" en el móvil. No graba él: solo da el permiso; graba [Oido].
 */
class ServicioEscucha : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val gestor = getSystemService(NotificationManager::class.java)
        gestor.createNotificationChannel(
            NotificationChannel(CANAL, "Jarvis escuchando", NotificationManager.IMPORTANCE_LOW),
        )
        val aviso = Notification.Builder(this, CANAL)
            .setSmallIcon(R.drawable.ic_mic)
            .setContentTitle("Jarvis te escucha")
            .setOngoing(true)
            .build()
        try {
            startForeground(1, aviso, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } catch (e: Exception) {
            Log.w(TAG, "No deja ponerse en primer plano: ${e.javaClass.simpleName}: ${e.message}")
        }
        listo.countDown()
        return START_NOT_STICKY
    }

    companion object {
        private const val TAG = "JarvisEscucha"
        private const val CANAL = "jarvis_escucha"

        @Volatile
        private var listo = CountDownLatch(1)

        /** Escuchas con el micro del móvil en curso: el servicio se para cuando no queda ninguna. */
        private val usos = AtomicInteger(0)

        fun arrancar(context: Context) {
            usos.incrementAndGet()
            listo = CountDownLatch(1)
            try {
                context.startForegroundService(Intent(context, ServicioEscucha::class.java))
            } catch (e: Exception) {
                Log.w(TAG, "No deja arrancar el servicio: ${e.javaClass.simpleName}: ${e.message}")
                listo.countDown() // que no se quede esperando: se intentará grabar igualmente
            }
        }

        /** Espera (en el hilo de grabación) a que el servicio esté en primer plano. */
        fun esperarListo(maxMs: Long) {
            listo.await(maxMs, TimeUnit.MILLISECONDS)
        }

        fun parar(context: Context) {
            if (usos.decrementAndGet() > 0) return
            usos.set(0)
            context.stopService(Intent(context, ServicioEscucha::class.java))
        }
    }
}
