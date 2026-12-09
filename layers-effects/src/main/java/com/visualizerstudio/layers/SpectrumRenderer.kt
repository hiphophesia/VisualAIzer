package com.visualizerstudio.layers

import android.opengl.GLES30
import com.visualizerstudio.audio.AudioAnalysis
import com.visualizerstudio.model.ColorConfig
import com.visualizerstudio.model.ColorMode
import com.visualizerstudio.model.DataSource
import com.visualizerstudio.model.MirrorMode
import com.visualizerstudio.model.MotionType
import com.visualizerstudio.model.SpectrumLayer
import com.visualizerstudio.model.SpectrumShape
import com.visualizerstudio.model.SpectrumStyle
import com.visualizerstudio.render.CommonShaders
import com.visualizerstudio.render.Gl
import com.visualizerstudio.render.SceneAux
import com.visualizerstudio.render.ShaderProgram
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Renderizador GPU de capas [SpectrumLayer].
 * Todo el sombreado, antialiasing SDF, esquinas redondeadas y coloración
 * se ejecutan en OpenGL ES 3.0.
 */
class SpectrumRenderer {

    private val barProg = ShaderProgram(BAR_VS, BAR_FS)
    private val dotProg = ShaderProgram(DOT_VS, DOT_FS)
    private val meshProg = ShaderProgram(MESH_VS, MESH_FS)

    private val vaoBar = IntArray(1).also { GLES30.glGenVertexArrays(1, it, 0) }[0]
    private val vboQuad = IntArray(1).also { GLES30.glGenBuffers(1, it, 0) }[0]
    private val vboInst = IntArray(1).also { GLES30.glGenBuffers(1, it, 0) }[0]

    private val vaoMesh = IntArray(1).also { GLES30.glGenVertexArrays(1, it, 0) }[0]
    private val vboMesh = IntArray(1).also { GLES30.glGenBuffers(1, it, 0) }[0]

    private var instArr = FloatArray(512 * 8)
    private var instBuf: FloatBuffer = Gl.floatBuffer(instArr)

    // Malla triángulo-tira: máx ~1026 vértices × 5 floats (x, y, idx, ht, val)
    private var meshArr = FloatArray(1028 * 5)
    private var meshBuf: FloatBuffer = Gl.floatBuffer(meshArr)

    private val rawSamples = FloatArray(512)
    private val symSamples = FloatArray(512)

