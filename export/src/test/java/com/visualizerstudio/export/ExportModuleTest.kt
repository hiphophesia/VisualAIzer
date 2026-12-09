package com.visualizerstudio.export

import com.visualizerstudio.model.ExportConfig
import com.visualizerstudio.model.ExportResolution
import com.visualizerstudio.model.ExportSizes
import com.visualizerstudio.model.FormatConfig
import com.visualizerstudio.model.VideoCodecType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ExportModuleTest {

    @Test
    fun exportSizesCoverAllAspectRatiosAt4K() {
        val f169 = FormatConfig(com.visualizerstudio.model.AspectPreset.R16_9)
        val f916 = FormatConfig(com.visualizerstudio.model.AspectPreset.R9_16)
        val f11 = FormatConfig(com.visualizerstudio.model.AspectPreset.R1_1)
        val f45 = FormatConfig(com.visualizerstudio.model.AspectPreset.R4_5)

        assertEquals(3840 to 2160, ExportSizes.sizeFor(f169, ExportResolution.P2160))
        assertEquals(2160 to 3840, ExportSizes.sizeFor(f916, ExportResolution.P2160))
        assertEquals(2160 to 2160, ExportSizes.sizeFor(f11, ExportResolution.P2160))
        val (w45, h45) = ExportSizes.sizeFor(f45, ExportResolution.P2160)
        assertEquals(2160, w45)
        assertTrue(h45 in 2688..2720)
    }

    @Test
    fun bitrateScalesWithResolutionFpsAndCodec() {
        val br1080 = ExportSizes.bitrateFor(1920, 1080, 30, VideoCodecType.H264, 1f)
        val br4k60 = ExportSizes.bitrateFor(3840, 2160, 60, VideoCodecType.H264, 1f)
        val brHevc = ExportSizes.bitrateFor(3840, 2160, 60, VideoCodecType.HEVC, 1f)
        assertTrue(br4k60 > br1080 * 2)
        assertTrue(brHevc < br4k60)
    }
}
