package com.visualizerstudio.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests JVM puros (sin dispositivo ni framework Android) de la lógica del
 * informe de crash (C3): el truncado del trace que viaja por el Intent y la
 * detección del proceso `:crash`.
 *
 * El resto de C3 (escritura en cacheDir, startActivity, kill diferido) y los
 * demás críticos (C1 es Gradle, C2/C4 necesitan ViewModel/Bitmap de Android)
 * no se pueden probar en JVM sin Robolectric: no hay tests para ellos aquí.
 */
class CrashReportTest {

    @Test
    fun `truncate deja intacto un trace corto`() {
        val trace = "java.lang.RuntimeException: boom\n\tat Foo.bar(Foo.kt:1)"
        assertEquals(trace, CrashReport.truncate(trace))
    }

    @Test
    fun `truncate recorta un trace largo y marca el corte`() {
        val trace = "x".repeat(CrashReport.MAX_TRACE_CHARS + 10_000)
        val out = CrashReport.truncate(trace)
        assertTrue(out.length <= CrashReport.MAX_TRACE_CHARS + CrashReport.TRUNCATED_SUFFIX.length)
        assertTrue(out.startsWith("x".repeat(CrashReport.MAX_TRACE_CHARS)))
        assertTrue(out.endsWith(CrashReport.TRUNCATED_SUFFIX))
    }

    @Test
    fun `truncate respeta un limite menor`() {
        val out = CrashReport.truncate("abcdef", maxChars = 3)
        assertEquals("abc" + CrashReport.TRUNCATED_SUFFIX, out)
    }

    @Test
    fun `isCrashProcessName detecta solo el proceso crash`() {
        assertTrue(CrashReport.isCrashProcessName("com.visualizerstudio:crash"))
        assertFalse(CrashReport.isCrashProcessName("com.visualizerstudio"))
        assertFalse(CrashReport.isCrashProcessName("com.visualizerstudio:export"))
        assertFalse(CrashReport.isCrashProcessName(null))
        assertFalse(CrashReport.isCrashProcessName(""))
    }
}
