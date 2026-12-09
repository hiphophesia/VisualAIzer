package com.visualizerstudio.layers

import android.graphics.Bitmap
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.opengl.Matrix
import com.visualizerstudio.audio.AudioAnalysis
import com.visualizerstudio.audio.dsp.Envelope
import com.visualizerstudio.model.AudioReactivity
import com.visualizerstudio.model.BackgroundConfig
import com.visualizerstudio.model.BackgroundType
import com.visualizerstudio.model.BlendMode
import com.visualizerstudio.model.FrequencyBand
import com.visualizerstudio.model.ReactionType
import com.visualizerstudio.render.CommonShaders
import com.visualizerstudio.render.Geometry
import com.visualizerstudio.render.Gl
import com.visualizerstudio.render.ShaderProgram
import com.visualizerstudio.render.VideoBackgroundSource
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin

/**
 * Evaluador de reactividad al audio. Mantiene estado suavizado (Envelope) por
 * clave de capa o efecto, y calcula un escalar 0..N a partir del [AudioAnalysis].
 *
 * Para exportación offline determinista o saltos de tiempo grandes (>0.25s),
 * avanza/reinicia las envolventes de forma limpia.
 */
class AudioReactor {
    private val envs = HashMap<String, Envelope>()
    private val bandBuf = FloatArray(128)
    private val waveBuf = FloatArray(AudioAnalysis.WAVE_POINTS)
    private var lastTime = -1.0

    fun beginFrame(t: Double) {
        if (lastTime < 0.0 || kotlin.math.abs(t - lastTime) > 0.35) {
            envs.clear()
        }
        lastTime = t
    }

    fun dt(prev: Double, curr: Double): Float {
        val d = (curr - prev).toFloat()
        return if (d in 0.001f..0.25f) d else 1f / 60f
    }

    /** Energía instantánea (sin suavizado) para una banda. */
    fun rawBandEnergy(a: AudioAnalysis, t: Double, band: FrequencyBand, customMin: Float = 60f, customMax: Float = 8000f): Float {
        return when (band) {
            FrequencyBand.FULL -> a.energy(t, AudioAnalysis.CH_FULL)
            FrequencyBand.BASS -> a.energy(t, AudioAnalysis.CH_BASS)
            FrequencyBand.MID -> a.energy(t, AudioAnalysis.CH_MID)
            FrequencyBand.TREBLE -> a.energy(t, AudioAnalysis.CH_TREBLE)
            FrequencyBand.SUB_BASS -> a.rangeEnergy(t, band.minHz, band.maxHz)
            FrequencyBand.LOW_MID -> a.rangeEnergy(t, band.minHz, band.maxHz)
            FrequencyBand.HIGH_MID -> a.rangeEnergy(t, band.minHz, band.maxHz)
            FrequencyBand.CUSTOM -> a.rangeEnergy(t, customMin, customMax)
        }
    }

    /** Pulso de beat determinista en [t]. */
    fun beatAt(a: AudioAnalysis, t: Double, band: FrequencyBand, decaySec: Float = 0.22f): Float {
        val ch = a.channelFor(band.minHz, band.maxHz)
        return a.beatEnvelope(t, ch, decaySec)
    }

    /** Evalúa [AudioReactivity] en [t] con suavizado attack/release. */
    fun sampleScalar(key: String, a: AudioAnalysis, t: Double, dtSec: Float, r: AudioReactivity): Float {
        val raw = when (r.reaction) {
            ReactionType.AMPLITUDE -> rawBandEnergy(a, t, r.band, r.customMinHz, r.customMaxHz)
            ReactionType.PEAK -> {
                val e = rawBandEnergy(a, t, r.band, r.customMinHz, r.customMaxHz)
                val b = beatAt(a, t, r.band, 0.16f)
                maxOf(e, b)
            }
            ReactionType.BEAT -> beatAt(a, t, r.band, 0.22f)
            ReactionType.SHOCKWAVE -> beatAt(a, t, r.band, 0.35f)
        }
        val env = envs.getOrPut(key) { Envelope(r.attackMs, r.releaseMs) }
        env.attackMs = r.attackMs
        env.releaseMs = r.releaseMs
        val scaled = (raw * r.sensitivity).coerceIn(0f, 2f) * r.gain
        return env.step(scaled, dtSec)
    }

