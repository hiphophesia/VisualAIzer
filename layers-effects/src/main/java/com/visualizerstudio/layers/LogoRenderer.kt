package com.visualizerstudio.layers

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.net.Uri
import android.opengl.GLES30
import com.caverock.androidsvg.SVG
import com.visualizerstudio.audio.AudioAnalysis
import com.visualizerstudio.model.LogoLayer
import com.visualizerstudio.model.ResponseCurve
import com.visualizerstudio.render.Geometry
import com.visualizerstudio.render.Gl
import com.visualizerstudio.render.ShaderProgram
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Renderiza capas [LogoLayer]: importa PNG/JPG/WebP o SVG y lo anima
 * al ritmo de la banda de frecuencia configurada usando la curva de respuesta.
 */
class LogoRenderer(private val context: Context) {

    private val prog = ShaderProgram(LOGO_VS, LOGO_FS)
    private var loadedUri: String? = null
    private var tex = 0
    private var texAspect = 1f

    fun render(
        geom: Geometry,
        layer: LogoLayer,
        analysis: AudioAnalysis,
        reactor: AudioReactor,
        outW: Int,
        outH: Int,
        timeSec: Double,
        dtSec: Float,
    ) {
        ensureTexture(layer.uri)
        if (tex == 0) return

        val raw = reactor.sampleScalar("logo_${layer.common.id}", analysis, timeSec, dtSec, layer.reactivity)
        val r = applyCurve(raw.coerceIn(0f, 1.5f), layer.curve)

        val aspect = outW.toFloat() / maxOf(1, outH)
        val frameWUnits = if (aspect >= 1f) aspect else 1f
        val frameHUnits = if (aspect >= 1f) 1f else 1f / aspect

        val baseSize = layer.size.coerceIn(0.05f, 1.5f) * layer.common.transform.scale
        val size = baseSize * (1f + r * layer.scaleAmount)
        val halfWUnits = if (texAspect >= 1f) size * 0.5f else size * 0.5f * texAspect
        val halfHUnits = if (texAspect >= 1f) size * 0.5f / texAspect else size * 0.5f

        val shakeAmp = r * layer.shakeAmount * 0.035f
        val sx = sin(timeSec * 61.0).toFloat() * shakeAmp
        val sy = cos(timeSec * 47.0).toFloat() * shakeAmp

        val cxNdc = (layer.common.transform.x - 0.5f) * 2f + sx * (2f / frameWUnits)
        val cyNdc = (0.5f - layer.common.transform.y) * 2f + sy * (2f / frameHUnits)

        val rotDeg = layer.common.transform.rotation +
            r * layer.rotationAmount * 35f +
            (timeSec * layer.spin * 360.0).toFloat()
        val rad = Math.toRadians(rotDeg.toDouble())

        Gl.blendPremultiplied()
        prog.use()
        prog.bindTexture("uTex", 0, tex)
        prog.set2f("uCenter", cxNdc, cyNdc)
        prog.set2f("uHalfUnits", halfWUnits, halfHUnits)
        prog.set2f("uFrameUnits", frameWUnits, frameHUnits)
        prog.set2f("uRot", cos(rad).toFloat(), sin(rad).toFloat())
        prog.set1f("uOpacity", layer.common.opacity)
        prog.set1f("uBrightness", 1f + r * layer.brightnessAmount)
        prog.set1f("uGlow", r * layer.glowAmount)
        prog.setColor("uGlowColor", layer.glowColor)
        prog.set2f("uTexel", 1f / 512f, 1f / 512f)

        geom.drawFullscreen()
    }

    private fun applyCurve(x: Float, curve: ResponseCurve): Float {
        val c = x.coerceIn(0f, 1.5f)
        val n = (c / 1.5f).coerceIn(0f, 1f)
        val shaped = when (curve) {
            ResponseCurve.LINEAR -> n
            ResponseCurve.EASE_OUT -> 1f - (1f - n) * (1f - n)
            ResponseCurve.EXPONENTIAL -> n.toDouble().pow(2.4).toFloat()
            ResponseCurve.PUNCH -> sqrt(n).toDouble().pow(0.75).toFloat() * (if (n > 0.35f) 1.15f else 0.7f)
            ResponseCurve.STEP -> when {
                n > 0.75f -> 1f
                n > 0.45f -> 0.65f
                n > 0.2f -> 0.3f
                else -> 0f
            }
        }
        return shaped * 1.5f
    }

    private fun ensureTexture(uriStr: String?) {
        if (uriStr == loadedUri) return
        if (tex != 0) { Gl.deleteTexture(tex); tex = 0 }
        loadedUri = uriStr
        if (uriStr.isNullOrBlank()) return

        val uri = Uri.parse(uriStr)
        val bmp = decodeLogoBitmap(uri) ?: return
        texAspect = bmp.width.toFloat() / bmp.height.coerceAtLeast(1)
        tex = Gl.uploadBitmap(bmp, mipmaps = true)
        bmp.recycle()
    }

