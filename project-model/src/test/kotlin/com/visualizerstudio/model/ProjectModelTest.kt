package com.visualizerstudio.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProjectModelTest {

    @Test
    fun projectRoundTripsThroughJson() {
        val p = BuiltInPresets.all.first().applyTo(Project(name = "Test"))
            .copy(layers = BuiltInPresets.all.flatMap { it.layers } + LogoLayer())
        val json = ProjectJson.encodeProject(p)
        val back = ProjectJson.decodeProject(json)
        assertEquals(p, back)
        assertTrue(json.contains("\"kind\": \"spectrum\""))
    }

    @Test
    fun tenPresetsRoundTrip() {
        assertEquals(10, BuiltInPresets.all.size)
        BuiltInPresets.all.forEach { s ->
            assertEquals(s, ProjectJson.decodeStyle(ProjectJson.encodeStyle(s)))
        }
    }

    @Test
    fun unknownFieldsAreIgnored() {
        val p = ProjectJson.decodeProject("""{"name":"X","futureField":42,"layers":[]}""")
        assertEquals("X", p.name)
    }

    @Test
    fun exportSizes4k() {
        fun s(a: AspectPreset) = ExportSizes.sizeFor(FormatConfig(a), ExportResolution.P2160)
        assertEquals(3840 to 2160, s(AspectPreset.R16_9))
        assertEquals(2160 to 3840, s(AspectPreset.R9_16))
        assertEquals(2160 to 2160, s(AspectPreset.R1_1))
        val (w, h) = s(AspectPreset.R21_9)
        assertTrue(w <= ExportSizes.MAX_LONG_SIDE && h % 2 == 0)
        assertEquals(1920 to 1080, ExportSizes.sizeFor(FormatConfig(AspectPreset.R16_9), ExportResolution.P1080))
        assertEquals(720 to 1280, ExportSizes.sizeFor(FormatConfig(AspectPreset.R9_16), ExportResolution.P720))
    }
}
