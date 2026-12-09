package com.visualizerstudio.layers

import android.opengl.GLES30
import com.visualizerstudio.audio.AudioAnalysis
import com.visualizerstudio.model.BackgroundConfig
import com.visualizerstudio.model.BackgroundType
import com.visualizerstudio.model.BlendMode
import com.visualizerstudio.model.EffectParam
import com.visualizerstudio.model.EffectsConfig
import com.visualizerstudio.model.MaskConfig
import com.visualizerstudio.model.MaskType
import com.visualizerstudio.model.MirrorEffectMode
import com.visualizerstudio.render.BlurPipeline
import com.visualizerstudio.render.CommonShaders
import com.visualizerstudio.render.Fbo
import com.visualizerstudio.render.Geometry
import com.visualizerstudio.render.Gl
import com.visualizerstudio.render.MaskFrame
import com.visualizerstudio.render.ShaderProgram
import java.nio.ByteBuffer
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Parámetros de transformación del fondo en curso, compartidos entre
 * [BackgroundRenderer] y la máscara `BEHIND_SUBJECT` para alineación exacta.
 */
data class BgTransform(
    val scaleX: Float = 1f,
    val scaleY: Float = 1f,
    val panX: Float = 0f,
    val panY: Float = 0f,
    val active: Boolean = false,
)

/**
 * Compositor de capas con máscaras (incluyendo segmentación detrás del sujeto),
 * modos de mezcla en shader y cadena completa de efectos globales post-proceso.
 */
class CompositorAndEffects {

    private val compProg = ShaderProgram(CommonShaders.FULLSCREEN_VS, COMPOSITE_FS)
    private val trailProg = ShaderProgram(CommonShaders.FULLSCREEN_VS, TRAIL_FS)
    private val kaleidoMirrorProg = ShaderProgram(CommonShaders.FULLSCREEN_VS, KALEIDO_MIRROR_FS)
    private val postProg = ShaderProgram(CommonShaders.FULLSCREEN_VS, POST_FS)

    private var maskTex = 0
    private var maskW = 0
    private var maskH = 0
    private var lastMaskRef: MaskFrame? = null
    private var maskBuf: ByteBuffer? = null

    private var trailFbo: Fbo? = null
    private var trailLastTime = -1.0