    init {
        // Quad centrado en X (-0.5..0.5) y 0..1 en Y para barras/puntos
        val q = floatArrayOf(-0.5f, 0f, 0.5f, 0f, -0.5f, 1f, 0.5f, 1f)
        GLES30.glBindVertexArray(vaoBar)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vboQuad)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, q.size * 4, Gl.floatBuffer(q), GLES30.GL_STATIC_DRAW)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 8, 0)

        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vboInst)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, instArr.size * 4, null, GLES30.GL_DYNAMIC_DRAW)
        // aCenter(2), aDirLen(2), aWidth(1), aIdx(1), aVal(1), aMirror(1) -> stride 32 bytes
        val stride = 32
        GLES30.glEnableVertexAttribArray(1); GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, stride, 0); GLES30.glVertexAttribDivisor(1, 1)
        GLES30.glEnableVertexAttribArray(2); GLES30.glVertexAttribPointer(2, 2, GLES30.GL_FLOAT, false, stride, 8); GLES30.glVertexAttribDivisor(2, 1)
        GLES30.glEnableVertexAttribArray(3); GLES30.glVertexAttribPointer(3, 1, GLES30.GL_FLOAT, false, stride, 16); GLES30.glVertexAttribDivisor(3, 1)
        GLES30.glEnableVertexAttribArray(4); GLES30.glVertexAttribPointer(4, 1, GLES30.GL_FLOAT, false, stride, 20); GLES30.glVertexAttribDivisor(4, 1)
        GLES30.glEnableVertexAttribArray(5); GLES30.glVertexAttribPointer(5, 1, GLES30.GL_FLOAT, false, stride, 24); GLES30.glVertexAttribDivisor(5, 1)
        GLES30.glEnableVertexAttribArray(6); GLES30.glVertexAttribPointer(6, 1, GLES30.GL_FLOAT, false, stride, 28); GLES30.glVertexAttribDivisor(6, 1)
        GLES30.glBindVertexArray(0)

        // Malla para LINE y FILLED: aPos(2), aIdx(1), aHt(1), aVal(1) -> stride 20 bytes
        GLES30.glBindVertexArray(vaoMesh)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vboMesh)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, meshArr.size * 4, null, GLES30.GL_DYNAMIC_DRAW)
        GLES30.glEnableVertexAttribArray(0); GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 20, 0)
        GLES30.glEnableVertexAttribArray(1); GLES30.glVertexAttribPointer(1, 1, GLES30.GL_FLOAT, false, 20, 8)
        GLES30.glEnableVertexAttribArray(2); GLES30.glVertexAttribPointer(2, 1, GLES30.GL_FLOAT, false, 20, 12)
        GLES30.glEnableVertexAttribArray(3); GLES30.glVertexAttribPointer(3, 1, GLES30.GL_FLOAT, false, 20, 16)
        GLES30.glBindVertexArray(0)
    }

    fun render(
        layer: SpectrumLayer,
        analysis: AudioAnalysis,
        reactor: AudioReactor,
        aux: SceneAux,
        outW: Int,
        outH: Int,
        timeSec: Double,
        dtSec: Float,
    ) {
        val count = layer.barCount.coerceIn(6, 512)
        val isWave = layer.source == DataSource.WAVEFORM
        val symFreq = layer.mirror == MirrorMode.SYMMETRIC || layer.mirror == MirrorMode.BOTH
        val mirrorBothSides = layer.mirror == MirrorMode.MIRROR || layer.mirror == MirrorMode.BOTH

        // Si es simétrico en frecuencia, muestreamos la mitad y espejamos
        val sampleN = if (symFreq) maxOf(4, (count + 1) / 2) else count
        reactor.sampleSpectrum(
            key = layer.common.id,
            a = analysis,
            t = timeSec,
            dtSec = dtSec,
            count = sampleN,
            r = layer.reactivity,
            isWaveform = isWave,
            out = rawSamples,
        )
        if (symFreq) {
            for (i in 0 until count) {
                val mirrorIdx = if (i < count / 2) (count / 2 - 1 - i) else (i - count / 2)
                symSamples[i] = rawSamples[mirrorIdx.coerceIn(0, sampleN - 1)]
            }
        } else {
            System.arraycopy(rawSamples, 0, symSamples, 0, count)
        }

        val aspect = outW.toFloat() / maxOf(1, outH)
        val beat = reactor.beatAt(analysis, timeSec, layer.reactivity.band)
        val path = SpectrumPathBuilder.build(layer, count, aspect, timeSec, beat)

        // Transformación de capa (posición normalizada + escala + rotación)
        val frameWUnits = if (aspect >= 1f) aspect else 1f
        val frameHUnits = if (aspect >= 1f) 1f else 1f / aspect
        val cxUnits = (layer.common.transform.x - 0.5f) * frameWUnits
        val cyUnits = (layer.common.transform.y - 0.5f) * frameHUnits
        val rotDeg = layer.common.transform.rotation + if (layer.motion == MotionType.ROTATE) {
            (timeSec * layer.motionSpeed * 360.0 * layer.motionDirection).toFloat()
        } else 0f
        val rad = Math.toRadians(rotDeg.toDouble())
        val cosR = cos(rad).toFloat()
        val sinR = sin(rad).toFloat()
        val sc = layer.common.transform.scale.coerceIn(0.1f, 4f)

        // Escala de unidades a NDC (-1..1): 1 unidad = shortSide píxeles
        val uToNdcX = 2f / frameWUnits
        val uToNdcY = -2f / frameHUnits // Y=0 arriba en el modelo → +1 en NDC

        Gl.blendPremultiplied()

        when (layer.style) {
            SpectrumStyle.BARS -> renderBars(
                layer, path, count, mirrorBothSides, aux, timeSec, outW, outH,
                cxUnits, cyUnits, cosR, sinR, sc, uToNdcX, uToNdcY,
            )
            SpectrumStyle.DOTS -> renderDots(
                layer, path, count, mirrorBothSides, aux, timeSec, outW, outH,
                cxUnits, cyUnits, cosR, sinR, sc, uToNdcX, uToNdcY,
            )
            SpectrumStyle.LINE -> renderLine(
                layer, path, count, mirrorBothSides, aux, timeSec,
                cxUnits, cyUnits, cosR, sinR, sc, uToNdcX, uToNdcY,
            )
            SpectrumStyle.FILLED -> renderFilled(
                layer, path, count, mirrorBothSides, aux, timeSec,
                cxUnits, cyUnits, cosR, sinR, sc, uToNdcX, uToNdcY,
            )
        }
    }

    private fun renderBars(
        layer: SpectrumLayer, path: SpectrumPathBuilder.PathData, count: Int,
        mirrorBothSides: Boolean, aux: SceneAux, timeSec: Double, outW: Int, outH: Int,
        cx: Float, cy: Float, cosR: Float, sinR: Float, sc: Float, uToNdcX: Float, uToNdcY: Float,
    ) {
        // Paso promedio entre puntos consecutivos para calcular el ancho de barra
        var totalStep = 0f
        val segs = if (path.closed) count else count - 1
        for (i in 0 until segs) {
            val j = (i + 1) % count
            totalStep += hypot(path.px[j] - path.px[i], path.py[j] - path.py[i])
        }
        val avgStep = (totalStep / maxOf(1, segs)).coerceAtLeast(0.004f)
        val barWidth = (avgStep * (1f - layer.spacing.coerceIn(0f, 0.9f)) * sc).coerceAtLeast(0.002f)

        ensureInstCapacity(count * 8)
        var off = 0
        val ringExtra = if (layer.shape == SpectrumShape.RING) 0.5f else if (mirrorBothSides) 0.5f else 0f

        for (i in 0 until count) {
            val v = symSamples[i]
            val mag = if (layer.source == DataSource.WAVEFORM) abs(v) else v.coerceAtLeast(0f)
            val h = (layer.minHeight + mag * layer.height) * sc

            val lx = path.px[i] * sc
            val ly = path.py[i] * sc
            val wx = cx + lx * cosR - ly * sinR
            val wy = cy + lx * sinR + ly * cosR

            var nx = path.nx[i] * cosR - path.ny[i] * sinR
            var ny = path.nx[i] * sinR + path.ny[i] * cosR
            if (layer.source == DataSource.WAVEFORM && v < 0f && !mirrorBothSides) {
                nx = -nx; ny = -ny
            }

            // En modo mirror centrado, la barra crece desde -h/2..+h/2 (en el shader usando aMirror)
            val baseX = if (mirrorBothSides || layer.shape == SpectrumShape.RING) wx - nx * h * 0.5f else wx
            val baseY = if (mirrorBothSides || layer.shape == SpectrumShape.RING) wy - ny * h * 0.5f else wy

            instArr[off++] = baseX * uToNdcX
            instArr[off++] = baseY * uToNdcY
            instArr[off++] = nx * h
            instArr[off++] = -ny * h // Y hacia arriba en NDC
            instArr[off++] = barWidth
            instArr[off++] = path.t[i]
            instArr[off++] = mag.coerceIn(0f, 1.5f)
            instArr[off++] = ringExtra
        }

        uploadInstances(off)

        barProg.use()
        setColorUniforms(barProg, layer.color, aux, timeSec)
        val frameWUnits = if (outW >= outH) outW.toFloat() / maxOf(1, outH) else 1f
        val frameHUnits = if (outW >= outH) 1f else outH.toFloat() / maxOf(1, outW)
        barProg.set2f("uFrameUnits", frameWUnits, frameHUnits)
        barProg.set1f("uShortPx", minOf(outW, outH).toFloat())
        barProg.set1f("uCorner", layer.cornerRadius.coerceIn(0f, 1f))
        barProg.set1f("uOpacity", layer.common.opacity)
        barProg.set1f("uGlow", layer.glow)

        GLES30.glBindVertexArray(vaoBar)
        GLES30.glDrawArraysInstanced(GLES30.GL_TRIANGLE_STRIP, 0, 4, count)
        GLES30.glBindVertexArray(0)
    }

    private fun renderDots(
        layer: SpectrumLayer, path: SpectrumPathBuilder.PathData, count: Int,
        mirrorBothSides: Boolean, aux: SceneAux, timeSec: Double, outW: Int, outH: Int,
        cx: Float, cy: Float, cosR: Float, sinR: Float, sc: Float, uToNdcX: Float, uToNdcY: Float,
    ) {
        val copies = if (mirrorBothSides) 2 else 1
        ensureInstCapacity(count * copies * 8)
        var off = 0
        val dotRadius = (layer.thickness.coerceIn(0.003f, 0.08f) * 1.4f * sc)

        for (i in 0 until count) {
            val v = symSamples[i]
            val disp = (if (layer.source == DataSource.WAVEFORM) v else v.coerceAtLeast(0f)) * layer.height * sc
            val lx = path.px[i] * sc
            val ly = path.py[i] * sc
            val wx = cx + lx * cosR - ly * sinR
            val wy = cy + lx * sinR + ly * cosR
            val nx = path.nx[i] * cosR - path.ny[i] * sinR
            val ny = path.nx[i] * sinR + path.ny[i] * cosR

            for (c in 0 until copies) {
                val sign = if (c == 0) 1f else -1f
                val px = wx + nx * disp * sign
                val py = wy + ny * disp * sign
                instArr[off++] = px * uToNdcX
                instArr[off++] = py * uToNdcY
                instArr[off++] = 0f
                instArr[off++] = 0f
                instArr[off++] = dotRadius * (0.7f + 0.6f * abs(v).coerceIn(0f, 1.5f))
                instArr[off++] = path.t[i]
                instArr[off++] = abs(v).coerceIn(0f, 1.5f)
                instArr[off++] = 0f
            }
        }

        uploadInstances(off)

        dotProg.use()
        setColorUniforms(dotProg, layer.color, aux, timeSec)
        val frameWUnits = if (outW >= outH) outW.toFloat() / maxOf(1, outH) else 1f
        val frameHUnits = if (outW >= outH) 1f else outH.toFloat() / maxOf(1, outW)
        dotProg.set2f("uFrameUnits", frameWUnits, frameHUnits)
        dotProg.set1f("uOpacity", layer.common.opacity)
        dotProg.set1f("uGlow", layer.glow)

        GLES30.glBindVertexArray(vaoBar)
        GLES30.glDrawArraysInstanced(GLES30.GL_TRIANGLE_STRIP, 0, 4, count * copies)
        GLES30.glBindVertexArray(0)
    }

    private fun renderLine(
        layer: SpectrumLayer, path: SpectrumPathBuilder.PathData, count: Int,
        mirrorBothSides: Boolean, aux: SceneAux, timeSec: Double,
        cx: Float, cy: Float, cosR: Float, sinR: Float, sc: Float, uToNdcX: Float, uToNdcY: Float,
    ) {
        val passes = if (mirrorBothSides) 2 else 1
        val halfThick = layer.thickness.coerceIn(0.002f, 0.05f) * 0.5f * sc
        val verts = if (path.closed) count + 1 else count
        ensureMeshCapacity(verts * 2 * 5)

        for (pass in 0 until passes) {
            val sign = if (pass == 0) 1f else -1f
            var off = 0
            for (k in 0 until verts) {
                val i = k % count
                val v = symSamples[i]
                val disp = (if (layer.source == DataSource.WAVEFORM) v else v.coerceAtLeast(0f)) * layer.height * sc * sign
                val lx = path.px[i] * sc
                val ly = path.py[i] * sc
                val wx = cx + lx * cosR - ly * sinR
                val wy = cy + lx * sinR + ly * cosR
                val nx = path.nx[i] * cosR - path.ny[i] * sinR
                val ny = path.nx[i] * sinR + path.ny[i] * cosR

                val mx = wx + nx * disp
                val my = wy + ny * disp
                val valNorm = abs(v).coerceIn(0f, 1.5f)
                val tVal = if (k == count) 1f else path.t[i]

                // Vértice exterior (+halfThick)
                meshArr[off++] = (mx + nx * halfThick) * uToNdcX
                meshArr[off++] = (my + ny * halfThick) * uToNdcY
                meshArr[off++] = tVal
                meshArr[off++] = 1f
                meshArr[off++] = valNorm
                // Vértice interior (-halfThick)
                meshArr[off++] = (mx - nx * halfThick) * uToNdcX
                meshArr[off++] = (my - ny * halfThick) * uToNdcY
                meshArr[off++] = tVal
                meshArr[off++] = 0f
                meshArr[off++] = valNorm
            }
            drawMeshStrip(off / 5, layer, aux, timeSec, isLine = true)
        }
    }

    private fun renderFilled(
        layer: SpectrumLayer, path: SpectrumPathBuilder.PathData, count: Int,
        mirrorBothSides: Boolean, aux: SceneAux, timeSec: Double,
        cx: Float, cy: Float, cosR: Float, sinR: Float, sc: Float, uToNdcX: Float, uToNdcY: Float,
    ) {
        val verts = if (path.closed) count + 1 else count
        ensureMeshCapacity(verts * 2 * 5)
        var off = 0
        for (k in 0 until verts) {
            val i = k % count
            val v = symSamples[i]
            val disp = (if (layer.source == DataSource.WAVEFORM) v else v.coerceAtLeast(0f)) * layer.height * sc
            val lx = path.px[i] * sc
            val ly = path.py[i] * sc
            val wx = cx + lx * cosR - ly * sinR
            val wy = cy + lx * sinR + ly * cosR
            val nx = path.nx[i] * cosR - path.ny[i] * sinR
            val ny = path.nx[i] * sinR + path.ny[i] * cosR

            val valNorm = abs(v).coerceIn(0f, 1.5f)
            val tVal = if (k == count) 1f else path.t[i]

            val outerDisp = disp + layer.minHeight * sc
            val innerDisp = if (mirrorBothSides) -outerDisp else 0f

            meshArr[off++] = (wx + nx * outerDisp) * uToNdcX
            meshArr[off++] = (wy + ny * outerDisp) * uToNdcY
            meshArr[off++] = tVal
            meshArr[off++] = 1f
            meshArr[off++] = valNorm

            meshArr[off++] = (wx + nx * innerDisp) * uToNdcX
            meshArr[off++] = (wy + ny * innerDisp) * uToNdcY
            meshArr[off++] = tVal
            meshArr[off++] = if (mirrorBothSides) 1f else 0f
            meshArr[off++] = valNorm * 0.4f
        }
        drawMeshStrip(off / 5, layer, aux, timeSec, isLine = false)
    }

    private fun drawMeshStrip(vertexCount: Int, layer: SpectrumLayer, aux: SceneAux, timeSec: Double, isLine: Boolean) {
        if (meshBuf.capacity() < vertexCount * 5) {
            meshBuf = ByteBuffer.allocateDirect(vertexCount * 5 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        }
        meshBuf.clear()
        meshBuf.put(meshArr, 0, vertexCount * 5)
        meshBuf.position(0)

        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vboMesh)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, vertexCount * 5 * 4, meshBuf, GLES30.GL_DYNAMIC_DRAW)

        meshProg.use()
        setColorUniforms(meshProg, layer.color, aux, timeSec)
        meshProg.set1f("uOpacity", layer.common.opacity)
        meshProg.set1f("uGlow", layer.glow)
        meshProg.set1i("uIsLine", if (isLine) 1 else 0)

        GLES30.glBindVertexArray(vaoMesh)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, vertexCount)
        GLES30.glBindVertexArray(0)
    }

    private fun ensureInstCapacity(needed: Int) {
        if (instArr.size < needed) {
            instArr = FloatArray(needed)
            instBuf = ByteBuffer.allocateDirect(needed * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        }
    }

    private fun ensureMeshCapacity(needed: Int) {
        if (meshArr.size < needed) {
            meshArr = FloatArray(needed)
            meshBuf = ByteBuffer.allocateDirect(needed * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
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
        barProg.release(); dotProg.release(); meshProg.release()
        GLES30.glDeleteVertexArrays(1, intArrayOf(vaoBar), 0)
        GLES30.glDeleteVertexArrays(1, intArrayOf(vaoMesh), 0)
        GLES30.glDeleteBuffers(1, intArrayOf(vboQuad, vboInst, vboMesh), 0)
    }

    companion object {
        fun setColorUniforms(prog: ShaderProgram, c: ColorConfig, aux: SceneAux, timeSec: Double) {
            val mode = when (c.mode) {
                ColorMode.SOLID -> 0
                ColorMode.GRADIENT -> 1
                ColorMode.RAINBOW -> 2
                ColorMode.BACKGROUND -> 3
                ColorMode.INTENSITY -> 4
            }
            prog.set1i("uColorMode", mode)
            if (c.mode == ColorMode.BACKGROUND && aux.palette.isNotEmpty()) {
                val p = aux.palette
                prog.setColor("uC1", p[0])
                prog.setColor("uC2", p.getOrElse(1) { p[0] })
                prog.setColor("uC3", p.getOrElse(2) { p[0] })
            } else {
                prog.setColor("uC1", c.color1)
                prog.setColor("uC2", c.color2)
                prog.setColor("uC3", c.color3)
            }
            prog.set1f("uTime", timeSec.toFloat())
            prog.set1f("uRainbowSpeed", c.rainbowSpeed)
            prog.set1i("uAlongHeight", if (c.alongHeight) 1 else 0)
        }

        private const val BAR_VS = """#version 300 es
layout(location = 0) in vec2 aQuad;
layout(location = 1) in vec2 aBase;
layout(location = 2) in vec2 aDirLen; // en unidades puras (Y hacia arriba en NDC)
layout(location = 3) in float aWidth;
layout(location = 4) in float aIdx;
layout(location = 5) in float aVal;
layout(location = 6) in float aMirror;

uniform vec2 uFrameUnits; // (frameWUnits, frameHUnits)
out vec2 vLocal;
out vec2 vSizePx;
out float vIdx;
out float vVal;
out float vMirror;

void main() {
    float lenUnit = max(length(aDirLen), 1e-4);
    vec2 axisU = aDirLen / lenUnit;
    vec2 perpU = vec2(-axisU.y, axisU.x);

    float pad = 0.003;
    vec2 pUnit = perpU * (aQuad.x * (aWidth + pad * 2.0)) + axisU * (aQuad.y * (lenUnit + pad * 2.0) - pad);
    vec2 pNdc = aBase + pUnit * (2.0 / uFrameUnits);

    gl_Position = vec4(pNdc, 0.0, 1.0);
    vLocal = vec2(aQuad.x * (aWidth + pad * 2.0), aQuad.y * (lenUnit + pad * 2.0) - pad);
    vSizePx = vec2(aWidth, lenUnit);
    vIdx = aIdx;
    vVal = aVal;
    vMirror = aMirror;
}
"""
        private const val BAR_FS = """#version 300 es
precision mediump float;
in vec2 vLocal;
in vec2 vSizePx;
in float vIdx;
in float vVal;
in float vMirror;

${CommonShaders.COLOR_FUNCS}

uniform float uShortPx;
uniform float uCorner;
uniform float uOpacity;
uniform float uGlow;

out vec4 fragColor;

float sdRoundBox(vec2 p, vec2 b, float r) {
    vec2 q = abs(p) - b + r;
    return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r;
}

void main() {
    vec2 halfSize = vec2(vSizePx.x * 0.5, vSizePx.y * 0.5);
    vec2 center = vec2(0.0, halfSize.y);
    float r = min(halfSize.x, halfSize.y) * uCorner;
    float d = sdRoundBox(vLocal - center, halfSize, r);
    float aa = 1.5 / max(uShortPx, 100.0);
    float alpha = 1.0 - smoothstep(-aa, aa, d);
    if (alpha <= 0.002) discard;

    float ht = clamp(vLocal.y / max(vSizePx.y, 1e-4), 0.0, 1.0);
    if (vMirror > 0.25) ht = abs(ht * 2.0 - 1.0);
    vec3 col = layerColor(vIdx, ht, vVal);
    col *= (1.0 + uGlow * 0.45);
    float a = alpha * uOpacity;
    fragColor = vec4(col * a, a);
}
"""
        private const val DOT_VS = """#version 300 es
layout(location = 0) in vec2 aQuad;
layout(location = 1) in vec2 aCenter;
layout(location = 3) in float aRadius;
layout(location = 4) in float aIdx;
layout(location = 5) in float aVal;

uniform vec2 uFrameUnits;
out vec2 vUvDot;
out float vIdx;
out float vVal;

void main() {
    vec2 local = vec2(aQuad.x * 2.0, aQuad.y * 2.0 - 1.0);
    vec2 offsetNdc = local * aRadius * (2.0 / uFrameUnits);
    gl_Position = vec4(aCenter + offsetNdc, 0.0, 1.0);
    vUvDot = local;
    vIdx = aIdx;
    vVal = aVal;
}
"""
        private const val DOT_FS = """#version 300 es
precision mediump float;
in vec2 vUvDot;
in float vIdx;
in float vVal;

${CommonShaders.COLOR_FUNCS}

uniform float uOpacity;
uniform float uGlow;
out vec4 fragColor;

void main() {
    float r = length(vUvDot);
    if (r > 1.0) discard;
    float core = 1.0 - smoothstep(0.45, 0.72, r);
    float halo = exp(-r * r * 4.5) * clamp(uGlow, 0.0, 2.0) * 0.65;
    float a = clamp(core + halo, 0.0, 1.0) * uOpacity;
    vec3 col = layerColor(vIdx, 1.0 - r, vVal) * (1.0 + uGlow * 0.4);
    fragColor = vec4(col * a, a);
}
"""
        private const val MESH_VS = """#version 300 es
layout(location = 0) in vec2 aPos;
layout(location = 1) in float aIdx;
layout(location = 2) in float aHt;
layout(location = 3) in float aVal;

out float vIdx;
out float vHt;
out float vVal;

void main() {
    gl_Position = vec4(aPos, 0.0, 1.0);
    vIdx = aIdx;
    vHt = aHt;
    vVal = aVal;
}
"""
        private const val MESH_FS = """#version 300 es
precision mediump float;
in float vIdx;
in float vHt;
in float vVal;

${CommonShaders.COLOR_FUNCS}

uniform float uOpacity;
uniform float uGlow;
uniform int uIsLine;
out vec4 fragColor;

void main() {
    float edgeAlpha = 1.0;
    if (uIsLine == 1) {
        float dist = abs(vHt - 0.5) * 2.0;
        edgeAlpha = 1.0 - smoothstep(0.65, 1.0, dist);
    } else {
        edgeAlpha = 0.28 + 0.72 * vHt;
    }
    vec3 col = layerColor(vIdx, vHt, vVal) * (1.0 + uGlow * 0.4);
    float a = edgeAlpha * uOpacity;
    fragColor = vec4(col * a, a);
}
"""
    }
}
