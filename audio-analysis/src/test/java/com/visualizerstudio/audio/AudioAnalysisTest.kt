package com.visualizerstudio.audio

import com.visualizerstudio.audio.dsp.BeatDetector
import com.visualizerstudio.audio.dsp.Envelope
import com.visualizerstudio.audio.dsp.FFT
import com.visualizerstudio.audio.dsp.LogBandMapper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sin
import kotlin.random.Random

class FftTest {

    @Test
    fun sineProducesPeakAtExpectedBin() {
        val n = 2048; val sr = 44100
        val fft = FFT(n)
        val bin = 93 // frecuencia exactamente en un bin
        val freq = bin * sr.toDouble() / n
        val x = FloatArray(n) { (0.8 * sin(2 * PI * freq * it / sr)).toFloat() }
        val mags = FloatArray(n / 2 + 1)
        fft.magnitudes(x, FFT.hann(n), mags)
        val peak = mags.indices.maxByOrNull { mags[it] }!!
        assertEquals(bin, peak)
        // Normalización: amplitud ≈ 0.8
        assertEquals(0.8f, mags[bin], 0.02f)
    }

    @Test
    fun matchesNaiveDft() {
        val n = 64
        val rnd = Random(1)
        val re = FloatArray(n) { rnd.nextFloat() * 2 - 1 }
        val im = FloatArray(n)
        val ref = re.copyOf()
        FFT(n).transform(re, im)
        for (k in 0 until n) {
            var sr = 0.0; var si = 0.0
            for (t in 0 until n) {
                val a = -2 * PI * k * t / n
                sr += ref[t] * kotlin.math.cos(a); si += ref[t] * sin(a)
            }
            assertEquals(sr, re[k].toDouble(), 1e-3)
            assertEquals(si, im[k].toDouble(), 1e-3)
        }
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsNonPowerOfTwo() { FFT(1000) }

    @Test
    fun logBandsAreMonotonicAndFindSine() {
        val m = LogBandMapper(4096, 48000, 64)
        for (i in 1 until m.edges.size) assertTrue(m.edges[i] > m.edges[i - 1])
        val n = 4096; val sr = 48000
        val x = FloatArray(n) { sin(2 * PI * 1000.0 * it / sr).toFloat() }
        val mags = FloatArray(n / 2 + 1)
        FFT(n).magnitudes(x, FFT.hann(n), mags)
        val bands = FloatArray(64)
        m.map(mags, bands)
        val best = bands.indices.maxByOrNull { bands[it] }!!
        assertTrue("banda ${m.centers[best]} Hz", abs(m.centers[best] - 1000f) < 150f)
    }

    @Test
    fun envelopeAttackFasterThanRelease() {
        val e = Envelope(attackMs = 10f, releaseMs = 300f)
        repeat(5) { e.step(1f, 1f / 60) }
        assertTrue(e.value > 0.9f)
        repeat(5) { e.step(0f, 1f / 60) }
        assertTrue(e.value > 0.6f) // cae despacio
    }
}

class BeatDetectionTest {

    /** Tren de "bombos" a [bpm] sobre ruido de fondo suave. */
    private fun kickTrack(sr: Int, seconds: Double, bpm: Double): FloatArray {
        val beat = 60.0 / bpm
        val rnd = Random(7)
        return FloatArray((sr * seconds).toInt()) { i ->
            val t = i.toDouble() / sr
            val tb = t % beat
            val kick = sin(2 * PI * (50 + 80 * exp(-tb * 30)) * tb) * exp(-tb * 12)
            (0.9 * kick + 0.01 * (rnd.nextFloat() * 2 - 1)).toFloat()
        }
    }

    @Test
    fun detects120BpmKicks() {
        val sr = 44100
        val a = AudioAnalyzer.analyzeSamples(kickTrack(sr, 10.0, 120.0), sr)
        val beats = a.beats[AudioAnalysis.CH_BASS]
        val times = beats.indices.filter { beats[it] > 0 }.map { it / a.frameRate }
        // 10 s a 120 BPM = 20 bombos
        assertTrue("detectados ${times.size}", times.size in 18..21)
        val intervals = times.zipWithNext { x, y -> y - x }
        val median = intervals.sorted()[intervals.size / 2]
        assertEquals(0.5, median, 0.03)
    }

