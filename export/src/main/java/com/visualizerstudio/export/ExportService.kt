package com.visualizerstudio.export

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.visualizerstudio.audio.AudioAnalysis
import com.visualizerstudio.model.Project
import com.visualizerstudio.model.ProjectJson
import com.visualizerstudio.render.SceneAux
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Repositorio de estado de exportación en proceso (comunica el [ExportService]
 * con la UI Compose sin necesidad de bind complejo).
 */
object ExportBus {
    private val _state = MutableStateFlow(ExportProgress())
    val state: StateFlow<ExportProgress> = _state.asStateFlow()

    val cancelled = AtomicBoolean(false)

    // Referencias en memoria para no serializar arrays grandes por Intent
    @Volatile var pendingAnalysis: AudioAnalysis? = null
    @Volatile var pendingAux: SceneAux = SceneAux()

    fun publish(p: ExportProgress) {
        _state.value = p
    }

    fun requestCancel() {
        cancelled.set(true)
    }

    fun clearFinished() {
        if (!_state.value.running) _state.value = ExportProgress()
    }
}

/**
 * Foreground Service para ejecutar la exportación offline sin que el sistema
 * mate el proceso al apagar la pantalla o cambiar de app.
 */
class ExportService : Service() {

    private var worker: Thread? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            ExportBus.requestCancel()
            return START_NOT_STICKY
        }

        val json = intent?.getStringExtra(EXTRA_PROJECT_JSON) ?: run {
            stopSelf()
            return START_NOT_STICKY
        }
        val project = ProjectJson.decodeProject(json)
        val analysis = ExportBus.pendingAnalysis ?: com.visualizerstudio.audio.AudioAnalyzer.demo
        val aux = ExportBus.pendingAux

        ensureChannel()
        val notif = buildNotification("Iniciando exportación…", 0, indeterminate = true)
        if (Build.VERSION.SDK_INT >= 35) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING)
        } else if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIF_ID, notif)
        }

        ExportBus.cancelled.set(false)
        ExportBus.publish(ExportProgress(running = true, progress = 0f, statusText = "Preparando exportación…"))

        worker = Thread({
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            try {
                val uri = OfflineExporter.export(
                    context = applicationContext,
                    project = project,
                    analysis = analysis,
                    aux = aux,
                    isCancelled = { ExportBus.cancelled.get() },
                ) { p ->
                    ExportBus.publish(p)
                    nm.notify(NOTIF_ID, buildNotification(p.statusText, (p.progress * 100).toInt(), false))
                }
                val done = ExportProgress(
                    running = false, progress = 1f,
                    statusText = "Exportación completada", outputUri = uri.toString(),
                )
                ExportBus.publish(done)
                nm.notify(NOTIF_DONE_ID, buildDoneNotification("Vídeo guardado en Galería (${project.name})"))
            } catch (_: InterruptedException) {
                ExportBus.publish(ExportProgress(running = false, statusText = "Exportación cancelada"))
            } catch (t: Throwable) {
                ExportBus.publish(
                    ExportProgress(running = false, error = t.message ?: t.javaClass.simpleName)
                )
            } finally {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }, "VS-ExportWorker").apply { start() }

        return START_NOT_STICKY
    }

    private fun ensureChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Exportación de vídeo", NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    private fun buildNotification(text: String, pct: Int, indeterminate: Boolean): Notification {
        val cancelIntent = Intent(this, ExportService::class.java).apply { action = ACTION_CANCEL }
        val piFlags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val cancelPi = PendingIntent.getService(this, 1, cancelIntent, piFlags)

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("VisualizerStudio")
            .setContentText(text)
            .setOngoing(true)
            .setProgress(100, pct.coerceIn(0, 100), indeterminate)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Cancelar", cancelPi)
            .build()
    }

    private fun buildDoneNotification(text: String): Notification {
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("VisualizerStudio")
            .setContentText(text)
            .setAutoCancel(true)
            .build()
    }

    override fun onDestroy() {
        ExportBus.requestCancel()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "vs_export"
        private const val NOTIF_ID = 1001
        private const val NOTIF_DONE_ID = 1002
        const val ACTION_CANCEL = "com.visualizerstudio.export.CANCEL"
        const val EXTRA_PROJECT_JSON = "project_json"

        fun start(context: Context, project: Project, analysis: AudioAnalysis, aux: SceneAux) {
            ExportBus.pendingAnalysis = analysis
            ExportBus.pendingAux = aux
            val intent = Intent(context, ExportService::class.java).apply {
                putExtra(EXTRA_PROJECT_JSON, ProjectJson.encodeProject(project))
            }
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent)
            else context.startService(intent)
        }
    }
}
