package com.visualizerstudio.app

import android.app.Application
import android.content.Intent
import android.os.Build
import android.os.Process
import android.util.Log
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.system.exitProcess

/**
 * Lógica pura del informe de crash, sin framework Android: testeable en JVM
 * (ver `CrashReportTest`). El resto de [VisualizerApp] sí necesita Android.
 */
internal object CrashReport {
    /** Máximo del trace que viaja por el Intent: ~100 KB en UTF-16. */
    const val MAX_TRACE_CHARS = 50_000
    const val TRUNCATED_SUFFIX = "\n\n[... informe truncado a $MAX_TRACE_CHARS caracteres para el Intent; el informe completo está en el fichero de crash ...]"
    /** Tiempo que se deja al sistema para arrancar CrashActivity antes de terminar este proceso. */
    const val KILL_DELAY_MS = 2_000L

    /** Recorta el trace para el Intent sin perder el principio (lo útil para diagnosticar). */
    fun truncate(trace: String, maxChars: Int = MAX_TRACE_CHARS): String {
        if (trace.length <= maxChars) return trace
        return trace.take(maxChars) + TRUNCATED_SUFFIX
    }

    /** true si [name] es el proceso `:crash` (el de CrashActivity). */
    fun isCrashProcessName(name: String?): Boolean =
        name != null && name.endsWith(":crash")
}

/**
 * Clase Application de VisualizerStudio.
 * Instala un [Thread.setDefaultUncaughtExceptionHandler] global desde el arranque
 * (antes de crear cualquier Activity o hilo GL) para capturar fallos en cualquier
 * hilo y mostrar el stack trace completo en [CrashActivity] (en proceso `:crash`).
 *
 * C3: el informe completo se guarda en un fichero en `cacheDir` y por el Intent
 * solo viajan la ruta del fichero y un resumen truncado (el límite Binder es
 * ~1 MB y un trace largo lo superaba); el proceso no se mata hasta que el
 * sistema ha tenido tiempo de arrancar CrashActivity; y el manejador no se
 * instala en el proceso `:crash`, para que un fallo en la propia pantalla de
 * diagnóstico no intente relanzarla en bucle.
 */
class VisualizerApp : Application() {

    /** Evita relanzar CrashActivity dos veces si hay un segundo crash mientras se gestiona el primero. */
    private val handlingCrash = AtomicBoolean(false)

    override fun onCreate() {
        super.onCreate()
        if (CrashReport.isCrashProcessName(currentProcessName())) {
            // Proceso :crash: sin manejador propio; si CrashActivity falla, que
            // actúe el manejador por defecto en vez de relanzarla en bucle.
            return
        }
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            if (!handlingCrash.compareAndSet(false, true)) {
                previous?.uncaughtException(thread, throwable)
                return@setDefaultUncaughtExceptionHandler
            }
            try {
                val trace = buildString {
                    appendLine("=== VisualizerStudio Crash Report ===")
                    appendLine("Thread: ${thread.name} (id=${thread.id})")
                    appendLine("Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
                    appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL} (${Build.SUPPORTED_ABIS.joinToString()})")
                    appendLine()
                    appendLine(Log.getStackTraceString(throwable))
                }
                Log.e("VisualizerApp", trace)

                // El fichero lleva el informe COMPLETO; el Intent solo lleva
                // su ruta y un resumen truncado, muy por debajo del límite Binder.
                val reportFile = writeCrashReport(trace)
                val intent = Intent(this, CrashActivity::class.java).apply {
                    putExtra(CrashActivity.EXTRA_STACKTRACE, CrashReport.truncate(trace))
                    reportFile?.let { putExtra(CrashActivity.EXTRA_CRASH_REPORT_FILE, it.absolutePath) }
                    addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_CLEAR_TASK or
                            Intent.FLAG_ACTIVITY_NO_ANIMATION
                    )
                }
                startActivity(intent)
                // No matar el proceso aquí: startActivity es asíncrono y un
                // killProcess inmediato podía llegar antes de que el sistema
                // arrancara CrashActivity. Este hilo (no demonio) mantiene el
                // proceso vivo lo justo para que arranque — CrashActivity vive
                // en otro proceso, así que terminar este no le afecta — y
                // después termina el proceso fallido. Si el sistema lo mata
                // antes por su cuenta, tampoco pasa nada: el arranque ya quedó
                // encolado en el sistema al retornar startActivity.
                Thread({
                    try {
                        Thread.sleep(CrashReport.KILL_DELAY_MS)
                    } catch (_: InterruptedException) {
                    }
                    Process.killProcess(Process.myPid())
                    exitProcess(10)
                }, "crash-killer").start()
            } catch (_: Throwable) {
                previous?.uncaughtException(thread, throwable)
            }
        }
    }

    /**
     * Guarda el informe completo en `cacheDir/crash-reports/` y devuelve el
     * fichero, o null si no se pudo escribir (entonces CrashActivity usa el
     * resumen truncado del Intent). Borra informes anteriores para no acumular
     * ficheros en caché: solo se conserva el último crash.
     */
    private fun writeCrashReport(trace: String): File? {
        return try {
            val dir = File(cacheDir, "crash-reports").apply { mkdirs() }
            dir.listFiles()?.forEach { old ->
                try {
                    old.delete()
                } catch (_: Exception) {
                }
            }
            File(dir, "crash-${System.currentTimeMillis()}.txt").apply { writeText(trace) }
        } catch (_: Exception) {
            null
        }
    }

    private fun currentProcessName(): String? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try {
                Application.getProcessName()?.let { return it }
            } catch (_: Exception) {
            }
        }
        // API 26-27: leer el nombre del proceso de /proc/self/cmdline.
        return try {
            File("/proc/self/cmdline").readBytes()
                .takeWhile { it != 0.toByte() }
                .toByteArray()
                .decodeToString()
                .ifBlank { null }
        } catch (_: Exception) {
            null
        }
    }
}