    /**
     * Calcula N barras/muestras suavizadas (0..~2) para una capa de espectro,
     * filtradas por su banda y modo de reacción.
     */
    private val arrayEnvs = HashMap<String, FloatArray>()

    fun sampleSpectrum(
        key: String,
        a: AudioAnalysis,
        t: Double,
        dtSec: Float,
        count: Int,
        r: AudioReactivity,
        isWaveform: Boolean,
        out: FloatArray,
    ) {
        val prev = arrayEnvs.getOrPut(key) { FloatArray(count) }.let {
            if (it.size != count) FloatArray(count).also { n -> arrayEnvs[key] = n } else it
        }
        val atk = Envelope.coef(dtSec, r.attackMs)
        val rel = Envelope.coef(dtSec, r.releaseMs)

        if (isWaveform) {
            a.waveformAt(t, waveBuf)
            val n = AudioAnalysis.WAVE_POINTS
            for (i in 0 until count) {
                val pos = i.toFloat() / maxOf(1, count - 1) * (n - 1)
                val i0 = pos.toInt().coerceIn(0, n - 2)
                val f = pos - i0
                val w = (waveBuf[i0] * (1 - f) + waveBuf[i0 + 1] * f) * r.sensitivity * r.gain
                val cur = prev[i]
                val k = if (kotlin.math.abs(w) > kotlin.math.abs(cur)) atk else rel
                val next = cur + (w - cur) * k
                prev[i] = next
                out[i] = next
            }
            return
        }

        a.bandsAt(t, bandBuf)
        val lo = a.bandIndexForHz(r.minHz())
        val hi = a.bandIndexForHz(r.maxHz()).coerceAtLeast(lo + 1f)
        val span = hi - lo
        val beat = if (r.reaction == ReactionType.BEAT || r.reaction == ReactionType.SHOCKWAVE) {
            beatAt(a, t, r.band, 0.25f)
        } else 0f

        for (i in 0 until count) {
            val pos = lo + (i.toFloat() / maxOf(1, count - 1)) * (span - 1f).coerceAtLeast(0f)
            val b0 = pos.toInt().coerceIn(0, a.bandCount - 2)
            val f = (pos - b0).coerceIn(0f, 1f)
            var v = bandBuf[b0] * (1f - f) + bandBuf[b0 + 1] * f
            v = when (r.reaction) {
                ReactionType.AMPLITUDE -> v
                ReactionType.PEAK -> maxOf(v, prev[i] * 0.96f)
                ReactionType.BEAT -> v * (0.35f + 0.95f * beat)
                ReactionType.SHOCKWAVE -> {
                    val wavePos = ((t * 2.2) % 1.0).toFloat()
                    val dist = kotlin.math.abs(i.toFloat() / maxOf(1, count - 1) - wavePos)
                    val pulse = exp(-dist * 10f) * beat
                    v * 0.6f + pulse
                }
            }
            val target = (v * r.sensitivity).coerceIn(0f, 1.8f) * r.gain
            val cur = prev[i]
            val k = if (target > cur) atk else rel
            val next = cur + (target - cur) * k
            prev[i] = next
            out[i] = next
        }
    }
}

/**
 * Renderiza el fondo (color sólido, imagen estática o vídeo OES) con ajuste "cover"
 * automático para cualquier relación de aspecto de salida, más zoom/pan, Ken Burns
 * suave y pulso/vibración al beat.
 */
class BackgroundRenderer {

    private val imgProg = ShaderProgram(CommonShaders.FULLSCREEN_VS, BG_2D_FS)
    private val oesProg: ShaderProgram = createOesProgram()
    private val idMat = FloatArray(16).also { Matrix.setIdentityM(it, 0) }
    private var bmpTex = 0
    private var bmpW = 1
    private var bmpH = 1

