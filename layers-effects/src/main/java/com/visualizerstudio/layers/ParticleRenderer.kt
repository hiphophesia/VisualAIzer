package com.visualizerstudio.layers

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import android.opengl.GLES30
import com.visualizerstudio.audio.AudioAnalysis
import com.visualizerstudio.model.ParticleLayer
import com.visualizerstudio.model.ParticleMode
import com.visualizerstudio.model.ParticleType
import com.visualizerstudio.render.CommonShaders
import com.visualizerstudio.render.Gl
import com.visualizerstudio.render.SceneAux
import com.visualizerstudio.render.ShaderProgram
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin

/**
 * Renderizador GPU de partículas deterministas / reactivas al audio.
 *
 * Modos:
 * - FALL / RISE / FLOAT: posición calculada en función determinista + fase acumulada por velocidad reactiva,
 *   soportando estrellas, notas, chispas, nieve, confeti, emojis, imagen propia y humo/niebla.
 * - EXPLODE: partículas lanzadas radialmente en cada beat reciente de [AudioAnalysis.recentBeats].
 */
class ParticleRenderer(private val context: Context) {

    private val prog = ShaderProgram(PARTICLE_VS, PARTICLE_FS)
    private val vao = IntArray(1).also { GLES30.glGenVertexArrays(1, it, 0) }[0]
    private val vboQuad = IntArray(1).also { GLES30.glGenBuffers(1, it, 0) }[0]
    private val vboInst = IntArray(1).also { GLES30.glGenBuffers(1, it, 0) }[0]

    private var instArr = FloatArray(1024 * 8)
    private var instBuf: FloatBuffer = Gl.floatBuffer(instArr)

    // Fase de desplazamiento integrada por id de capa
    private val phaseMap = HashMap<String, Double>()
    private var lastTime = -1.0

    // Texturas para EMOJI e IMAGE
    private var emojiTex = 0
    private var emojiKey = ""
    private var emojiCols = 1

    private var customTex = 0
    private var customUri: String? = null

    // Buffer reutilizable para beats recientes
    private val beatAges = FloatArray(8)
    private val beatStrengths = FloatArray(8)