    private fun decodeLogoBitmap(uri: Uri): Bitmap? {
        val mime = context.contentResolver.getType(uri) ?: ""
        val isSvg = mime.contains("svg") || uri.toString().lowercase().endsWith(".svg")
        if (isSvg) {
            try {
                context.contentResolver.openInputStream(uri)?.use { stream ->
                    val svg = SVG.getFromInputStream(stream)
                    val docW = svg.documentWidth.takeIf { it > 0f } ?: 512f
                    val docH = svg.documentHeight.takeIf { it > 0f } ?: 512f
                    val maxSide = 768f
                    val scale = maxSide / maxOf(docW, docH)
                    val w = (docW * scale).toInt().coerceIn(64, 1024)
                    val h = (docH * scale).toInt().coerceIn(64, 1024)
                    svg.setDocumentWidth(w.toFloat())
                    svg.setDocumentHeight(h.toFloat())
                    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                    val canvas = Canvas(bmp)
                    svg.renderToCanvas(canvas)
                    return bmp
                }
            } catch (_: Exception) {}
        }

        return try {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                val opts = BitmapFactory.Options().apply { inScaled = false }
                val decoded = BitmapFactory.decodeStream(stream, null, opts) ?: return null
                // Limitar tamaño máximo a 1024px para ahorrar memoria de textura
                val maxD = maxOf(decoded.width, decoded.height)
                if (maxD > 1024) {
                    val s = 1024f / maxD
                    val scaled = Bitmap.createScaledBitmap(decoded, (decoded.width * s).toInt(), (decoded.height * s).toInt(), true)
                    decoded.recycle()
                    scaled
                } else decoded
            }
        } catch (_: Exception) {
            null
        }
    }

    fun release() {
        if (tex != 0) Gl.deleteTexture(tex)
        prog.release()
    }

    companion object {
        private const val LOGO_VS = """#version 300 es
layout(location = 0) in vec2 aPos;
uniform vec2 uCenter;
uniform vec2 uHalfUnits;
uniform vec2 uFrameUnits;
uniform vec2 uRot; // (cos, sin)
out vec2 vUv;

void main() {
    // Expandimos ligeramente el quad (1.35x) para dar margen al halo de glow exterior
    vec2 pUnit = aPos * uHalfUnits * 1.35;
    vec2 rot = vec2(pUnit.x * uRot.x - pUnit.y * uRot.y, pUnit.x * uRot.y + pUnit.y * uRot.x);
    vec2 ndc = uCenter + rot * (2.0 / uFrameUnits);
    gl_Position = vec4(ndc, 0.0, 1.0);
    // aPos en -1..1 -> uv centrado en 0.5 con margen; fila 0 arriba para Bitmap
    vUv = vec2(aPos.x * 1.35 * 0.5 + 0.5, 0.5 - aPos.y * 1.35 * 0.5);
}
"""
        private const val LOGO_FS = """#version 300 es
precision mediump float;
in vec2 vUv;
uniform sampler2D uTex;
uniform float uOpacity;
uniform float uBrightness;
uniform float uGlow;
uniform vec3 uGlowColor;
uniform vec2 uTexel;
out vec4 fragColor;

vec4 sampleClamped(vec2 uv) {
    if (uv.x < 0.0 || uv.x > 1.0 || uv.y < 0.0 || uv.y > 1.0) return vec4(0.0);
    return texture(uTex, uv);
}

void main() {
    vec4 base = sampleClamped(vUv);
    float glowAlpha = 0.0;
    if (uGlow > 0.01) {
        // Muestreo en anillo de 8 direcciones para halo exterior del alpha del logo
        float r = 10.0 * uTexel.x;
        for (int i = 0; i < 8; i++) {
            float a = float(i) * 0.78539816;
            vec2 off = vec2(cos(a), sin(a)) * r;
            glowAlpha += sampleClamped(vUv + off).a;
            glowAlpha += sampleClamped(vUv + off * 2.2).a * 0.55;
        }
        glowAlpha /= 12.4;
    }

    vec3 glowCol = uGlowColor * glowAlpha * uGlow * 0.9;
    vec3 imgCol = base.rgb * uBrightness;
    float a = clamp(base.a + glowAlpha * uGlow * 0.65 * (1.0 - base.a), 0.0, 1.0) * uOpacity;
    if (a <= 0.002) discard;
    vec3 outRgb = (imgCol * base.a + glowCol * (1.0 - base.a)) * uOpacity;
    fragColor = vec4(outRgb, a);
}
"""
    }
}
