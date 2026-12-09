package com.visualizerstudio.audio.dsp

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * FFT radix-2 iterativa (Cooley–Tukey) in-place, sin dependencias.
 * Tablas de twiddles y bit-reversal precalculadas en el constructor.
 *
 * Convención: X[k] = Σ x[n]·e^(−2πi·kn/N) (sin normalizar).
 */
class FFT(val n: Int) {
    init {
        require(n >= 2 && (n and (n - 1)) == 0) { "El tamaño de la FFT debe ser potencia de 2: $n" }
    }

    private val cosT = FloatArray(n / 2) { cos(2.0 * PI * it / n).toFloat() }
    private val sinT = FloatArray(n / 2) { sin(2.0 * PI * it / n).toFloat() }
    private val rev = IntArray(n).also { r ->
        val bits = Integer.numberOfTrailingZeros(n)
        for (i in 0 until n) r[i] = Integer.reverse(i) ushr (32 - bits)
    }

    /** Transformada compleja in-place. */
    fun transform(re: FloatArray, im: FloatArray) {
        require(re.size >= n && im.size >= n)
        for (i in 0 until n) {
            val j = rev[i]
            if (j > i) {
                val tr = re[i]; re[i] = re[j]; re[j] = tr
                val ti = im[i]; im[i] = im[j]; im[j] = ti
            }
        }
        var size = 2
        while (size <= n) {
            val half = size shr 1
            val step = n / size
            var i = 0
            while (i < n) {
                var k = 0
                for (j in i until i + half) {
                    val l = j + half
                    val c = cosT[k]; val s = sinT[k]
                    val tre = re[l] * c + im[l] * s
                    val tim = -re[l] * s + im[l] * c
                    re[l] = re[j] - tre; im[l] = im[j] - tim
                    re[j] += tre; im[j] += tim
                    k += step
                }
                i += size
            }
            size = size shl 1
        }
    }

    private val re = FloatArray(n)
    private val im = FloatArray(n)

    /**
     * Espectro de magnitud de una señal real con ventana aplicada.
     * Normalizado para que un seno de amplitud A con ventana Hann dé ≈ A en su bin.
     * @param out tamaño ≥ n/2+1
     */
    fun magnitudes(input: FloatArray, window: FloatArray, out: FloatArray) {
        for (i in 0 until n) { re[i] = input[i] * window[i]; im[i] = 0f }
        transform(re, im)
        val norm = 4f / n // Hann: ganancia coherente 0.5 → |X| = A·N/4
        for (k in 0..n / 2) out[k] = sqrt(re[k] * re[k] + im[k] * im[k]) * norm
    }

    companion object {
        /** Ventana de Hann periódica. */
        fun hann(n: Int) = FloatArray(n) { (0.5 - 0.5 * cos(2.0 * PI * it / n)).toFloat() }
    }
}
