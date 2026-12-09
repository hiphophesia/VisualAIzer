package com.visualizerstudio.audio

import com.visualizerstudio.audio.dsp.BeatDetector
import com.visualizerstudio.audio.dsp.FFT
import com.visualizerstudio.audio.dsp.FloatList
import com.visualizerstudio.audio.dsp.LogBandMapper
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Analizador en streaming: recibe PCM mono en float (bloques de cualquier tamaño)
 * y produce un [AudioAnalysis] al llamar a [finish]. No guarda el PCM completo:
 * sólo las bandas por frame, así que una pista de 5 min ocupa ~13 MB.
 *
 * Puro Kotlin (sin Android) → testeable en la JVM.
 */
class StreamingAnalyzer(
    val sampleRate: Int,
    val fftSize: Int = 2048,
    val hop: Int = 512,
    val bandCount: Int = 128,
) {
    init {
        // H-08 (T12): sin estas guardas, hop=0 cuelga push() en un bucle infinito
        // (filled nunca avanza y remaining nunca disminuye), hop>fftSize rompe
        // System.arraycopy y hop negativo hace crecer filled sin control.
        // Se validan aquí, antes de construir FFT/LogBandMapper, para fallar
        // rápido con un mensaje claro en lugar de colgar o lanzar tarde.
        require(sampleRate > 0) { "sampleRate debe ser > 0: $sampleRate" }
        require(fftSize >= 2 && (fftSize and (fftSize - 1)) == 0) {
            "fftSize debe ser potencia de 2 (>= 2): $fftSize"
        }
        require(hop in 1..fftSize) { "hop debe cumplir 1 <= hop <= fftSize ($fftSize): $hop" }
        require(bandCount > 0) { "bandCount debe ser > 0: $bandCount" }
    }

    private val fft = FFT(fftSize)
    private val window = FFT.hann(fftSize)
    private val mapper = LogBandMapper(fftSize, sampleRate, bandCount)
    private val buf = FloatArray(fftSize)
    // Prefijo de ceros: el frame 0 queda centrado en t = 0.
    private var filled = fftSize / 2
    private var totalSamples = 0L
    private val mags = FloatArray(fftSize / 2 + 1)
    private val bandTmp = FloatArray(bandCount)
    /** Compensación de pendiente (+3 dB/octava respecto a 1 kHz) para que los agudos se vean. */
    private val tilt = FloatArray(bandCount) { (3.0 * log2(mapper.centers[it] / 1000.0)).toFloat() }

    private val dbFrames = FloatList(bandCount * 4096)
    private val waveFrames = FloatList(AudioAnalysis.WAVE_POINTS * 4096)
    private val levelFrames = FloatList(4096)

    val framesSoFar: Int get() = levelFrames.size

    fun push(samples: FloatArray, offset: Int = 0, count: Int = samples.size) {
        totalSamples += count
        var o = offset
        var remaining = count
        while (remaining > 0) {
            val n = minOf(remaining, fftSize - filled)
            System.arraycopy(samples, o, buf, filled, n)
            filled += n; o += n; remaining -= n
            if (filled == fftSize) {
                processFrame()
                System.arraycopy(buf, hop, buf, 0, fftSize - hop)
                filled -= hop
            }
        }
    }

    private fun processFrame() {
        fft.magnitudes(buf, window, mags)
        mapper.map(mags, bandTmp)
        for (b in 0 until bandCount) dbFrames.add(20f * log10(bandTmp[b] + 1e-9f) + tilt[b])

        // Nivel RMS del hop central.
        val c = fftSize / 2
        var acc = 0f
        for (i in c - hop / 2 until c + hop / 2) acc += buf[i] * buf[i]
        levelFrames.add(sqrt(acc / hop))

        // Forma de onda: WAVE_POINTS bloques promediados alrededor del centro.
        val span = fftSize / 2
        val start = c - span / 2
        val per = span / AudioAnalysis.WAVE_POINTS
        for (k in 0 until AudioAnalysis.WAVE_POINTS) {
            var s = 0f
            val a = start + k * per
            for (i in a until a + per) s += buf[i]
            waveFrames.add(s / per)
        }
    }

    fun finish(): AudioAnalysis {
        val durationSec = totalSamples.toDouble() / sampleRate
        // Vaciar la cola con ceros para que el último tramo tenga frames.
        val pad = FloatArray(fftSize / 2)
        val saved = totalSamples
        push(pad)
        totalSamples = saved

        val frames = levelFrames.size
        val db = dbFrames.toArray()

        // --- Normalización por pista en dB: el percentil 99.5 → 1.0, rango 55 dB.
        val refDb = max(percentile(db, 0.995f), -60f)
        val range = 55f
        val floorDb = refDb - range
        val bands = FloatArray(db.size)
        for (i in db.indices) {
            val v = ((db[i] - floorDb) / range).coerceIn(0f, 1f)
            bands[i] = v.toDouble().pow(1.5).toFloat()
        }

        // --- Canales: completo, graves, medios, agudos.
        val chRanges = arrayOf(0f to 1e9f, 0f to 250f, 250f to 4000f, 4000f to 1e9f)
        val chBands = chRanges.map { (lo, hi) ->
            (0 until bandCount).filter { mapper.centers[it] >= lo && mapper.centers[it] < hi }.toIntArray()
                .let { if (it.isEmpty()) intArrayOf(0) else it }
        }
        val frameRate = sampleRate.toDouble() / hop
        val energy = Array(4) { FloatArray(frames) }
        val flux = Array(4) { FloatArray(frames) }
        for (ch in 0 until 4) {
            val idx = chBands[ch]
            val e = energy[ch]; val fl = flux[ch]
            for (f in 0 until frames) {
                var sum = 0f; var fx = 0f
                val o = f * bandCount
                for (b in idx) {
                    val v = bands[o + b]
                    sum += v
                    if (f > 0) fx += max(0f, v - bands[o - bandCount + b])
                }
                e[f] = sum / idx.size
                fl[f] = fx / idx.size
            }
            // Normalizar la energía: percentil 98 → 1.
            val p98 = max(percentile(e, 0.98f), 0.05f)
            for (f in 0 until frames) e[f] = (e[f] / p98).coerceIn(0f, 1f).toDouble().pow(1.2).toFloat()
        }
        val beats = Array(4) { BeatDetector.detect(flux[it], frameRate) }

        // --- Forma de onda y nivel normalizados.
        val wave = waveFrames.toArray()
        var wMax = 1e-6f
        for (v in wave) wMax = max(wMax, abs(v))
        for (i in wave.indices) wave[i] /= wMax
        val level = levelFrames.toArray()
        var lMax = 1e-6f
        for (v in level) lMax = max(lMax, v)
        for (i in level.indices) level[i] /= lMax

        return AudioAnalysis(
            sampleRate = sampleRate, hopSize = hop, fftSize = fftSize, bandCount = bandCount,
            frameCount = frames, durationSec = durationSec,
            bandCenters = mapper.centers, bandEdges = mapper.edges,
            bands = bands, energy = energy, flux = flux, beats = beats, waveform = wave, level = level,
        )
    }

    companion object {
        /** Percentil aproximado mediante histograma (O(n), sin ordenar). */
        fun percentile(values: FloatArray, q: Float): Float {
            if (values.isEmpty()) return 0f
            var lo = Float.MAX_VALUE; var hi = -Float.MAX_VALUE
            for (v in values) { if (v < lo) lo = v; if (v > hi) hi = v }
            if (hi - lo < 1e-9f) return hi
            val bins = 2048
            val hist = IntArray(bins)
            val scale = (bins - 1) / (hi - lo)
            for (v in values) hist[((v - lo) * scale).toInt()]++
            val target = (q * values.size).toLong()
            var acc = 0L
            for (i in 0 until bins) {
                acc += hist[i]
                if (acc >= target) return lo + i / scale
            }
            return hi
        }
    }
}
