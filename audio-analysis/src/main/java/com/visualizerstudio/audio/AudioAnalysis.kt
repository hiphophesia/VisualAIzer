package com.visualizerstudio.audio

import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/**
 * Resultado inmutable del análisis completo de una pista.
 *
 * Se precalcula una vez por archivo (hop fijo, ~86 frames/s a 44.1 kHz) y luego
 * el render consulta valores por TIEMPO con interpolación. Gracias a esto la
 * vista previa (tiempo real) y la exportación (offline, frame a frame) usan
 * exactamente los mismos datos.
 *
 * El frame i está centrado en t = i·hop / sampleRate.
 */
class AudioAnalysis(
    val sampleRate: Int,
    val hopSize: Int,
    val fftSize: Int,
    val bandCount: Int,
    val frameCount: Int,
    val durationSec: Double,
    val bandCenters: FloatArray,
    val bandEdges: FloatArray,
    /** frameCount × bandCount, normalizado 0..1 (dB relativos con compensación de pendiente). */
    val bands: FloatArray,
    /** Energía por canal [CH_FULL..CH_TREBLE], 0..1. */
    val energy: Array<FloatArray>,
    /** Spectral flux por canal. */
    val flux: Array<FloatArray>,
    /** Fuerza del beat por canal y frame (0 = no hay beat). */
    val beats: Array<FloatArray>,
    /** frameCount × WAVE_POINTS muestras de forma de onda (−1..1). */
    val waveform: FloatArray,
    /** Nivel RMS normalizado por frame (para dibujar el waveform de la UI). */
    val level: FloatArray,
) {
    val frameRate: Double = sampleRate.toDouble() / hopSize
    val durationMs: Long get() = (durationSec * 1000).toLong()

    private fun framePos(t: Double): Double = (t * frameRate).coerceIn(0.0, (frameCount - 1).toDouble().coerceAtLeast(0.0))

    /** Valor interpolado de una banda. */
    fun band(t: Double, b: Int): Float {
        if (frameCount == 0) return 0f
        val p = framePos(t)
        val i0 = p.toInt(); val i1 = min(i0 + 1, frameCount - 1); val f = (p - i0).toFloat()
        val bb = b.coerceIn(0, bandCount - 1)
        return bands[i0 * bandCount + bb] * (1 - f) + bands[i1 * bandCount + bb] * f
    }

    /** Copia todas las bandas interpoladas en [out] (tamaño ≥ bandCount). */
    fun bandsAt(t: Double, out: FloatArray) {
        if (frameCount == 0) { out.fill(0f); return }
        val p = framePos(t)
        val i0 = p.toInt(); val i1 = min(i0 + 1, frameCount - 1); val f = (p - i0).toFloat()
        val o0 = i0 * bandCount; val o1 = i1 * bandCount
        for (b in 0 until bandCount) out[b] = bands[o0 + b] * (1 - f) + bands[o1 + b] * f
    }

    /** Índice fraccionario de banda para una frecuencia. */
    fun bandIndexForHz(hz: Float): Float {
        val r = bandEdges[bandCount] / bandEdges[0]
        return (ln(hz / bandEdges[0]) / ln(r) * bandCount).coerceIn(0f, bandCount.toFloat())
    }

    /** Canal precalculado más representativo para un rango de frecuencias. */
    fun channelFor(minHz: Float, maxHz: Float): Int {
        if (minHz <= 40f && maxHz >= 10000f) return CH_FULL
        val center = kotlin.math.sqrt(minHz * maxHz)
        return when {
            center < 250f -> CH_BASS
            center < 4000f -> CH_MID
            else -> CH_TREBLE
        }
    }

    fun energy(t: Double, ch: Int): Float {
        if (frameCount == 0) return 0f
        val e = energy[ch]
        val p = framePos(t)
        val i0 = p.toInt(); val i1 = min(i0 + 1, frameCount - 1); val f = (p - i0).toFloat()
        return e[i0] * (1 - f) + e[i1] * f
    }

    /** Media de las bandas en un rango de frecuencias (para bandas personalizadas). */
    fun rangeEnergy(t: Double, minHz: Float, maxHz: Float): Float {
        val lo = floor(bandIndexForHz(minHz)).toInt().coerceIn(0, bandCount - 1)
        val hi = floor(bandIndexForHz(maxHz)).toInt().coerceIn(lo, bandCount - 1)
        var acc = 0f
        for (b in lo..hi) acc += band(t, b)
        return acc / (hi - lo + 1)
    }

    /**
     * Envolvente del último beat: fuerza·e^(−edad/decay). 0 si no hubo beat reciente.
     * Determinista: sólo depende de t.
     */
    fun beatEnvelope(t: Double, ch: Int, decaySec: Float = 0.25f): Float {
        if (frameCount == 0) return 0f
        val b = beats[ch]
        val maxBack = (decaySec * 5 * frameRate).toInt().coerceAtLeast(1)
        var i = floor(t * frameRate).toInt().coerceAtMost(frameCount - 1)
        val stop = max(0, i - maxBack)
        while (i >= stop) {
            if (b[i] > 0f) {
                val age = (t - i / frameRate).toFloat().coerceAtLeast(0f)
                return b[i] * exp(-age / decaySec)
            }
            i--
        }
        return 0f
    }

    /**
     * Beats recientes (más reciente primero) con edad ≤ maxAgeSec.
     * @return número de beats escritos.
     */
    fun recentBeats(t: Double, ch: Int, maxAgeSec: Float, outAge: FloatArray, outStrength: FloatArray): Int {
        if (frameCount == 0) return 0
        val b = beats[ch]
        var i = floor(t * frameRate).toInt().coerceAtMost(frameCount - 1)
        val stop = max(0, i - (maxAgeSec * frameRate).toInt())
        var n = 0
        while (i >= stop && n < outAge.size) {
            if (i >= 0 && b[i] > 0f) {
                outAge[n] = (t - i / frameRate).toFloat().coerceAtLeast(0f)
                outStrength[n] = b[i]
                n++
            }
            i--
        }
        return n
    }

    /** Forma de onda instantánea interpolada (WAVE_POINTS muestras). */
    fun waveformAt(t: Double, out: FloatArray) {
        if (frameCount == 0) { out.fill(0f); return }
        val p = framePos(t)
        val i0 = p.toInt(); val i1 = min(i0 + 1, frameCount - 1); val f = (p - i0).toFloat()
        for (k in 0 until WAVE_POINTS) {
            out[k] = waveform[i0 * WAVE_POINTS + k] * (1 - f) + waveform[i1 * WAVE_POINTS + k] * f
        }
    }

    /** Resumen del nivel para dibujar el waveform completo en la UI. */
    fun overview(points: Int): FloatArray {
        val out = FloatArray(points)
        if (frameCount == 0) return out
        for (p in 0 until points) {
            val a = (p.toLong() * frameCount / points).toInt()
            val b = max(a + 1, ((p + 1).toLong() * frameCount / points).toInt())
            var m = 0f
            for (i in a until min(b, frameCount)) m = max(m, level[i])
            out[p] = m
        }
        return out
    }

    companion object {
        const val CH_FULL = 0
        const val CH_BASS = 1
        const val CH_MID = 2
        const val CH_TREBLE = 3
        const val WAVE_POINTS = 64

        val EMPTY: AudioAnalysis by lazy {
            AudioAnalysis(
                sampleRate = 44100,
                hopSize = 512,
                fftSize = 2048,
                bandCount = 128,
                frameCount = 0,
                durationSec = 16.0,
                bandCenters = FloatArray(128) { 30f * (it + 1) },
                bandEdges = FloatArray(129) { 20f * (it + 1) },
                bands = FloatArray(0),
                energy = Array(4) { FloatArray(0) },
                flux = Array(4) { FloatArray(0) },
                beats = Array(4) { FloatArray(0) },
                waveform = FloatArray(0),
                level = FloatArray(0),
            )
        }
    }
}
