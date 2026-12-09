package com.visualizerstudio.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VisionAnalysisTest {

    @Test
    fun detectsDarkZoneAndHorizonAndPalette() {
        val w = 100
        val h = 100
        // Mitad superior brillante cian, mitad inferior oscura casi negra -> horizonte en y=0.50
        val argb = IntArray(w * h) { idx ->
            val y = idx / w
            if (y < 50) 0xFF00D8FF.toInt() else 0xFF080A10.toInt()
        }
        val res = SceneAnalysisCore.analyzeGrid(argb, w, h, subjectMask = null)
        assertNotNull("Debe detectar horizonte", res.horizonY)
        assertEquals(0.5f, res.horizonY!!, 0.05f)
        // Zona oscura debe caer en la mitad inferior (y > 0.55)
        assertTrue("darkZone y=${res.darkZone.second}", res.darkZone.second > 0.55f)
        assertTrue(res.palette.isNotEmpty())
        assertTrue(res.suggestions.any { it.kind == SuggestionKind.DARK_ZONE })
        assertTrue(res.suggestions.any { it.kind == SuggestionKind.HORIZON })
    }

    @Test
    fun prioritizesBehindSubjectWhenSubjectPresent() {
        val w = 100
        val h = 100
        val argb = IntArray(w * h) { 0xFF202030.toInt() }
        val mask = ByteArray(w * h) { idx ->
            val x = idx % w; val y = idx / w
            if (x in 35..65 && y in 20..85) 255.toByte() else 0
        }
        val res = SceneAnalysisCore.analyzeGrid(argb, w, h, subjectMask = mask)
        assertTrue(res.hasSubject)
        assertEquals(SuggestionKind.BEHIND_SUBJECT, res.suggestions.first().kind)
        assertTrue(res.suggestions.any { it.kind == SuggestionKind.CONTOUR })
    }
}