    fun uploadMaskIfNeeded(mask: MaskFrame?) {
        if (mask == null || mask === lastMaskRef) return
        lastMaskRef = mask
        if (maskTex == 0 || maskW != mask.width || maskH != mask.height) {
            if (maskTex != 0) Gl.deleteTexture(maskTex)
            maskW = mask.width
            maskH = mask.height
            maskTex = Gl.genTexture()
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, maskTex)
            GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
            GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_R8, maskW, maskH, 0, GLES30.GL_RED, GLES30.GL_UNSIGNED_BYTE, null)
            Gl.setParams(GLES30.GL_TEXTURE_2D, GLES30.GL_LINEAR, GLES30.GL_CLAMP_TO_EDGE)
            maskBuf = ByteBuffer.allocateDirect(maskW * maskH)
        }
        val buf = maskBuf!!
        buf.clear()
        buf.put(mask.data, 0, maskW * maskH)
        buf.position(0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, maskTex)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
        GLES30.glTexSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, maskW, maskH, GLES30.GL_RED, GLES30.GL_UNSIGNED_BYTE, buf)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 4)
    }

    /**
     * Compone [layerTex] (opcionalmente con [glowTex] y [glowAmount]) sobre [baseTex],
     * escribiendo el resultado en [dstFbo].
     */
    fun compositeLayer(
        geom: Geometry,
        baseTex: Int,
        layerTex: Int,
        glowTex: Int,
        glowAmount: Float,
        dstFbo: Fbo,
        blend: BlendMode,
        mask: MaskConfig,
        bgTransform: BgTransform,
        outW: Int,
        outH: Int,
    ) {
        dstFbo.bind()
        Gl.noBlend()
        compProg.use()
        compProg.bindTexture("uBase", 0, baseTex)
        compProg.bindTexture("uLayer", 1, layerTex)
        compProg.set1i("uHasGlow", if (glowTex != 0 && glowAmount > 0.01f) 1 else 0)
        if (glowTex != 0 && glowAmount > 0.01f) {
            compProg.bindTexture("uGlowTex", 2, glowTex)
        }
        compProg.set1f("uGlowAmount", glowAmount)
        compProg.set1i("uBlend", blend.shaderInt())

        val maskMode = when (mask.type) {
            MaskType.NONE -> 0
            MaskType.BEHIND_SUBJECT -> if (maskTex != 0 && bgTransform.active) 1 else 0
            MaskType.RECT -> 2
            MaskType.ELLIPSE -> 3
        }
        compProg.set1i("uMaskMode", maskMode)
        if (maskMode == 1) {
            compProg.bindTexture("uSubjectMask", 3, maskTex)
        }
        compProg.set1i("uMaskInvert", if (mask.invert) 1 else 0)
        compProg.set4f("uMaskRect", mask.cx, mask.cy, mask.hw.coerceAtLeast(0.01f), mask.hh.coerceAtLeast(0.01f))
        compProg.set1f("uMaskFeather", mask.feather.coerceAtLeast(0.002f))
        compProg.set2f("uBgScale", bgTransform.scaleX, bgTransform.scaleY)
        compProg.set2f("uBgPan", bgTransform.panX, bgTransform.panY)
        compProg.set1f("uAspect", outW.toFloat() / maxOf(1, outH))

        geom.drawFullscreen()
    }

    /** Evalúa intensidad de un [EffectParam] modulada por audio. */
    fun evalEffect(
        key: String,
        p: EffectParam,
        analysis: AudioAnalysis,
        reactor: AudioReactor,
        timeSec: Double,
        dtSec: Float,
    ): Float {
        if (!p.enabled) return 0f
        val base = p.intensity.coerceIn(0f, 1.5f)
        if (p.reactivity <= 0.01f) return base
        val audio = (reactor.rawBandEnergy(analysis, timeSec, p.band) * 0.7f +
            reactor.beatAt(analysis, timeSec, p.band, 0.2f) * 0.8f).coerceIn(0f, 1.5f)
        val factor = (1f - p.reactivity) + p.reactivity * audio * 1.4f
        return (base * factor).coerceIn(0f, 2f)
    }

    /**
     * Aplica estelas/trails solo sobre la capa de efectos visuales (sin arrastrar el fondo)
     * o sobre la escena compuesta cuando esté activado.
     */
    fun applyTrails(
        geom: Geometry,
        srcTex: Int,
        dstFbo: Fbo,
        strength: Float,
        w: Int,
        h: Int,
        timeSec: Double,
    ): Int {
        if (strength <= 0.01f) {
            trailLastTime = -1.0
            return srcTex
        }
        val tFbo = trailFbo?.takeIf { it.width == w && it.height == h } ?: run {
            trailFbo?.release()
            Fbo(w, h).also { it.bind(); it.clear(0f, 0f, 0f, 0f); trailFbo = it }
        }
        if (trailLastTime < 0.0 || kotlin.math.abs(timeSec - trailLastTime) > 0.5) {
            tFbo.bind()
            tFbo.clear(0f, 0f, 0f, 0f)
        }
        trailLastTime = timeSec

        val decay = (0.35f + 0.57f * strength.coerceIn(0f, 1f))
        dstFbo.bind()
        Gl.noBlend()
        trailProg.use()
        trailProg.bindTexture("uCurr", 0, srcTex)
        trailProg.bindTexture("uPrev", 1, tFbo.tex)
        trailProg.set1f("uDecay", decay)
        geom.drawFullscreen()

        // Guardar en trailFbo para el próximo frame
        tFbo.bind()
        trailProg.use()
        trailProg.bindTexture("uCurr", 0, dstFbo.tex)
        trailProg.bindTexture("uPrev", 1, dstFbo.tex)
        trailProg.set1f("uDecay", 0f)
        geom.drawFullscreen()

        return dstFbo.tex
    }

    /**
     * Aplica todos los efectos globales de [EffectsConfig] en cadena y dibuja en
     * [targetFboId] (0 = pantalla o Surface del encoder) con viewport (outW, outH).
     */
    fun applyGlobalEffects(
        geom: Geometry,
        blur: BlurPipeline,
        ping: Fbo,
        pong: Fbo,
        srcIsPing: Boolean,
        targetFboId: Int,
        outW: Int,
        outH: Int,
        fx: EffectsConfig,
        analysis: AudioAnalysis,
        reactor: AudioReactor,
        timeSec: Double,
        dtSec: Float,
    ) {
        var curr = if (srcIsPing) ping else pong
        var spare = if (srcIsPing) pong else ping

        // 1. Trails
        val trailsVal = evalEffect("fx_trails", fx.trails, analysis, reactor, timeSec, dtSec)
        if (trailsVal > 0.01f) {
            applyTrails(geom, curr.tex, spare, trailsVal, outW, outH, timeSec)
            val tmp = curr; curr = spare; spare = tmp
        }

        // 2. Caleidoscopio + Espejo (espaciales)
        val kaleidoVal = evalEffect("fx_kaleido", fx.kaleidoscope, analysis, reactor, timeSec, dtSec)
        val mirrorVal = evalEffect("fx_mirror", fx.mirror, analysis, reactor, timeSec, dtSec)
        if (kaleidoVal > 0.01f || mirrorVal > 0.01f) {
            spare.bind()
            Gl.noBlend()
            kaleidoMirrorProg.use()
            kaleidoMirrorProg.bindTexture("uTex", 0, curr.tex)
            kaleidoMirrorProg.set1f("uKaleido", kaleidoVal.coerceIn(0f, 1f))
            kaleidoMirrorProg.set1i("uSegments", fx.kaleidoSegments.coerceIn(3, 16))
            kaleidoMirrorProg.set1f("uMirror", mirrorVal.coerceIn(0f, 1f))
            val mMode = when (fx.mirrorMode) {
                MirrorEffectMode.HORIZONTAL -> 0
                MirrorEffectMode.VERTICAL -> 1
                MirrorEffectMode.QUAD -> 2
                MirrorEffectMode.REFLECTION_BOTTOM -> 3
            }
            kaleidoMirrorProg.set1i("uMirrorMode", mMode)
            kaleidoMirrorProg.set1f("uTime", timeSec.toFloat())
            kaleidoMirrorProg.set1f("uAspect", outW.toFloat() / maxOf(1, outH))
            geom.drawFullscreen()
            val tmp = curr; curr = spare; spare = tmp
        }

        // 3. Bloom (calculado sobre la imagen actual)
        val bloomVal = evalEffect("fx_bloom", fx.bloom, analysis, reactor, timeSec, dtSec)
        val bloomTex = if (bloomVal > 0.01f) {
            blur.blur(geom, curr.tex, outW, outH, threshold = 0.55f, spread = 1.25f)
        } else 0

        // 4. Pase final combinado: bloom + aberración cromática + glitch + VHS + shake + flash + viñeta
        val chromaticVal = evalEffect("fx_chrom", fx.chromatic, analysis, reactor, timeSec, dtSec)
        val glitchVal = evalEffect("fx_glitch", fx.glitch, analysis, reactor, timeSec, dtSec)
        val vhsVal = evalEffect("fx_vhs", fx.vhs, analysis, reactor, timeSec, dtSec)
        val shakeVal = evalEffect("fx_shake", fx.shake, analysis, reactor, timeSec, dtSec)
        val flashVal = evalEffect("fx_flash", fx.flash, analysis, reactor, timeSec, dtSec)
        val vignetteVal = evalEffect("fx_vig", fx.vignette, analysis, reactor, timeSec, dtSec)

        // El shake sólo se activa cuando supera un pequeño umbral o hay pulso
        val shakeBeat = if (fx.shake.enabled) reactor.beatAt(analysis, timeSec, fx.shake.band, 0.14f) else 0f
        val shakeAmp = shakeVal * (0.3f + 0.7f * shakeBeat) * 0.018f
        val shakeX = sin(timeSec * 67.0).toFloat() * shakeAmp
        val shakeY = cos(timeSec * 53.0).toFloat() * shakeAmp

        val flashBeat = if (fx.flash.enabled) reactor.beatAt(analysis, timeSec, fx.flash.band, 0.12f) else 0f
        val flashAdd = (flashVal * flashBeat * 0.65f).coerceIn(0f, 0.85f)

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, targetFboId)
        GLES30.glViewport(0, 0, outW, outH)
        Gl.noBlend()

        postProg.use()
        postProg.bindTexture("uTex", 0, curr.tex)
        postProg.set1i("uHasBloom", if (bloomTex != 0) 1 else 0)
        if (bloomTex != 0) postProg.bindTexture("uBloom", 1, bloomTex)
        postProg.set1f("uBloomIntensity", bloomVal)
        postProg.set1f("uChromatic", chromaticVal)
        postProg.set1f("uGlitch", glitchVal)
        postProg.set1f("uVhs", vhsVal)
        postProg.set2f("uShake", shakeX, shakeY)
        postProg.set1f("uFlash", flashAdd)
        postProg.set1f("uVignette", vignetteVal)
        postProg.set1f("uTime", timeSec.toFloat())
        postProg.set2f("uResolution", outW.toFloat(), outH.toFloat())
        geom.drawFullscreen()
    }

    fun release() {
        if (maskTex != 0) Gl.deleteTexture(maskTex)
        trailFbo?.release()
        compProg.release()
        trailProg.release()
        kaleidoMirrorProg.release()
        postProg.release()
    }

    companion object {
        fun computeBgTransform(bg: BackgroundConfig, srcW: Int, srcH: Int, outW: Int, outH: Int, timeSec: Double, beatStrength: Float): BgTransform {
            if (bg.type == BackgroundType.NONE) return BgTransform(active = false)
            val outAspect = outW.toFloat() / maxOf(1, outH)
            val srcAspect = srcW.coerceAtLeast(1).toFloat() / srcH.coerceAtLeast(1)
            var coverX = 1f; var coverY = 1f
            if (srcAspect > outAspect) coverX = outAspect / srcAspect else coverY = srcAspect / outAspect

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
            return BgTransform(scaleX, scaleY, panX, panY, active = true)
        }

        private const val COMPOSITE_FS = """#version 300 es
precision mediump float;
in vec2 vUv;
uniform sampler2D uBase;
uniform sampler2D uLayer;
uniform sampler2D uGlowTex;
uniform sampler2D uSubjectMask;

uniform int uHasGlow;
uniform float uGlowAmount;
uniform int uBlend;
uniform int uMaskMode; // 0 none, 1 behind_subject, 2 rect, 3 ellipse
uniform int uMaskInvert;
uniform vec4 uMaskRect; // cx, cy, hw, hh (y=0 arriba)
uniform float uMaskFeather;
uniform vec2 uBgScale;
uniform vec2 uBgPan;
uniform float uAspect;

out vec4 fragColor;

float sdBox(vec2 p, vec2 b) {
    vec2 d = abs(p) - b;
    return length(max(d, 0.0)) + min(max(d.x, d.y), 0.0);
}

float evalMask() {
    if (uMaskMode == 0) return 1.0;
    float m = 1.0;
    if (uMaskMode == 1) {
        // Misma proyección que BackgroundRenderer (Bitmap fila 0 arriba)
        vec2 topDown = vec2(vUv.x, 1.0 - vUv.y);
        vec2 bgUv = clamp((topDown - 0.5) * uBgScale + 0.5 + uBgPan, 0.0, 1.0);
        float subject = texture(uSubjectMask, bgUv).r;
        // Detrás del sujeto = visible donde NO hay sujeto
        m = 1.0 - smoothstep(0.32, 0.68, subject);
    } else if (uMaskMode == 2) {
        vec2 p = vec2(vUv.x, 1.0 - vUv.y) - uMaskRect.xy;
        float d = sdBox(p, uMaskRect.zw);
        m = 1.0 - smoothstep(-uMaskFeather, uMaskFeather, d);
    } else if (uMaskMode == 3) {
        vec2 p = (vec2(vUv.x, 1.0 - vUv.y) - uMaskRect.xy) / uMaskRect.zw;
        float d = (length(p) - 1.0) * min(uMaskRect.z, uMaskRect.w);
        m = 1.0 - smoothstep(-uMaskFeather, uMaskFeather, d);
    }
    return uMaskInvert == 1 ? (1.0 - m) : m;
}

vec3 blendOverlay(vec3 b, vec3 s) {
    vec3 lo = 2.0 * b * s;
    vec3 hi = 1.0 - 2.0 * (1.0 - b) * (1.0 - s);
    return mix(lo, hi, step(0.5, b));
}

void main() {
    vec4 base = texture(uBase, vUv);
    vec4 layer = texture(uLayer, vUv);
    if (uHasGlow == 1) {
        vec3 g = texture(uGlowTex, vUv).rgb * uGlowAmount;
        layer.rgb += g;
        layer.a = clamp(layer.a + max(g.r, max(g.g, g.b)) * 0.6, 0.0, 1.0);
    }

    float mask = evalMask();
    layer *= mask;

    float a = clamp(layer.a, 0.0, 1.0);
    if (a <= 0.001) {
        fragColor = base;
        return;
    }

    vec3 srcRgb = layer.rgb / max(a, 1e-4);
    vec3 outRgb;
    if (uBlend == 1) { // ADD
        outRgb = base.rgb + layer.rgb;
    } else if (uBlend == 2) { // SCREEN
        outRgb = 1.0 - (1.0 - base.rgb) * (1.0 - clamp(layer.rgb, 0.0, 1.0));
    } else if (uBlend == 3) { // OVERLAY
        vec3 blended = blendOverlay(base.rgb, clamp(srcRgb, 0.0, 1.0));
        outRgb = mix(base.rgb, blended, a);
    } else if (uBlend == 4) { // MULTIPLY
        vec3 blended = base.rgb * clamp(srcRgb, 0.0, 1.0);
        outRgb = mix(base.rgb, blended, a);
    } else { // NORMAL premultiplicado
        outRgb = base.rgb * (1.0 - a) + layer.rgb;
    }
    fragColor = vec4(clamp(outRgb, 0.0, 1.5), 1.0);
}
"""

        private const val TRAIL_FS = """#version 300 es
precision mediump float;
in vec2 vUv;
uniform sampler2D uCurr;
uniform sampler2D uPrev;
uniform float uDecay;
out vec4 fragColor;

void main() {
    vec4 c = texture(uCurr, vUv);
    vec4 p = texture(uPrev, vUv);
    // Conserva picos brillantes con suavizado temporal sin oscurecer el frame actual
    fragColor = vec4(max(c.rgb, p.rgb * uDecay), 1.0);
}
"""

        private const val KALEIDO_MIRROR_FS = """#version 300 es
precision mediump float;
in vec2 vUv;
uniform sampler2D uTex;
uniform float uKaleido;
uniform int uSegments;
uniform float uMirror;
uniform int uMirrorMode; // 0 H, 1 V, 2 QUAD, 3 REFLECTION_BOTTOM
uniform float uTime;
uniform float uAspect;
out vec4 fragColor;

void main() {
    vec2 uv = vUv;

    if (uMirror > 0.01) {
        vec2 mUv = uv;
        if (uMirrorMode == 0) {
            mUv.x = uv.x < 0.5 ? uv.x : 1.0 - uv.x;
        } else if (uMirrorMode == 1) {
            mUv.y = uv.y < 0.5 ? uv.y : 1.0 - uv.y;
        } else if (uMirrorMode == 2) {
            mUv.x = uv.x < 0.5 ? uv.x : 1.0 - uv.x;
            mUv.y = uv.y < 0.5 ? uv.y : 1.0 - uv.y;
        } else {
            // Reflejo en la parte inferior (en GL y=0 es abajo)
            if (uv.y < 0.35) {
                float dist = 0.35 - uv.y;
                float wave = sin(dist * 75.0 - uTime * 4.5) * 0.008 * dist * 3.0;
                mUv = vec2(clamp(uv.x + wave, 0.0, 1.0), clamp(0.35 + dist, 0.0, 1.0));
                vec3 refl = texture(uTex, mUv).rgb * (0.72 - dist * 1.1);
                vec3 orig = texture(uTex, uv).rgb;
                fragColor = vec4(mix(orig, refl, clamp(uMirror * 1.4, 0.0, 1.0)), 1.0);
                return;
            }
        }
        uv = mix(uv, mUv, clamp(uMirror, 0.0, 1.0));
    }

    if (uKaleido > 0.01) {
        vec2 p = uv - 0.5;
        p.x *= uAspect;
        float r = length(p);
        float a = atan(p.y, p.x);
        float seg = 6.2831853 / float(max(uSegments, 3));
        a = mod(a, seg);
        a = abs(a - seg * 0.5);
        vec2 k = vec2(cos(a), sin(a)) * r;
        k.x /= uAspect;
        vec2 kUv = clamp(k + 0.5, 0.0, 1.0);
        uv = mix(uv, kUv, clamp(uKaleido, 0.0, 1.0));
    }

    fragColor = texture(uTex, uv);
}
"""

        private const val POST_FS = """#version 300 es
precision mediump float;
in vec2 vUv;
uniform sampler2D uTex;
uniform sampler2D uBloom;
uniform int uHasBloom;
uniform float uBloomIntensity;
uniform float uChromatic;
uniform float uGlitch;
uniform float uVhs;
uniform vec2 uShake;
uniform float uFlash;
uniform float uVignette;
uniform float uTime;
uniform vec2 uResolution;
out vec4 fragColor;

float hash11(float p) {
    p = fract(p * 0.1031);
    p *= p + 33.33;
    p *= p + p;
    return fract(p);
}

float hash21(vec2 p) {
    vec3 p3 = fract(vec3(p.xyx) * 0.1031);
    p3 += dot(p3, p3.yzx + 33.33);
    return fract((p3.x + p3.y) * p3.z);
}

void main() {
    vec2 uv = vUv + uShake;
    float tQuant = floor(uTime * 18.0);

    // --- Glitch: bloques horizontales y desplazamiento de bandas ---
    float glitchSplit = 0.0;
    if (uGlitch > 0.01) {
        float row = floor(uv.y * 26.0);
        float rnd = hash11(row + tQuant * 13.7);
        float gate = step(1.0 - clamp(uGlitch * 0.42, 0.0, 0.75), rnd);
        float shift = (hash11(row * 3.1 + tQuant) - 0.5) * 0.12 * uGlitch * gate;
        uv.x += shift;
        glitchSplit = uGlitch * 0.016 * (0.4 + 0.6 * gate);
    }

    // --- VHS: distorsión horizontal en barra de tracking ---
    float vhsShift = 0.0;
    if (uVhs > 0.01) {
        float barPos = fract(uTime * 0.14);
        float bar = exp(-abs(uv.y - barPos) * 28.0);
        vhsShift = (sin(uv.y * 120.0 + uTime * 20.0) * 0.002 + bar * 0.02) * uVhs;
        uv.x += vhsShift;
    }

    uv = clamp(uv, 0.001, 0.999);

    // --- Aberración cromática combinada (Chromatic + Glitch + VHS) ---
    vec2 dir = uv - 0.5;
    float chrom = uChromatic * 0.015 + glitchSplit + uVhs * 0.004;
    vec3 col;
    if (chrom > 0.0005) {
        vec2 off = dir * chrom + vec2(glitchSplit * 0.6 + uVhs * 0.003, 0.0);
        col.r = texture(uTex, clamp(uv + off, 0.0, 1.0)).r;
        col.g = texture(uTex, uv).g;
        col.b = texture(uTex, clamp(uv - off, 0.0, 1.0)).b;
    } else {
        col = texture(uTex, uv).rgb;
    }

    // --- Bloom ---
    if (uHasBloom == 1) {
        col += texture(uBloom, uv).rgb * uBloomIntensity;
    }

    // --- Scanlines y grano para Glitch / VHS ---
    if (uGlitch > 0.01) {
        float scan = 1.0 - 0.18 * uGlitch * (0.5 + 0.5 * sin(uv.y * uResolution.y * 1.4));
        col *= scan;
    }
    if (uVhs > 0.01) {
        float scanVhs = 1.0 - 0.16 * uVhs * (0.5 + 0.5 * sin(uv.y * uResolution.y * 0.85));
        float grain = (hash21(uv * uResolution + fract(uTime) * 317.0) - 0.5) * 0.14 * uVhs;
        // Ligeras barras cálidas/desaturadas tipo cinta
        col = mix(col, col * vec3(1.04, 0.99, 0.95) + grain, 0.85) * scanVhs;
    }

    // --- Flash en beat ---
    col += vec3(uFlash);

    // --- Viñeta pulsante ---
    if (uVignette > 0.01) {
        float d = length(dir * vec2(1.15, 1.0));
        float vig = smoothstep(0.35, 0.95, d);
        col *= 1.0 - vig * clamp(uVignette * 0.85, 0.0, 0.92);
    }

    fragColor = vec4(clamp(col, 0.0, 1.0), 1.0);
}
"""
    }
}
