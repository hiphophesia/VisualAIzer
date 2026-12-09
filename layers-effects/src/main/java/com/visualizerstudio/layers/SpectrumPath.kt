package com.visualizerstudio.layers

import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.RectF
import android.graphics.Typeface
import com.visualizerstudio.model.MotionType
import com.visualizerstudio.model.SpectrumLayer
import com.visualizerstudio.model.SpectrumShape
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.sin

/**
 * Genera puntos de trayectoria (px, py) + normales unitarias (nx, ny) en el
 * sistema de coordenadas "unidades" centrado en (0,0), donde 1.0 = lado corto
 * del fotograma (ejes con aspect ratio 1:1 en unidades).
 *
 * Para [SpectrumShape.TEXT] usa Android `Paint.getTextPath` + `PathMeasure`
 * para obtener el contorno vectorial real de cualquier texto.
 * Para [SpectrumShape.FREEFORM] convierte los puntos normalizados (0..1) al
 * espacio de unidades y los remuestrea uniformemente.
 */
object SpectrumPathBuilder {

    /**
     * Resultado en arrays planos (longitud N cada uno):
     * - px, py: posición en unidades respecto al centro de la capa
     * - nx, ny: normal exterior en unidades
     * - t: parámetro 0..1 a lo largo de la trayectoria
     */
    class PathData(
        val count: Int,
        val px: FloatArray,
        val py: FloatArray,
        val nx: FloatArray,
        val ny: FloatArray,
        val t: FloatArray,
        val closed: Boolean,
    )

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        textSize = 100f
    }

    /**
     * Construye [count] muestras sobre la forma solicitada.
     * [aspect] = width / height del fotograma (necesario para mapear LINE_H, LINE_V y FREEFORM).
     */
    fun build(
        layer: SpectrumLayer,
        count: Int,
        aspect: Float,
        timeSec: Double,
        beatPulse: Float,
    ): PathData {
        val n = count.coerceIn(4, 512)
        val px = FloatArray(n)
        val py = FloatArray(n)
        val nx = FloatArray(n)
        val ny = FloatArray(n)
        val ts = FloatArray(n)

        val frameWUnits = if (aspect >= 1f) aspect else 1f
        val frameHUnits = if (aspect >= 1f) 1f else 1f / aspect

        // Desplazamiento/pulso por MotionType
        val scrollOffset = if (layer.motion == MotionType.SCROLL) {
            ((timeSec * layer.motionSpeed * layer.motionDirection) % 1.0).toFloat().let { if (it < 0f) it + 1f else it }
        } else 0f
        val motionScale = if (layer.motion == MotionType.PULSE) {
            1f + 0.12f * sin(timeSec * layer.motionSpeed * 6.28318 * layer.motionDirection).toFloat() + beatPulse * 0.08f
        } else 1f

        val size = layer.width.coerceAtLeast(0.05f) * motionScale

        when (layer.shape) {
            SpectrumShape.LINE_H -> {
                val len = size * frameWUnits
                for (i in 0 until n) {
                    val u = i.toFloat() / maxOf(1, n - 1)
                    val s = (u + scrollOffset) % 1f
                    px[i] = (s - 0.5f) * len
                    py[i] = 0f
                    nx[i] = 0f
                    ny[i] = -1f // hacia arriba (en GL abajo=+, arriba=-? Luego convertimos a NDC)
                    ts[i] = u
                }
                if (scrollOffset != 0f) sortLineByT(px, py, nx, ny, ts, n, horizontal = true)
            }
            SpectrumShape.LINE_V -> {
                val len = size * frameHUnits
                for (i in 0 until n) {
                    val u = i.toFloat() / maxOf(1, n - 1)
                    val s = (u + scrollOffset) % 1f
                    px[i] = 0f
                    py[i] = (s - 0.5f) * len
                    nx[i] = 1f
                    ny[i] = 0f
                    ts[i] = u
                }
                if (scrollOffset != 0f) sortLineByT(px, py, nx, ny, ts, n, horizontal = false)
            }
            SpectrumShape.CIRCLE, SpectrumShape.RING -> {
                val r = size * 0.5f
                for (i in 0 until n) {
                    val u = i.toFloat() / n
                    val ang = ((u + scrollOffset) * 2.0 * PI - PI / 2.0)
                    val c = cos(ang).toFloat()
                    val s = sin(ang).toFloat()
                    px[i] = c * r
                    py[i] = s * r
                    nx[i] = c
                    ny[i] = s
                    ts[i] = u
                }
            }
            SpectrumShape.SPIRAL -> {
                val maxR = size * 0.5f
                val minR = maxR * 0.14f
                val turns = layer.spiralTurns.coerceIn(1f, 8f)
                for (i in 0 until n) {
                    val u = i.toFloat() / maxOf(1, n - 1)
                    val ang = u * turns * 2.0 * PI + scrollOffset * 2.0 * PI - PI / 2.0
                    val r = minR + (maxR - minR) * u
                    val c = cos(ang).toFloat()
                    val s = sin(ang).toFloat()
                    px[i] = c * r
                    py[i] = s * r
                    nx[i] = c
                    ny[i] = s
                    ts[i] = u
                }
            }
            SpectrumShape.HEART -> {
                val r = size * 0.5f / 17f
                val rawX = FloatArray(n)
                val rawY = FloatArray(n)
                for (i in 0 until n) {
                    val u = i.toFloat() / n
                    val a = (u + scrollOffset) * 2.0 * PI
                    rawX[i] = (16.0 * sin(a).pow(3)).toFloat() * r
                    // Invertido para que la punta del corazón mire abajo en coords Y-abajo
                    rawY[i] = -(13.0 * cos(a) - 5.0 * cos(2 * a) - 2.0 * cos(3 * a) - cos(4 * a)).toFloat() * r
                    ts[i] = u
                }
                resampleClosed(rawX, rawY, px, py, nx, ny, n)
            }
            SpectrumShape.STAR -> {
                val pts = layer.starPoints.coerceIn(3, 12)
                val outer = size * 0.5f
                val inner = outer * 0.44f
                val polyX = FloatArray(pts * 2)
                val polyY = FloatArray(pts * 2)
                for (k in 0 until pts * 2) {
                    val a = k * PI / pts - PI / 2.0
                    val rad = if (k % 2 == 0) outer else inner
                    polyX[k] = (cos(a) * rad).toFloat()
                    polyY[k] = (sin(a) * rad).toFloat()
                }
                resamplePolygonClosed(polyX, polyY, px, py, nx, ny, ts, n, scrollOffset)
            }
            SpectrumShape.HEXAGON -> {
                val r = size * 0.5f
                val polyX = FloatArray(6)
                val polyY = FloatArray(6)
                for (k in 0 until 6) {
                    val a = k * PI / 3.0 - PI / 6.0
                    polyX[k] = (cos(a) * r).toFloat()
                    polyY[k] = (sin(a) * r).toFloat()
                }
                resamplePolygonClosed(polyX, polyY, px, py, nx, ny, ts, n, scrollOffset)
            }
            SpectrumShape.TEXT -> {
                val label = layer.text.trim().ifEmpty { "MUSIC" }
                sampleTextOutline(label, size, px, py, nx, ny, ts, n, scrollOffset)
            }
            SpectrumShape.FREEFORM -> {
                val pts = layer.freeformPoints
                if (pts.size < 4) {
                    // Fallback a línea horizontal si aún no dibujaron puntos
                    val len = size * frameWUnits
                    for (i in 0 until n) {
                        val u = i.toFloat() / maxOf(1, n - 1)
                        px[i] = (u - 0.5f) * len
                        py[i] = 0f
                        nx[i] = 0f
                        ny[i] = -1f
                        ts[i] = u
                    }
                } else {
                    // pts están normalizados 0..1 respecto al fotograma; los pasamos a unidades respecto al centro de la capa
                    val m = pts.size / 2
                    val rawX = FloatArray(m)
                    val rawY = FloatArray(m)
                    for (i in 0 until m) {
                        rawX[i] = (pts[i * 2] - layer.common.transform.x) * frameWUnits
                        rawY[i] = (pts[i * 2 + 1] - layer.common.transform.y) * frameHUnits
                    }
                    resampleOpenPolyline(rawX, rawY, px, py, nx, ny, ts, n)
                }
            }
        }
        return PathData(n, px, py, nx, ny, ts, layer.shape.closed)
    }

    private fun sortLineByT(
        px: FloatArray, py: FloatArray, nx: FloatArray, ny: FloatArray, ts: FloatArray, n: Int, horizontal: Boolean
    ) {
        val idx = (0 until n).sortedBy { if (horizontal) px[it] else py[it] }
        val px2 = px.copyOf(); val py2 = py.copyOf()
        val nx2 = nx.copyOf(); val ny2 = ny.copyOf()
        val ts2 = ts.copyOf()
        for (i in 0 until n) {
            val j = idx[i]
            px[i] = px2[j]; py[i] = py2[j]; nx[i] = nx2[j]; ny[i] = ny2[j]; ts[i] = ts2[j]
        }
    }

    private fun resampleClosed(
        rawX: FloatArray, rawY: FloatArray,
        px: FloatArray, py: FloatArray, nx: FloatArray, ny: FloatArray, n: Int
    ) {
        val cum = FloatArray(n + 1)
        for (i in 0 until n) {
            val j = (i + 1) % n
            cum[i + 1] = cum[i] + hypot(rawX[j] - rawX[i], rawY[j] - rawY[i])
        }
        val total = cum[n].coerceAtLeast(1e-5f)
        var seg = 0
        for (i in 0 until n) {
            val target = (i.toFloat() / n) * total
            while (seg < n - 1 && cum[seg + 1] < target) seg++
            val next = (seg + 1) % n
            val len = (cum[seg + 1] - cum[seg]).coerceAtLeast(1e-5f)
            val f = ((target - cum[seg]) / len).coerceIn(0f, 1f)
            px[i] = rawX[seg] * (1 - f) + rawX[next] * f
            py[i] = rawY[seg] * (1 - f) + rawY[next] * f
        }
        computeNormals(px, py, nx, ny, n, closed = true)
    }

    private fun resamplePolygonClosed(
        vx: FloatArray, vy: FloatArray,
        px: FloatArray, py: FloatArray, nx: FloatArray, ny: FloatArray, ts: FloatArray,
        n: Int, scroll: Float
    ) {
        val m = vx.size
        val cum = FloatArray(m + 1)
        for (i in 0 until m) {
            val j = (i + 1) % m
            cum[i + 1] = cum[i] + hypot(vx[j] - vx[i], vy[j] - vy[i])
        }
        val total = cum[m].coerceAtLeast(1e-5f)
        for (i in 0 until n) {
            val u = i.toFloat() / n
            val s = (u + scroll) % 1f
            val target = s * total
            var seg = 0
            while (seg < m - 1 && cum[seg + 1] < target) seg++
            val next = (seg + 1) % m
            val len = (cum[seg + 1] - cum[seg]).coerceAtLeast(1e-5f)
            val f = ((target - cum[seg]) / len).coerceIn(0f, 1f)
            px[i] = vx[seg] * (1 - f) + vx[next] * f
            py[i] = vy[seg] * (1 - f) + vy[next] * f
            ts[i] = u
        }
        computeNormals(px, py, nx, ny, n, closed = true)
    }

    private fun resampleOpenPolyline(
        vx: FloatArray, vy: FloatArray,
        px: FloatArray, py: FloatArray, nx: FloatArray, ny: FloatArray, ts: FloatArray,
        n: Int
    ) {
        val m = vx.size
        val cum = FloatArray(m)
        for (i in 1 until m) cum[i] = cum[i - 1] + hypot(vx[i] - vx[i - 1], vy[i] - vy[i - 1])
        val total = cum[m - 1].coerceAtLeast(1e-5f)
        var seg = 0
        for (i in 0 until n) {
            val u = i.toFloat() / maxOf(1, n - 1)
            val target = u * total
            while (seg < m - 2 && cum[seg + 1] < target) seg++
            val len = (cum[seg + 1] - cum[seg]).coerceAtLeast(1e-5f)
            val f = ((target - cum[seg]) / len).coerceIn(0f, 1f)
            px[i] = vx[seg] * (1 - f) + vx[seg + 1] * f
            py[i] = vy[seg] * (1 - f) + vy[seg + 1] * f
            ts[i] = u
        }
        computeNormals(px, py, nx, ny, n, closed = false)
    }

    private fun sampleTextOutline(
        text: String, sizeUnits: Float,
        px: FloatArray, py: FloatArray, nx: FloatArray, ny: FloatArray, ts: FloatArray,
        n: Int, scroll: Float
    ) {
        val path = Path()
        textPaint.getTextPath(text, 0, text.length, 0f, 0f, path)
        val bounds = RectF()
        path.computeBounds(bounds, true)
        val maxSpan = maxOf(bounds.width(), bounds.height()).coerceAtLeast(1f)
        val cx = bounds.centerX()
        val cy = bounds.centerY()
        val scale = sizeUnits / maxSpan

        val pm = PathMeasure(path, false)
        val lengths = ArrayList<Float>()
        var total = 0f
        do {
            val len = pm.length
            if (len > 0f) {
                lengths.add(len)
                total += len
            }
        } while (pm.nextContour())

        if (total <= 1e-4f) {
            for (i in 0 until n) {
                val u = i.toFloat() / maxOf(1, n - 1)
                px[i] = (u - 0.5f) * sizeUnits; py[i] = 0f; nx[i] = 0f; ny[i] = -1f; ts[i] = u
            }
            return
        }

        // Recorrer todos los contornos repartiendo los n puntos proporcionalmente a la longitud
        val pos = FloatArray(2)
        val tan = FloatArray(2)
        val pm2 = PathMeasure(path, false)
        var contourIdx = 0
        var written = 0
        do {
            val len = pm2.length
            if (len > 0f) {
                val isLast = (contourIdx == lengths.size - 1)
                val share = if (isLast) (n - written) else ((len / total) * n).toInt().coerceAtLeast(1)
                    .coerceAtMost(n - written)
                for (k in 0 until share) {
                    val u = ((k.toFloat() / maxOf(1, share)) + scroll) % 1f
                    pm2.getPosTan(u * len, pos, tan)
                    px[written] = (pos[0] - cx) * scale
                    py[written] = (pos[1] - cy) * scale
                    // Normal perpendicular a la tangente hacia afuera
                    val tLen = hypot(tan[0], tan[1]).coerceAtLeast(1e-5f)
                    nx[written] = tan[1] / tLen
                    ny[written] = -tan[0] / tLen
                    ts[written] = written.toFloat() / maxOf(1, n - 1)
                    written++
                }
                contourIdx++
            }
        } while (pm2.nextContour() && written < n)

        while (written < n) {
            val prev = (written - 1).coerceAtLeast(0)
            px[written] = px[prev]; py[written] = py[prev]
            nx[written] = nx[prev]; ny[written] = ny[prev]
            ts[written] = written.toFloat() / maxOf(1, n - 1)
            written++
        }
    }

    private fun computeNormals(
        px: FloatArray, py: FloatArray, nx: FloatArray, ny: FloatArray, n: Int, closed: Boolean
    ) {
        // Centroide para orientar las normales hacia el exterior en curvas cerradas
        var cx = 0f; var cy = 0f
        for (i in 0 until n) { cx += px[i]; cy += py[i] }
        cx /= n; cy /= n

        for (i in 0 until n) {
            val iPrev = if (closed) (i - 1 + n) % n else (i - 1).coerceAtLeast(0)
            val iNext = if (closed) (i + 1) % n else (i + 1).coerceAtMost(n - 1)
            val dx = px[iNext] - px[iPrev]
            val dy = py[iNext] - py[iPrev]
            val len = hypot(dx, dy).coerceAtLeast(1e-5f)
            var rx = dy / len
            var ry = -dx / len
            if (closed) {
                if (rx * (px[i] - cx) + ry * (py[i] - cy) < 0f) {
                    rx = -rx; ry = -ry
                }
            } else {
                // Para trazos abiertos mantener dirección consistente
                if (i > 0 && rx * nx[i - 1] + ry * ny[i - 1] < -0.5f) {
                    rx = -rx; ry = -ry
                }
            }
            nx[i] = rx; ny[i] = ry
        }
    }
}
