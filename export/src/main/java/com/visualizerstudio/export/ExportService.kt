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
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Repositorio de estado de exportación en proceso (comunica el [ExportService]
 * con la UI Compose sin necesidad de bind complejo).
 *
 * REGLA DE UN SOLO TRABAJO (T52/C1): solo puede haber una exportación activa
 * a la vez. El trabajo activo se reclama con [tryStartJob] (identificador
 * único por trabajo) y se libera con [finishJob]; un segundo `start()` es
 * RECHAZADO con un error visible en [state] y nunca sobrescribe
 * [pendingAnalysis]/[pendingAux] del trabajo en curso. Por eso el flag de
 * cancelación ([cancelled]) pertenece al trabajo activo: se resetea al
 * reclamarlo y [requestCancel] solo cancela ese trabajo (un id ajeno o
 * caducado no cancela el trabajo de otro). La notificación también es por
 * trabajo ([ExportService.notificationIdFor]): con un solo trabajo activo
 * nunca se comparten `StateFlow`, cancelación ni id de notificación entre
 * trabajos distintos.
 */
object ExportBus {
    private val _state = MutableStateFlow(ExportProgress())
    val state: StateFlow<ExportProgress> = _state.asStateFlow()

    /** Flag de cancelación del trabajo activo (ver regla de un solo trabajo). */
    val cancelled = AtomicBoolean(false)

    // Referencias en memoria para no serializar arrays grandes por Intent.
    // Solo las escribe el trabajo que reclamó el turno (ExportService.start),
    // y solo las lee ese mismo trabajo en onStartCommand.
    @Volatile var pendingAnalysis: AudioAnalysis? = null
    @Volatile var pendingAux: SceneAux = SceneAux()

    private val jobLock = Any()
    private var activeJobId: String? = null

    /** Identificador del trabajo activo, o `null` si no hay exportación en curso. */
    val currentJobId: String?
        get() = synchronized(jobLock) { activeJobId }

    /** `true` si hay una exportación en curso. */
    val isBusy: Boolean
        get() = currentJobId != null

    /**
     * Reclama el turno para [jobId]. Devuelve `false` si ya hay un trabajo
     * activo (el llamador debe rechazar la segunda exportación sin tocar
     * [pendingAnalysis]/[pendingAux] ni [cancelled]). Al reclamar, resetea
     * [cancelled] para el nuevo trabajo.
     */
    fun tryStartJob(jobId: String): Boolean = synchronized(jobLock) {
        if (activeJobId != null) return false
        activeJobId = jobId
        cancelled.set(false)
        true
    }

    /**
     * Libera el turno. Solo libera si [jobId] es el trabajo activo: un
     * trabajo ajeno o ya terminado no puede liberar el turno de otro.
     */
    fun finishJob(jobId: String) {
        synchronized(jobLock) {
            if (activeJobId == jobId) activeJobId = null
        }
    }

    fun publish(p: ExportProgress) {
        _state.value = p
    }

    /**
     * Cancela el trabajo activo. Con [jobId] `null` (UI: "cancelar la
     * exportación visible") cancela el trabajo activo, sea cual sea. Con un
     * [jobId] concreto, solo cancela si es el trabajo activo; un id distinto
     * (p. ej. la notificación de un trabajo ya terminado o rechazado) se
     * ignora y NO cancela el trabajo de otro.
     */
    fun requestCancel(jobId: String? = null) {
        if (jobId == null || jobId == currentJobId) cancelled.set(true)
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
            // Solo cancela el trabajo indicado (o el activo si no trae id);
            // un id ajeno no cancela el trabajo de otro (T52/C1).
            ExportBus.requestCancel(intent.getStringExtra(EXTRA_JOB_ID))
            return START_NOT_STICKY
        }