    @Test
    fun steadyToneHasNoBeats() {
        val sr = 44100
        val x = FloatArray(sr * 5) { (0.5 * sin(2 * PI * 440.0 * it / sr)).toFloat() }
        val a = AudioAnalyzer.analyzeSamples(x, sr)
        val count = a.beats[AudioAnalysis.CH_FULL].count { it > 0 }
        assertTrue("beats en tono constante: $count", count <= 1)
    }

    @Test
    fun detectorOnSyntheticFlux() {
        val fr = 86.0
        val flux = FloatArray(860) { if (it % 43 == 10) 1f else 0.05f }
        val out = BeatDetector.detect(flux, fr)
        assertEquals(20, out.count { it > 0 })
    }

    @Test
    fun beatEnvelopeDecays() {
        val sr = 44100
        val a = AudioAnalyzer.analyzeSamples(kickTrack(sr, 4.0, 120.0), sr)
        val beats = a.beats[AudioAnalysis.CH_BASS]
        val first = beats.indices.first { beats[it] > 0 } / a.frameRate
        val atBeat = a.beatEnvelope(first, AudioAnalysis.CH_BASS, 0.2f)
        val later = a.beatEnvelope(first + 0.3, AudioAnalysis.CH_BASS, 0.2f)
        assertTrue(atBeat > 0.3f && later < atBeat * 0.3f)
    }

    @Test
    fun analysisTimingAndNormalization() {
        val sr = 22050
        val a = AudioAnalyzer.analyzeSamples(DemoSignal.generate(sr, 3.0), sr)
        assertEquals(3.0, a.durationSec, 1e-6)
        assertEquals(3.0 * a.frameRate, a.frameCount.toDouble(), 3.0)
        assertTrue(a.bands.all { it in 0f..1f })
        assertTrue(a.energy.all { e -> e.all { it in 0f..1f } })
    }
}

/**
 * Validación de parámetros de [StreamingAnalyzer] (H-08/T12): sin estas
 * guardas, hop=0 cuelga push() en un bucle infinito. Todos los casos
 * inválidos deben fallar rápido en el constructor con IllegalArgumentException.
 */
class StreamingAnalyzerValidationTest {

    @Test(expected = IllegalArgumentException::class)
    fun rejectsHopZero() { StreamingAnalyzer(44100, fftSize = 2048, hop = 0) }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsNegativeHop() { StreamingAnalyzer(44100, fftSize = 2048, hop = -512) }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsHopGreaterThanFftSize() { StreamingAnalyzer(44100, fftSize = 2048, hop = 2049) }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsNonPowerOfTwoFftSize() { StreamingAnalyzer(44100, fftSize = 1000) }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsFftSizeOne() { StreamingAnalyzer(44100, fftSize = 1) }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsZeroSampleRate() { StreamingAnalyzer(0) }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsNegativeSampleRate() { StreamingAnalyzer(-44100) }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsZeroBandCount() { StreamingAnalyzer(44100, bandCount = 0) }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsNegativeBandCount() { StreamingAnalyzer(44100, bandCount = -1) }

    @Test(expected = IllegalArgumentException::class)
    fun analyzeSamplesRejectsNonPowerOfTwoFftSize() {
        AudioAnalyzer.analyzeSamples(FloatArray(1024), 44100, fftSize = 1000)
    }

    @Test(expected = IllegalArgumentException::class)
    fun analyzeSamplesRejectsNonPositiveSampleRate() {
        AudioAnalyzer.analyzeSamples(FloatArray(1024), 0)
    }

    @Test
    fun acceptsDefaultValidParameters() {
        // Control positivo: los valores por defecto (44100/2048/512/128) y los
        // límites hop=1 y hop=fftSize deben seguir funcionando.
        val a = StreamingAnalyzer(44100).apply { push(FloatArray(4096)) }.finish()
        assertTrue(a.frameCount > 0)
        StreamingAnalyzer(44100, fftSize = 2048, hop = 1).apply { push(FloatArray(4096)) }.finish()
        StreamingAnalyzer(44100, fftSize = 2048, hop = 2048).apply { push(FloatArray(4096)) }.finish()
    }
}