    init {
        val q = floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)
        GLES30.glBindVertexArray(vao)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vboQuad)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, q.size * 4, Gl.floatBuffer(q), GLES30.GL_STATIC_DRAW)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 8, 0)

        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vboInst)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, instArr.size * 4, null, GLES30.GL_DYNAMIC_DRAW)
        // aCenter(2), aSize(1), aAngle(1), aIdx(1), aVal(1), aAlpha(1), aTile(1) -> 32 bytes
        val stride = 32
        GLES30.glEnableVertexAttribArray(1); GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, stride, 0); GLES30.glVertexAttribDivisor(1, 1)
        GLES30.glEnableVertexAttribArray(2); GLES30.glVertexAttribPointer(2, 1, GLES30.GL_FLOAT, false, stride, 8); GLES30.glVertexAttribDivisor(2, 1)
        GLES30.glEnableVertexAttribArray(3); GLES30.glVertexAttribPointer(3, 1, GLES30.GL_FLOAT, false, stride, 12); GLES30.glVertexAttribDivisor(3, 1)
        GLES30.glEnableVertexAttribArray(4); GLES30.glVertexAttribPointer(4, 1, GLES30.GL_FLOAT, false, stride, 16); GLES30.glVertexAttribDivisor(4, 1)
        GLES30.glEnableVertexAttribArray(5); GLES30.glVertexAttribPointer(5, 1, GLES30.GL_FLOAT, false, stride, 20); GLES30.glVertexAttribDivisor(5, 1)
        GLES30.glEnableVertexAttribArray(6); GLES30.glVertexAttribPointer(6, 1, GLES30.GL_FLOAT, false, stride, 24); GLES30.glVertexAttribDivisor(6, 1)
        GLES30.glEnableVertexAttribArray(7); GLES30.glVertexAttribPointer(7, 1, GLES30.GL_FLOAT, false, stride, 28); GLES30.glVertexAttribDivisor(7, 1)
        GLES30.glBindVertexArray(0)
    }

    fun render(
        layer: ParticleLayer,
        analysis: AudioAnalysis,
        reactor: AudioReactor,
        aux: SceneAux,
        outW: Int,
        outH: Int,
        timeSec: Double,
        dtSec: Float,
    ) {
        if (lastTime < 0.0 || kotlin.math.abs(timeSec - lastTime) > 0.4) {
            phaseMap.clear()
        }
        lastTime = timeSec

        val count = layer.count.coerceIn(1, 800)
        val react = reactor.sampleScalar("p_${layer.common.id}", analysis, timeSec, dtSec, layer.reactivity)
        val speedScale = 1f + react * layer.speedReact * 2.5f
        val sizeScale = 1f + react * layer.sizeReact

        // Fase acumulada para movimiento suave que acelera en beats sin saltos
        val prevPhase = phaseMap[layer.common.id] ?: timeSec * layer.speed
        val phase = prevPhase + dtSec * layer.speed * speedScale
        phaseMap[layer.common.id] = phase

        val aspect = outW.toFloat() / maxOf(1, outH)
        val frameWUnits = if (aspect >= 1f) aspect else 1f
        val frameHUnits = if (aspect >= 1f) 1f else 1f / aspect
        val uToNdcX = 2f / frameWUnits
        val uToNdcY = 2f / frameHUnits

        // Centro de emisión de la capa en NDC
        val originNdcX = (layer.common.transform.x - 0.5f) * 2f
        val originNdcY = (0.5f - layer.common.transform.y) * 2f

        ensureAssets(layer)
        ensureCapacity(count * 8)

        var rendered = 0
        val baseSize = layer.size.coerceIn(0.004f, 0.25f) * layer.common.transform.scale * sizeScale

        if (layer.mode == ParticleMode.EXPLODE) {
            val ch = analysis.channelFor(layer.reactivity.minHz(), layer.reactivity.maxHz())
            val beatN = analysis.recentBeats(timeSec, ch, 1.4f, beatAges, beatStrengths)
            if (beatN == 0) return
            val perBeat = (count / beatN).coerceAtLeast(8)
            var off = 0
            for (b in 0 until beatN) {
                val age = beatAges[b]
                val strength = beatStrengths[b]
                val life = 1.25f
                if (age > life) continue
                val normAge = age / life
                val fade = (1f - normAge) * (1f - normAge)
                val radialSpeed = (0.25f + layer.speed * 1.8f) * (0.6f + 0.8f * strength) * layer.spread.coerceIn(0.15f, 1.5f)

                for (i in 0 until perBeat) {
                    if (rendered >= count) break
                    val h1 = hash(b * 997 + i * 31)
                    val h2 = hash(b * 613 + i * 73 + 7)
                    val h3 = hash(b * 331 + i * 17 + 19)
                    val ang = h1 * 2.0 * PI
                    val spd = radialSpeed * (0.4f + 0.9f * h2)
                    // Desaceleración suave y gravedad sutil
                    val dist = spd * (1f - exp(-age * 3.5f)) * 0.65f
                    val dx = cos(ang).toFloat() * dist
                    val dy = sin(ang).toFloat() * dist - 0.08f * age * age

                    instArr[off++] = originNdcX + dx * uToNdcX
                    instArr[off++] = originNdcY + dy * uToNdcY
                    instArr[off++] = baseSize * (0.55f + 0.75f * h3) * (1f - 0.3f * normAge)
                    instArr[off++] = (ang + timeSec * layer.spin * (h2 - 0.5f) * 6.0).toFloat()
                    instArr[off++] = h3
                    instArr[off++] = react.coerceIn(0f, 1.5f)
                    instArr[off++] = fade * layer.common.opacity
                    instArr[off++] = (i % maxOf(1, emojiCols)).toFloat()
                    rendered++
                }
            }
        } else {
            var off = 0
            val spreadX = layer.spread.coerceIn(0.2f, 1.5f)
            for (i in 0 until count) {
                val h1 = hash(i * 197 + 11)
                val h2 = hash(i * 389 + 29)
                val h3 = hash(i * 641 + 53)
                val h4 = hash(i * 919 + 83)

                val pSpeed = 0.5f + 0.9f * h2
                val progY = ((h1 + phase * pSpeed * 0.5) % 1.0).toFloat()

                val nx: Float
                val ny: Float
                val fade: Float
                when (layer.mode) {
                    ParticleMode.FALL -> {
                        val sway = sin(timeSec * (0.7 + h3 * 1.5) + h4 * 6.28).toFloat() * 0.05f * spreadX
                        nx = ((h4 - 0.5f) * 2f * spreadX + sway).coerceIn(-1.2f, 1.2f)
                        ny = 1.15f - progY * 2.3f
                        fade = smoothEdge(progY)
                    }
                    ParticleMode.RISE -> {
                        val sway = sin(timeSec * (0.9 + h3 * 1.8) + h4 * 6.28).toFloat() * 0.06f * spreadX
                        nx = ((h4 - 0.5f) * 2f * spreadX + sway).coerceIn(-1.2f, 1.2f)
                        ny = -1.15f + progY * 2.3f
                        fade = smoothEdge(progY)
                    }
                    ParticleMode.FLOAT -> {
                        val fx = sin(timeSec * (0.35 + h2 * 0.5) + h1 * 6.28).toFloat()
                        val fy = cos(timeSec * (0.28 + h3 * 0.5) + h4 * 6.28).toFloat()
                        nx = ((h1 - 0.5f) * 1.8f * spreadX + fx * 0.25f)
                        ny = ((h4 - 0.5f) * 1.8f * spreadX + fy * 0.25f)
                        fade = 0.55f + 0.45f * sin(timeSec * (0.6 + h2) + h3 * 6.28).toFloat()
                    }
                    ParticleMode.EXPLODE -> { nx = 0f; ny = 0f; fade = 0f }
                }

                val px = (layer.common.transform.x - 0.5f) * 2f + nx
                val py = (0.5f - layer.common.transform.y) * 2f + ny
                val sz = if (layer.particle == ParticleType.SMOKE) baseSize * (2.5f + 2.0f * h3) else baseSize * (0.5f + 0.9f * h3)
                val angle = if (layer.particle == ParticleType.SPARKS) {
                    if (layer.mode == ParticleMode.FALL) (-PI / 2).toFloat() else (PI / 2).toFloat()
                } else {
                    (h4 * 6.28 + timeSec * layer.spin * (if (i % 2 == 0) 1 else -1) * 4.0).toFloat()
                }

                instArr[off++] = px
                instArr[off++] = py
                instArr[off++] = sz
                instArr[off++] = angle
                instArr[off++] = h1
                instArr[off++] = react.coerceIn(0f, 1.5f)
                instArr[off++] = fade.coerceIn(0f, 1f) * layer.common.opacity
                instArr[off++] = (i % maxOf(1, emojiCols)).toFloat()
                rendered++
            }
        }

        if (rendered == 0) return

        uploadInstances(rendered * 8)

        Gl.blendPremultiplied()
        prog.use()
        SpectrumRenderer.setColorUniforms(prog, layer.color, aux, timeSec)
        prog.set2f("uFrameUnits", frameWUnits, frameHUnits)
        prog.set1f("uGlow", layer.glow)
        prog.set1i("uType", particleTypeInt(layer.particle))
        prog.set1i("uTileCount", maxOf(1, emojiCols))

        val tex = when (layer.particle) {
            ParticleType.EMOJI -> emojiTex
            ParticleType.IMAGE -> customTex
            else -> 0
        }
        prog.set1i("uHasTex", if (tex != 0) 1 else 0)
        if (tex != 0) prog.bindTexture("uTex", 0, tex)

        GLES30.glBindVertexArray(vao)
        GLES30.glDrawArraysInstanced(GLES30.GL_TRIANGLE_STRIP, 0, 4, rendered)
        GLES30.glBindVertexArray(0)
    }

    private fun smoothEdge(p: Float): Float {
        val fadeIn = (p / 0.12f).coerceIn(0f, 1f)
        val fadeOut = ((1f - p) / 0.15f).coerceIn(0f, 1f)
        return fadeIn * fadeOut
    }

    private fun particleTypeInt(t: ParticleType): Int = when (t) {
        ParticleType.STARS -> 0
        ParticleType.NOTES -> 1
        ParticleType.SPARKS -> 2
        ParticleType.SNOW -> 3
        ParticleType.CONFETTI -> 4
        ParticleType.EMOJI -> 5
        ParticleType.IMAGE -> 6
        ParticleType.SMOKE -> 7
    }

    private fun ensureAssets(layer: ParticleLayer) {
        if (layer.particle == ParticleType.EMOJI) {
            val glyphs = splitGraphemes(layer.emoji.ifBlank { "✨" })
            val key = glyphs.joinToString("|")
            if (key != emojiKey || emojiTex == 0) {
                if (emojiTex != 0) Gl.deleteTexture(emojiTex)
                emojiCols = glyphs.size.coerceIn(1, 16)
                val cell = 96
                val bmp = Bitmap.createBitmap(cell * emojiCols, cell, Bitmap.Config.ARGB_8888)
                val c = Canvas(bmp)
                val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    textSize = 68f
                    textAlign = Paint.Align.CENTER
                    color = Color.WHITE
                }
                val fm = p.fontMetrics
                val baseline = cell / 2f - (fm.ascent + fm.descent) / 2f
                for (i in 0 until emojiCols) {
                    c.drawText(glyphs[i], i * cell + cell / 2f, baseline, p)
                }
                emojiTex = Gl.uploadBitmap(bmp)
                bmp.recycle()
                emojiKey = key
            }
        }
        if (layer.particle == ParticleType.IMAGE) {
            if (layer.imageUri != customUri) {
                if (customTex != 0) { Gl.deleteTexture(customTex); customTex = 0 }
                customUri = layer.imageUri
                val uriStr = layer.imageUri
                if (!uriStr.isNullOrBlank()) {
                    try {
                        context.contentResolver.openInputStream(Uri.parse(uriStr))?.use { stream ->
                            val opts = BitmapFactory.Options().apply { inScaled = false }
                            BitmapFactory.decodeStream(stream, null, opts)?.let { b ->
                                customTex = Gl.uploadBitmap(b)
                                b.recycle()
                            }
                        }
                    } catch (_: Exception) {}
                }
            }
        }
    }

    private fun splitGraphemes(s: String): List<String> {
        val out = ArrayList<String>()
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            var next = i + Character.charCount(cp)
            // Unir selectores de variación / ZWJ
            while (next < s.length) {
                val ncp = s.codePointAt(next)
                if (ncp == 0xFE0F || ncp == 0x200D) {
                    next += Character.charCount(ncp)
                    if (ncp == 0x200D && next < s.length) {
                        val after = s.codePointAt(next)
                        next += Character.charCount(after)
                    }
                } else break
            }
            val g = s.substring(i, next)
            if (g.isNotBlank()) out.add(g)
            i = next
        }
        return if (out.isEmpty()) listOf("✨") else out
    }

    private fun hash(n: Int): Float {
        var x = n xor (n shl 13)
        x = x xor (x ushr 17)
        x = x xor (x shl 5)
        return ((x and 0x7FFFFFFF) / 2147483647f)
    }

    private fun ensureCapacity(needed: Int) {
        if (instArr.size < needed) {
            instArr = FloatArray(needed)
            instBuf = ByteBuffer.allocateDirect(needed * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        }
    }

    private fun uploadInstances(floatCount: Int) {
        if (instBuf.capacity() < floatCount) {
            instBuf = ByteBuffer.allocateDirect(floatCount * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        }
        instBuf.clear()
        instBuf.put(instArr, 0, floatCount)
        instBuf.position(0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vboInst)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, floatCount * 4, instBuf, GLES30.GL_DYNAMIC_DRAW)
    }

    fun release() {
        if (emojiTex != 0) Gl.deleteTexture(emojiTex)
        if (customTex != 0) Gl.deleteTexture(customTex)
        prog.release()
        GLES30.glDeleteVertexArrays(1, intArrayOf(vao), 0)
        GLES30.glDeleteBuffers(1, intArrayOf(vboQuad, vboInst), 0)
    }

    companion object {
        private const val PARTICLE_VS = """#version 300 es
layout(location = 0) in vec2 aQuad;
layout(location = 1) in vec2 aCenter;
layout(location = 2) in float aSize;
layout(location = 3) in float aAngle;
layout(location = 4) in float aIdx;
layout(location = 5) in float aVal;
layout(location = 6) in float aAlpha;
layout(location = 7) in float aTile;

uniform vec2 uFrameUnits;
out vec2 vLocal;
out float vIdx;
out float vVal;
out float vAlpha;
out float vTile;

void main() {
    float c = cos(aAngle);
    float s = sin(aAngle);
    vec2 rot = vec2(aQuad.x * c - aQuad.y * s, aQuad.x * s + aQuad.y * c);
    vec2 offsetNdc = rot * aSize * (2.0 / uFrameUnits);
    gl_Position = vec4(aCenter + offsetNdc, 0.0, 1.0);
    vLocal = aQuad;
    vIdx = aIdx;
    vVal = aVal;
    vAlpha = aAlpha;
    vTile = aTile;
}
"""
        private const val PARTICLE_FS = """#version 300 es
precision mediump float;
in vec2 vLocal;
in float vIdx;
in float vVal;
in float vAlpha;
in float vTile;

${CommonShaders.COLOR_FUNCS}

uniform int uType;
uniform int uHasTex;
uniform int uTileCount;
uniform sampler2D uTex;
uniform float uGlow;

out vec4 fragColor;

float sdStar5(vec2 p, float r, float rf) {
    const vec2 k1 = vec2(0.809016994375, -0.587785252292);
    const vec2 k2 = vec2(-k1.x, k1.y);
    p.x = abs(p.x);
    p -= 2.0 * max(dot(k1, p), 0.0) * k1;
    p -= 2.0 * max(dot(k2, p), 0.0) * k2;
    p.x = abs(p.x);
    p.y -= r;
    vec2 ba = rf * vec2(-k1.y, k1.x) - vec2(0.0, 1.0);
    float h = clamp(dot(p, ba) / dot(ba, ba), 0.0, r);
    return length(p - ba * h) * sign(p.y * ba.x - p.x * ba.y);
}

float sdBox(vec2 p, vec2 b) {
    vec2 d = abs(p) - b;
    return length(max(d, 0.0)) + min(max(d.x, d.y), 0.0);
}

void main() {
    vec2 p = vLocal;
    if (uType == 5 || uType == 6) {
        if (uHasTex == 0) discard;
        vec2 uv = vec2(p.x * 0.5 + 0.5, 0.5 - p.y * 0.5);
        if (uType == 5) {
            uv.x = (uv.x + vTile) / float(max(uTileCount, 1));
        }
        vec4 t = texture(uTex, uv);
        float a = t.a * vAlpha;
        if (a <= 0.004) discard;
        fragColor = vec4(t.rgb * vAlpha, a);
        return;
    }

    float shapeAlpha = 0.0;
    vec3 col = layerColor(vIdx, 0.5, vVal);

    if (uType == 0) { // Estrella
        float d = sdStar5(p, 0.72, 0.45);
        shapeAlpha = 1.0 - smoothstep(-0.08, 0.08, d);
        shapeAlpha = max(shapeAlpha, exp(-dot(p, p) * 6.0) * 0.4 * clamp(uGlow, 0.0, 2.0));
    } else if (uType == 1) { // Nota musical SDF (cabeza ovalada + plica + corchete)
        vec2 q = p - vec2(-0.18, -0.35);
        float head = length(vec2(q.x * 0.9, q.y * 1.25)) - 0.28;
        float stem = sdBox(p - vec2(0.06, 0.10), vec2(0.06, 0.45));
        float flag = sdBox(vec2(p.x - 0.25, p.y - 0.44 + p.x * 0.35), vec2(0.22, 0.08));
        float d = min(head, min(stem, flag));
        shapeAlpha = 1.0 - smoothstep(-0.06, 0.06, d);
    } else if (uType == 2) { // Chispa alargada
        float r = length(vec2(p.x * 3.2, p.y * 0.9));
        shapeAlpha = exp(-r * r * 3.8);
    } else if (uType == 3) { // Nieve suave
        float r = length(p);
        shapeAlpha = 1.0 - smoothstep(0.25, 0.95, r);
    } else if (uType == 4) { // Confeti multicolor
        float d = sdBox(p, vec2(0.75, 0.40));
        shapeAlpha = 1.0 - smoothstep(-0.06, 0.06, d);
        col = hsv2rgb(vec3(fract(vIdx * 3.71), 0.85, 1.0));
    } else { // Humo / niebla (uType == 7)
        float r = length(p);
        shapeAlpha = exp(-r * r * 3.2) * 0.35;
    }

    float a = shapeAlpha * vAlpha;
    if (a <= 0.002) discard;
    col *= (1.0 + uGlow * 0.35);
    fragColor = vec4(col * a, a);
}
"""
    }
}
