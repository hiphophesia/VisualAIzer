package com.visualizerstudio.layers

import com.visualizerstudio.audio.AudioAnalyzer
import com.visualizerstudio.audio.DemoSignal
import com.visualizerstudio.model.AudioReactivity
import com.visualizerstudio.model.FrequencyBand
import com.visualizerstudio.model.ReactionType
import com.visualizerstudio.model.SpectrumLayer
import com.visualizerstudio.model.SpectrumShape
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot

class SpectrumPathAndReactorTest {

    @Test
    fun allShapesProduceFiniteUnitNormalsAndPoints() {
        for (shape in SpectrumShape.entries) {
            if (shape == SpectrumShape.TEXT) continue // android.graphics.Path requiere runtime Android o Robolectric
            val free = if (shape == SpectrumShape.FREEFORM) listOf(0.1f, 0.2f, 0.5f, 0.8f, 0.9f, 0.3f) else emptyList()
            val layer = SpectrumLayer(shape = shape, barCount = 48, freeformPoints = free)
            val data = SpectrumPathBuilder.build(layer, 48, aspect = 9f / 16f, timeSec = 1.5, beatPulse = 0.5f)
            assertEquals(48, data.count)
            for (i in 0 until data.count) {
                assertTrue("NaN in $shape", !data.px[i].isNaN() && !data.py[i].isNaN())
                val len = hypot(data.nx[i], data.ny[i])
                assertEquals("Non-unit normal in $shape", 1f, len, 0.05f)
            }
        }
    }

    @Test
    fun reactorProducesBoundedResponseAcrossModes() {
        val sr = 44100
        val analysis = AudioAnalyzer.analyzeSamples(DemoSignal.generate(sr, 4.0, 120.0), sr)
        val reactor = AudioReactor()
        val out = FloatArray(64)

        for (mode in ReactionType.entries) {
            val react = AudioReactivity(band = FrequencyBand.BASS, reaction = mode, sensitivity = 1.2f, gain = 1.0f)
            reactor.beginFrame(0.5)
            reactor.sampleSpectrum("test_$mode", analysis, 0.5, 1f / 60f, 64, react, isWaveform = false, out = out)
            assertTrue("All values finite in $mode", out.all { it.isFinite() && it >= 0f })
            val scalar = reactor.sampleScalar("scalar_$mode", analysis, 0.5, 1f / 60f, react)
            assertTrue("Scalar finite in $mode", scalar.isFinite() && scalar >= 0f)
        }
    }
}