        // C1: guarda de doble exportación. Solo el trabajo que reclamó el
        // turno en start() puede arrancar; cualquier otro intent (segundo
        // start, intent obsoleto) se rechaza sin tocar pendingAnalysis/
        // pendingAux, sin lanzar un segundo worker y sin reutilizar la
        // notificación del trabajo activo.
        val jobId = intent?.getStringExtra(EXTRA_JOB_ID)
        if (jobId == null || ExportBus.currentJobId != jobId) {
            if (ExportBus.isBusy) {
                ExportBus.publish(
                    ExportProgress(running = false, error = BUSY_ERROR)
                )
            }
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (worker?.isAlive == true) {
            // Defensa en profundidad: el servicio ya tiene un worker vivo.
            ExportBus.publish(ExportProgress(running = false, error = BUSY_ERROR))
            stopSelf(startId)
            return START_NOT_STICKY
        }

        val json = intent?.getStringExtra(EXTRA_PROJECT_JSON) ?: run {
            ExportBus.finishJob(jobId)
            stopSelf(startId)
            return START_NOT_STICKY
        }
        val project = ProjectJson.decodeProject(json)
        val analysis = ExportBus.pendingAnalysis ?: com.visualizerstudio.audio.AudioAnalyzer.demo
        val aux = ExportBus.pendingAux

        val notifId = notificationIdFor(jobId)
        ensureChannel()
        val notif = buildNotification(jobId, "Iniciando exportación…", 0, indeterminate = true)
        if (Build.VERSION.SDK_INT >= 35) {
            startForeground(notifId, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING)
        } else if (Build.VERSION.SDK_INT >= 29) {
            startForeground(notifId, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(notifId, notif)
        }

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
                    nm.notify(notifId, buildNotification(jobId, p.statusText, (p.progress * 100).toInt(), false))
                }
                val done = ExportProgress(
                    running = false, progress = 1f,
                    statusText = "Exportación completada", outputUri = uri.toString(),
                )
                ExportBus.publish(done)
                nm.notify(doneNotificationIdFor(jobId), buildDoneNotification("Vídeo guardado en Galería (${project.name})"))
            } catch (_: InterruptedException) {
                ExportBus.publish(ExportProgress(running = false, statusText = "Exportación cancelada"))
            } catch (t: Throwable) {
                ExportBus.publish(
                    ExportProgress(running = false, error = t.message ?: t.javaClass.simpleName)
                )
            } finally {
                // Liberar el turno antes de parar el servicio, para que una
                // exportación posterior pueda reclamarlo. stopSelf(startId)
                // (no stopSelf()) no mata a un trabajo posterior que haya
                // arrancado después de este startId.
                ExportBus.finishJob(jobId)
                if (worker === Thread.currentThread()) worker = null
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf(startId)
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

    private fun buildNotification(jobId: String, text: String, pct: Int, indeterminate: Boolean): Notification {
        val cancelIntent = Intent(this, ExportService::class.java).apply {
            action = ACTION_CANCEL
            putExtra(EXTRA_JOB_ID, jobId)
        }
        val piFlags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        // RequestCode por trabajo: el "Cancelar" de un trabajo no debe
        // reutilizar/cancelar el PendingIntent de otro trabajo (T52/C1).
        val cancelPi = PendingIntent.getService(this, cancelRequestCodeFor(jobId), cancelIntent, piFlags)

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
        // Bases de los ids de notificación; el id real es por trabajo
        // (notificationIdFor/doneNotificationIdFor), nunca compartido entre
        // trabajos distintos (T52/C1). Con un solo trabajo activo a la vez,
        // dos trabajos nunca usan el mismo id a la vez.
        private const val NOTIF_ID_BASE = 1001
        private const val NOTIF_DONE_ID_BASE = 10000
        const val ACTION_CANCEL = "com.visualizerstudio.export.CANCEL"
        const val EXTRA_PROJECT_JSON = "project_json"
        const val EXTRA_JOB_ID = "export_job_id"

        /** Error visible que se publica cuando se rechaza una segunda exportación. */
        const val BUSY_ERROR = "Ya hay una exportación en curso. Espera a que termine o cancélala."

        /** Id de notificación de progreso para [jobId] (1001..1900). */
        fun notificationIdFor(jobId: String): Int =
            NOTIF_ID_BASE + ((jobId.hashCode() and 0x7fffffff) % 900)

        /** Id de notificación de "completado" para [jobId] (10000..10899). */
        fun doneNotificationIdFor(jobId: String): Int =
            NOTIF_DONE_ID_BASE + ((jobId.hashCode() and 0x7fffffff) % 900)

        /** RequestCode del PendingIntent "Cancelar" para [jobId]. */
        fun cancelRequestCodeFor(jobId: String): Int =
            (jobId.hashCode() and 0x7fffffff) % 10000

        /**
         * Inicia una exportación. Devuelve `true` si se reclamó el turno y
         * se lanzó el servicio, o `false` si ya había una exportación en
         * curso: en ese caso NO se lanza nada, NO se sobrescriben
         * [ExportBus.pendingAnalysis]/[ExportBus.pendingAux] y se publica
         * [BUSY_ERROR] en [ExportBus.state] para que la UI lo muestre.
         * Si el sistema rechaza el arranque del servicio, el turno se
         * libera y la excepción se propaga al llamador.
         */
        fun start(context: Context, project: Project, analysis: AudioAnalysis, aux: SceneAux): Boolean {
            val jobId = UUID.randomUUID().toString()
            if (!ExportBus.tryStartJob(jobId)) {
                ExportBus.publish(ExportProgress(running = false, error = BUSY_ERROR))
                return false
            }
            ExportBus.pendingAnalysis = analysis
            ExportBus.pendingAux = aux
            val intent = Intent(context, ExportService::class.java).apply {
                putExtra(EXTRA_PROJECT_JSON, ProjectJson.encodeProject(project))
                putExtra(EXTRA_JOB_ID, jobId)
            }
            try {
                if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent)
                else context.startService(intent)
            } catch (t: Throwable) {
                ExportBus.finishJob(jobId)
                throw t
            }
            return true
        }
    }
}
