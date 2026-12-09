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

/**
 * Pantalla de diagnóstico independiente (se ejecuta en el proceso `:crash`
 * con vistas nativas Android, sin depender de Compose ni OpenGL) para mostrar
 * el stack trace completo y permitir copiarlo o reiniciar la app.
 */
class CrashActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val trace = intent.getStringExtra(EXTRA_STACKTRACE) ?: "Error desconocido (sin stack trace)"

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
            text = trace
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

    companion object {
        const val EXTRA_STACKTRACE = "extra_stacktrace"
    }
}