    private fun createOesProgram(): ShaderProgram {
        val exts = GLES30.glGetString(GLES30.GL_EXTENSIONS) ?: ""
        if (exts.contains("GL_OES_EGL_image_external_essl3")) {
            try {
                return ShaderProgram(CommonShaders.FULLSCREEN_VS, BG_OES_ESSL3_FS)
            } catch (_: Throwable) {}
        }
        if (exts.contains("GL_OES_EGL_image_external_OES")) {
            try {
                return ShaderProgram(CommonShaders.FULLSCREEN_VS, BG_OES_FS)
            } catch (_: Throwable) {}
        }
        return try {
            ShaderProgram(FULLSCREEN_VS_100, BG_OES_100_FS)
        } catch (_: Throwable) {
            // Último recurso: reutilizar copia 2D para no abortar la creación de la escena
            ShaderProgram(CommonShaders.FULLSCREEN_VS, BG_2D_FS)
        }
    }

    fun setImage(bitmap: Bitmap?) {
        if (bmpTex != 0) {
            Gl.deleteTexture(bmpTex)
            bmpTex = 0
        }
        if (bitmap != null) {
            bmpW = bitmap.width.coerceAtLeast(1)
            bmpH = bitmap.height.coerceAtLeast(1)
            bmpTex = Gl.uploadBitmap(bitmap)
        }
    }

    fun render(
        geom: Geometry,
        bg: BackgroundConfig,
        video: VideoBackgroundSource?,
        outW: Int,
        outH: Int,
        timeSec: Double,
        beatStrength: Float,
    ): BgTransform {
        val outAspect = outW.toFloat() / maxOf(1, outH)
        val useVideo = bg.type == BackgroundType.VIDEO && video != null && video.oesTexture != 0
        val useImg = bg.type == BackgroundType.IMAGE && bmpTex != 0

        if (!useVideo && !useImg) {
            val r = ((bg.solidColor shr 16) and 0xFF) / 255f
            val g = ((bg.solidColor shr 8) and 0xFF) / 255f
            val b = (bg.solidColor and 0xFF) / 255f
            val pulse = 1f + beatStrength * bg.beatPulse * 0.25f
            GLES30.glClearColor((r * pulse).coerceAtMost(1f), (g * pulse).coerceAtMost(1f), (b * pulse).coerceAtMost(1f), 1f)
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
            return BgTransform(active = false)
        }

        val srcW = if (useVideo) video!!.videoWidth.coerceAtLeast(1) else bmpW
        val srcH = if (useVideo) video!!.videoHeight.coerceAtLeast(1) else bmpH
        val srcAspect = srcW.toFloat() / srcH

        // Ajuste "cover": cubre el fotograma sin deformar.
        var coverX = 1f
        var coverY = 1f
        if (srcAspect > outAspect) {
            coverX = outAspect / srcAspect
        } else {
            coverY = srcAspect / outAspect
        }

        val kbZoom = if (bg.kenBurns) (1f + bg.kenBurnsAmount * (0.5f - 0.5f * cos(timeSec * bg.kenBurnsSpeed * 2 * PI).toFloat())) else 1f
        val kbPanX = if (bg.kenBurns) sin(timeSec * bg.kenBurnsSpeed * 1.3).toFloat() * 0.35f else 0f
        val kbPanY = if (bg.kenBurns) cos(timeSec * bg.kenBurnsSpeed * 0.9).toFloat() * 0.35f else 0f

        val pulseScale = 1f + beatStrength * bg.beatPulse * 0.12f
        val totalZoom = (bg.zoom.coerceIn(0.5f, 4f)) * kbZoom * pulseScale
        val scaleX = coverX / totalZoom
        val scaleY = coverY / totalZoom

        val shakeAmp = beatStrength * bg.beatShake * 0.02f
        val shakeX = sin(timeSec * 57.0).toFloat() * shakeAmp
        val shakeY = cos(timeSec * 43.0).toFloat() * shakeAmp

        val marginX = (1f - scaleX).coerceAtLeast(0f) * 0.5f
        val marginY = (1f - scaleY).coerceAtLeast(0f) * 0.5f
        val panX = (bg.panX + kbPanX).coerceIn(-1f, 1f) * marginX + shakeX
        val panY = (bg.panY + kbPanY).coerceIn(-1f, 1f) * marginY + shakeY

        Gl.noBlend()
        if (useVideo) {
            video!!.updateTexture()
            oesProg.use()
            oesProg.bindTexture("uTex", 0, video.oesTexture, GLES11Ext.GL_TEXTURE_EXTERNAL_OES)
            oesProg.setMat4("uStMatrix", video.stMatrix)
            oesProg.set2f("uScale", scaleX, scaleY)
            oesProg.set2f("uPan", panX, -panY)
            oesProg.set1f("uDim", bg.dim.coerceIn(0f, 0.95f))
            geom.drawFullscreen()
        } else {
            imgProg.use()
            imgProg.bindTexture("uTex", 0, bmpTex)
            imgProg.setMat4("uStMatrix", idMat)
            imgProg.set2f("uScale", scaleX, scaleY)
            imgProg.set2f("uPan", panX, panY)
            imgProg.set1f("uDim", bg.dim.coerceIn(0f, 0.95f))
            geom.drawFullscreen()
        }
        return BgTransform(scaleX, scaleY, panX, panY, active = true)
    }

