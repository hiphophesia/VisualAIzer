package com.visualizerstudio.audio.dsp

import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Agrupa los bins lineales de la FFT en bandas espaciadas logarítmicamente
 * (como percibe el oído). Las bandas graves más estrechas que un bin se
 * interpolan para no quedar "vacías".
 */
class LogBandMapper(
    val fftSize: Int,
    val sampleRate: Int,
    val bandCount: Int = 128,
    val minHz: Float = 30f,
    val maxHz: Float = 16000f,
) {
    val edges: FloatArray
    val centers: FloatArray
    private val binLo = IntArray(bandCount)
    private val binHi = IntArray(bandCount)
    private val binHz = sampleRate.toFloat() / fftSize

    init {
        val top = minOf(maxHz, sampleRate / 2f * 0.98f)
        val ratio = top / minHz
        edges = FloatArray(bandCount + 1) { (minHz * ratio.toDouble().pow(it.toDouble() / bandCount)).toFloat() }
        centers = FloatArray(bandCount) { sqrt(edges[it] * edges[it + 1]) }
        for (b in 0 until bandCount) {
            binLo[b] = kotlin.math.ceil(edges[b] / binHz).toInt()
            binHi[b] = kotlin.math.floor(edges[b + 1] / binHz).toInt().coerceAtMost(fftSize / 2)
        }
    }

    /** Magnitud media (RMS) de cada banda. */
    fun map(mags: FloatArray, out: FloatArray) {
        for (b in 0 until bandCount) {
            val lo = binLo[b]; val hi = binHi[b]
            if (hi >= lo) {
                var acc = 0f
                for (k in lo..hi) acc += mags[k] * mags[k]
                out[b] = sqrt(acc / (hi - lo + 1))
            } else {
                // Banda más estrecha que un bin: interpolación lineal en la frecuencia central.
                val pos = centers[b] / binHz
                val k0 = pos.toInt().coerceIn(0, fftSize / 2 - 1)
                val f = pos - k0
                out[b] = mags[k0] * (1 - f) + mags[k0 + 1] * f
            }
        }
    }

    /** Índice de banda (fraccionario) para una frecuencia. */
    fun bandIndexForHz(hz: Float): Float {
        val r = edges[bandCount] / edges[0]
        return (ln(hz / edges[0]) / ln(r) * bandCount).coerceIn(0f, bandCount.toFloat())
    }
}

/**
 * Seguidor de envolvente con ataque/relajación independientes, basado en
 * constantes de tiempo (independiente de la tasa de frames).
 */
class Envelope(var attackMs: Float = 20f, var releaseMs: Float = 200f) {
    var value = 0f
        private set

    fun step(target: Float, dtSec: Float): Float {
        val tau = (if (target > value) attackMs else releaseMs).coerceAtLeast(0.1f) / 1000f
        val k = 1f - exp(-dtSec / tau)
        value += (target - value) * k
        return value
    }

    fun reset(v: Float = 0f) { value = v }

    companion object {
        /** Coeficiente de suavizado para un dt dado. */
        fun coef(dtSec: Float, ms: Float): Float = 1f - exp(-dtSec / (ms.coerceAtLeast(0.1f) / 1000f))
    }
}

/**
 * Detección de onsets/beats por *spectral flux* con umbral adaptativo
 * (media + k·desviación en una ventana centrada) y selección de picos.
 * Se ejecuta offline sobre toda la pista porque el análisis completo se
 * precalcula: así preview y export ven exactamente los mismos beats.
 */
object BeatDetector {

    /**
     * @param flux        flux por frame (≥ 0)
     * @param frameRate   frames por segundo del análisis
     * @param windowSec   tamaño de la ventana para el umbral
     * @param k           multiplicador de la desviación típica
     * @param minIntervalSec separación mínima entre beats
     * @return fuerza del beat por frame (0 = sin beat, (0,1] = beat)
     */
    fun detect(
        flux: FloatArray,
        frameRate: Double,
        windowSec: Double = 1.0,
        k: Float = 1.2f,
        minIntervalSec: Double = 0.14,
    ): FloatArray {
        val n = flux.size
        val out = FloatArray(n)
        if (n < 3) return out
        val half = max(2, (windowSec * frameRate / 2).toInt())
        val minGap = max(1, (minIntervalSec * frameRate).toInt())

        // Suelo absoluto: evita detectar ruido en pasajes casi silenciosos.
        val sorted = flux.copyOf().also { it.sort() }
        val p95 = sorted[(0.95 * (n - 1)).toInt()]
        val floor = max(1e-4f, p95 * 0.12f)

        // Sumas prefijas para media y varianza en O(1) por frame.
        val s1 = DoubleArray(n + 1); val s2 = DoubleArray(n + 1)
        for (i in 0 until n) { s1[i + 1] = s1[i] + flux[i]; s2[i + 1] = s2[i] + flux[i].toDouble() * flux[i] }

        var last = -minGap
        for (i in 1 until n - 1) {
            val a = max(0, i - half); val b = minOf(n, i + half + 1)
            val cnt = b - a
            val mean = (s1[b] - s1[a]) / cnt
            val variance = max(0.0, (s2[b] - s2[a]) / cnt - mean * mean)
            val thr = max(floor.toDouble(), mean + k * sqrt(variance)).toFloat()
            val v = flux[i]
            if (v <= thr) continue
            // Máximo local en ±3 frames.
            var isPeak = true
            for (j in max(0, i - 3)..minOf(n - 1, i + 3)) if (j != i && flux[j] > v) { isPeak = false; break }
            if (!isPeak || i - last < minGap) continue
            out[i] = (0.4f + 0.6f * ((v - thr) / (thr + 1e-6f)).coerceIn(0f, 1f))
            last = i
        }
        return out
    }
}

/** Lista de floats creciente sin boxing. */
class FloatList(initial: Int = 1024) {
    var data = FloatArray(initial)
        private set
    var size = 0
        private set

    fun add(v: Float) {
        if (size == data.size) data = data.copyOf(data.size * 2)
        data[size++] = v
    }

    fun addAll(src: FloatArray, count: Int = src.size) {
        while (size + count > data.size) data = data.copyOf(data.size * 2)
        System.arraycopy(src, 0, data, size, count)
        size += count
    }

    fun toArray(): FloatArray = data.copyOf(size)
}
