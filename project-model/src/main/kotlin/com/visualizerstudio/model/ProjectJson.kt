package com.visualizerstudio.model

import kotlinx.serialization.json.Json
import kotlin.math.roundToInt

/** Serialización JSON de proyectos y estilos. Tolerante a campos nuevos/desconocidos. */
object ProjectJson {
    val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
        classDiscriminator = "kind"
        coerceInputValues = true
    }

    fun encodeProject(p: Project): String = json.encodeToString(Project.serializer(), p)
    fun decodeProject(s: String): Project = json.decodeFromString(Project.serializer(), s)
    fun encodeStyle(s: StylePreset): String = json.encodeToString(StylePreset.serializer(), s)
    fun decodeStyle(s: String): StylePreset = json.decodeFromString(StylePreset.serializer(), s)
}

/** Cálculo de tamaños de salida por formato y resolución. */
object ExportSizes {
    /** Lado largo máximo admitido (los encoders 4K suelen limitarse a 4096). */
    const val MAX_LONG_SIDE = 4096

    /**
     * Devuelve (ancho, alto). El lado corto es exactamente el de la resolución
     * (720/1080/1440/2160) y el largo se alinea a 16 px. Ejemplos:
     * 16:9 4K → 3840×2160, 9:16 4K → 2160×3840, 1:1 4K → 2160×2160.
     */
    fun sizeFor(format: FormatConfig, res: ExportResolution): Pair<Int, Int> =
        sizeFor(format.ratio(), res.shortSide)

    fun sizeFor(ratio: Float, shortSide: Int): Pair<Int, Int> {
        var short = shortSide
        var long = align16((short * maxOf(ratio, 1f / ratio)).roundToInt())
        if (long > MAX_LONG_SIDE) {
            // Formatos muy panorámicos: limitar el lado largo y reducir el corto.
            long = MAX_LONG_SIDE
            short = align2((long / maxOf(ratio, 1f / ratio)).roundToInt())
        }
        return if (ratio >= 1f) long to short else short to long
    }

    /** Tamaño de render reducido para la vista previa (lado corto ≤ [maxShort]). */
    fun previewSize(ratio: Float, maxShort: Int): Pair<Int, Int> {
        val short = maxShort
        val long = align2((short * maxOf(ratio, 1f / ratio)).roundToInt())
        return if (ratio >= 1f) long to short else short to long
    }

    /** Bitrate automático (~0.1 bits por píxel a 30 fps, ajustado para 60 fps). */
    fun bitrateFor(w: Int, h: Int, fps: Int, codec: VideoCodecType, quality: Float = 1f): Int {
        val bpp = if (codec == VideoCodecType.HEVC) 0.07 else 0.11
        val fpsFactor = if (fps > 30) 1.5 else 1.0
        val br = w.toDouble() * h * 30 * bpp * fpsFactor * quality
        return br.coerceIn(2_000_000.0, 100_000_000.0).toInt()
    }

    private fun align16(v: Int) = ((v + 8) / 16) * 16
    private fun align2(v: Int) = (v / 2) * 2
}
