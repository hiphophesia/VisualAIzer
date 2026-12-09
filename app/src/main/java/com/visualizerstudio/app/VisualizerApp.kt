package com.visualizerstudio.app

import android.app.Application
import android.content.Intent
import android.os.Build
import android.os.Process
import android.util.Log
import kotlin.system.exitProcess

/**
 * Clase Application de VisualizerStudio.
 * Instala un [Thread.setDefaultUncaughtExceptionHandler] global desde el arranque
 * (antes de crear cualquier Activity o hilo GL) para capturar fallos en cualquier
 * hilo y mostrar el stack trace completo en [CrashActivity] (en proceso `:crash`).
 */
class VisualizerApp : Application() {

    override fun onCreate() {
        super.onCreate()
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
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

                val intent = Intent(this, CrashActivity::class.java).apply {
                    putExtra(CrashActivity.EXTRA_STACKTRACE, trace)
                    addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_CLEAR_TASK or
                            Intent.FLAG_ACTIVITY_NO_ANIMATION
                    )
                }
                startActivity(intent)
                Thread.sleep(350)
                Process.killProcess(Process.myPid())
                exitProcess(10)
            } catch (_: Throwable) {
                previous?.uncaughtException(thread, throwable)
            }
        }
    }
}