    /** Mapea coords de imagen normalizadas (0..1, y arriba=0) teniendo en cuenta el cover actual. */
    fun release() {
        if (bmpTex != 0) Gl.deleteTexture(bmpTex)
        imgProg.release()
        oesProg.release()
    }

    companion object {
        private const val BG_BODY = """
in vec2 vUv;
uniform mat4 uStMatrix;
uniform vec2 uScale;
uniform vec2 uPan;
uniform float uDim;
out vec4 fragColor;

vec2 bgUv(vec2 uv) {
    // Centro en 0.5, aplicar scale (cover + zoom) y pan.
    return (uv - 0.5) * uScale + 0.5 + uPan;
}
"""
        private const val BG_2D_FS = """#version 300 es
precision mediump float;
uniform sampler2D uTex;
$BG_BODY
void main() {
    // Bitmap tiene fila 0 arriba → invertir Y para GL
    vec2 uv = bgUv(vec2(vUv.x, 1.0 - vUv.y));
    vec4 c = texture(uTex, clamp(uv, 0.0, 1.0));
    fragColor = vec4(c.rgb * (1.0 - uDim), 1.0);
}
"""
        private const val BG_OES_ESSL3_FS = """#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision mediump float;
uniform samplerExternalOES uTex;
$BG_BODY
void main() {
    vec2 uv = bgUv(vUv);
    vec4 st = uStMatrix * vec4(clamp(uv, 0.0, 1.0), 0.0, 1.0);
    vec4 c = texture(uTex, st.xy);
    fragColor = vec4(c.rgb * (1.0 - uDim), 1.0);
}
"""
        private const val BG_OES_FS = """#version 300 es
#extension GL_OES_EGL_image_external_OES : require
precision mediump float;
uniform samplerExternalOES uTex;
$BG_BODY
void main() {
    vec2 uv = bgUv(vUv);
    vec4 st = uStMatrix * vec4(clamp(uv, 0.0, 1.0), 0.0, 1.0);
    vec4 c = texture(uTex, st.xy);
    fragColor = vec4(c.rgb * (1.0 - uDim), 1.0);
}
"""
        private const val FULLSCREEN_VS_100 = """#version 100
attribute vec2 aPos;
varying vec2 vUv;
void main() {
    vUv = aPos * 0.5 + 0.5;
    gl_Position = vec4(aPos, 0.0, 1.0);
}
"""
        private const val BG_OES_100_FS = """#version 100
#extension GL_OES_EGL_image_external : require
precision mediump float;
varying vec2 vUv;
uniform samplerExternalOES uTex;
uniform mat4 uStMatrix;
uniform vec2 uScale;
uniform vec2 uPan;
uniform float uDim;
void main() {
    vec2 uv = (vUv - 0.5) * uScale + 0.5 + uPan;
    vec4 st = uStMatrix * vec4(clamp(uv, 0.0, 1.0), 0.0, 1.0);
    vec4 c = texture2D(uTex, st.xy);
    gl_FragColor = vec4(c.rgb * (1.0 - uDim), 1.0);
}
"""
    }
}

/** Utilidad para activar el BlendMode de una capa en un compositor. */
fun BlendMode.shaderInt(): Int = when (this) {
    BlendMode.NORMAL -> 0
    BlendMode.ADD -> 1
    BlendMode.SCREEN -> 2
    BlendMode.OVERLAY -> 3
    BlendMode.MULTIPLY -> 4
}
