package com.visualizerstudio.app

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File

/**
 * Pantalla de diagnóstico independiente (se ejecuta en el proceso `:crash`
 * con vistas nativas Android, sin depender de Compose ni OpenGL) para mostrar
 * el stack trace completo y permitir copiarlo o reiniciar la app.
 *
 * C3: el informe completo llega como fichero en `cacheDir/crash-reports/`
 * (ruta en [EXTRA_CRASH_REPORT_FILE]); [EXTRA_STACKTRACE] solo trae un
 * resumen truncado (~100 KB) y se usa como respaldo si el fichero no se
 * puede leer. En pantalla se muestra como mucho [MAX_DISPLAY_CHARS]
 * caracteres; el botón de copiar copia el informe completo.
 */
class CrashActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val trace = loadTrace()
        // Solo se recorta lo que se MUESTRA; `trace` completo se copia.
        val displayTrace = if (trace.length > MAX_DISPLAY_CHARS) {
            trace.take(MAX_DISPLAY_CHARS) +
                "\n\n[... registro truncado en pantalla; el botón «Copiar stack trace» copia el informe completo ...]"
        } else {
            trace
        }

        val dp = { v: Int ->
            TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0A0B10"))
            setPadding(dp(16), dp(36), dp(16), dp(20))
        }

        val title = TextView(this).apply {
            text = "VisualizerStudio encontró un error"
            setTextColor(Color.parseColor("#FF2E88"))
            textSize = 18f
            setTypeface(null, Typeface.BOLD)
        }

        val subtitle = TextView(this).apply {
            text = "Copia este registro completo para diagnosticar el fallo:"
            setTextColor(Color.parseColor("#94A0BC"))
            textSize = 13f
            setPadding(0, dp(4), 0, dp(12))
        }

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(12))
        }

        val copyBtn = Button(this).apply {
            text = "Copiar stack trace"
            setBackgroundColor(Color.parseColor("#00E5FF"))
            setTextColor(Color.BLACK)
            setOnClickListener {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("VisualizerStudio Crash", trace))
                Toast.makeText(this@CrashActivity, "Stack trace copiado al portapapeles", Toast.LENGTH_SHORT).show()
            }
        }

        val restartBtn = Button(this).apply {
            text = "Reiniciar app"
            setBackgroundColor(Color.parseColor("#1A1F30"))
            setTextColor(Color.WHITE)
            setOnClickListener {
                val i = Intent(this@CrashActivity, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                }
                startActivity(i)
                finish()
            }
        }

        val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = dp(8)
        }
        val lp2 = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        btnRow.addView(copyBtn, lp)
        btnRow.addView(restartBtn, lp2)

        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#121521"))
            setPadding(dp(10), dp(10), dp(10), dp(10))
        }
        val tv = TextView(this).apply {
            text = displayTrace
            setTextColor(Color.parseColor("#F3F6FC"))
            typeface = Typeface.MONOSPACE
            textSize = 11f
            setTextIsSelectable(true)
        }
        scroll.addView(tv)

        root.addView(title)
        root.addView(subtitle)
        root.addView(btnRow)
        root.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        setContentView(root)
    }

    /**
     * Lee el informe completo del fichero que escribió VisualizerApp en
     * `cacheDir` (mismo UID, visible desde el proceso `:crash`). Si no hay
     * fichero o no se puede leer, usa el resumen truncado del Intent.
     */
    private fun loadTrace(): String {
        val path = intent.getStringExtra(EXTRA_CRASH_REPORT_FILE)
        if (!path.isNullOrBlank()) {
            try {
                val file = File(path)
                if (file.exists()) {
                    val full = file.readText()
                    if (full.isNotBlank()) return full
                }
            } catch (_: Exception) {
            }
        }
        return intent.getStringExtra(EXTRA_STACKTRACE) ?: "Error desconocido (sin stack trace)"
    }

    companion object {
        /** Resumen truncado del trace (~100 KB); respaldo si no hay fichero. */
        const val EXTRA_STACKTRACE = "extra_stacktrace"

        /** Ruta absoluta del fichero con el informe completo en cacheDir. */
        const val EXTRA_CRASH_REPORT_FILE = "extra_crash_report_file"

        /** Máximo de caracteres mostrados en pantalla (el copiado no se recorta). */
        const val MAX_DISPLAY_CHARS = 200_000
    }
}
