package com.visualizerstudio.export

import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.util.Log
import com.visualizerstudio.model.ExportConfig
import com.visualizerstudio.model.ExportResolution
import com.visualizerstudio.model.ExportSizes
import com.visualizerstudio.model.FormatConfig
import com.visualizerstudio.model.VideoCodecType
import kotlin.math.roundToInt

/**
 * Consulta las capacidades reales de los encoders de hardware/software del
 * dispositivo para determinar qué resoluciones (hasta 4K) y tasas de fps
 * puede codificar el teléfono.
 */
object CodecCapabilities {
    private const val TAG = "VS-CodecCaps"

    data class CodecSupport(
        val codec: VideoCodecType,
        val encoderName: String?,
        val supportedResolutions: List<ExportResolution>,
        val maxWidth: Int,
        val maxHeight: Int,
        val supports60FpsAtSelected: Boolean,
        /** Tamaño máximo real ajustado al aspect ratio si 4K no está soportado. */
        val bestFallbackSize: Pair<Int, Int>,
    )

    fun probe(format: FormatConfig, desiredFps: Int, codec: VideoCodecType): CodecSupport {
        val ratio = format.ratio()
        val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
        val encoders = list.codecInfos.filter { info ->
            info.isEncoder && info.supportedTypes.any { it.equals(codec.mime, ignoreCase = true) }
        }
        // Preferir encoder hardware (no OMX.google / c2.android) si existe
        val sorted = encoders.sortedBy { isSoftware(it.name) }

        val supported = ArrayList<ExportResolution>()
        var bestEncoder: MediaCodecInfo? = sorted.firstOrNull()
        var bestCaps: MediaCodecInfo.VideoCapabilities? = null

        for (enc in sorted) {
            val caps = try {
                enc.getCapabilitiesForType(codec.mime).videoCapabilities
            } catch (_: Exception) { null } ?: continue
            bestEncoder = enc
            bestCaps = caps
            for (res in ExportResolution.entries) {
                val (w, h) = ExportSizes.sizeFor(ratio, res.shortSide)
                if (isSupportedSafe(caps, w, h, desiredFps)) {
                    if (res !in supported) supported.add(res)
                }
            }
            if (supported.isNotEmpty()) break
        }

        // Si ningún encoder pasó con 60fps o estricto, comprobamos sólo tamaño
        if (supported.isEmpty() && bestCaps != null) {
            for (res in ExportResolution.entries) {
                val (w, h) = ExportSizes.sizeFor(ratio, res.shortSide)
                if (isSizeOnlySafe(bestCaps, w, h)) supported.add(res)
            }
        }
        if (supported.isEmpty()) supported.add(ExportResolution.P720)

        val maxW = bestCaps?.supportedWidths?.upper ?: 1920
        val maxH = bestCaps?.supportedHeights?.upper ?: 1080
        val fallback = computeMaxSupportedSize(bestCaps, ratio)

        val topSupported = supported.last()
        val (tw, th) = ExportSizes.sizeFor(ratio, topSupported.shortSide)
        val supports60 = bestCaps?.let { isSupportedSafe(it, tw, th, 60) } ?: false

        Log.d(TAG, "Codec ${codec.mime}: encoder=${bestEncoder?.name} supported=$supported fallback=$fallback")
        return CodecSupport(
            codec = codec,
            encoderName = bestEncoder?.name,
            supportedResolutions = supported,
            maxWidth = maxW,
            maxHeight = maxH,
            supports60FpsAtSelected = supports60,
            bestFallbackSize = fallback,
        )
    }

    /**
     * Devuelve el par (ancho, alto) final a exportar: si el dispositivo soporta la resolución
     * solicitada, la usa tal cual; si no, usa la mayor resolución soportada con el mismo aspect ratio.
     */
    fun resolveExportSize(format: FormatConfig, cfg: ExportConfig): Pair<Int, Int> {
        val ratio = format.ratio()
        val (reqW, reqH) = ExportSizes.sizeFor(ratio, cfg.resolution.shortSide)
        val caps = findCaps(cfg.codec) ?: return reqW to reqH
        if (isSizeOnlySafe(caps, reqW, reqH)) return reqW to reqH

        // Buscar primero hacia abajo en los presets estándar
        for (res in ExportResolution.entries.reversed()) {
            if (res.shortSide <= cfg.resolution.shortSide) {
                val (w, h) = ExportSizes.sizeFor(ratio, res.shortSide)
                if (isSizeOnlySafe(caps, w, h)) return w to h
            }
        }
        return computeMaxSupportedSize(caps, ratio)
    }

    fun findCaps(codec: VideoCodecType): MediaCodecInfo.VideoCapabilities? {
        val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
        val encoders = list.codecInfos.filter {
            it.isEncoder && it.supportedTypes.any { t -> t.equals(codec.mime, ignoreCase = true) }
        }.sortedBy { isSoftware(it.name) }
        for (e in encoders) {
            try {
                return e.getCapabilitiesForType(codec.mime).videoCapabilities
            } catch (_: Exception) {}
        }
        return null
    }

    private fun computeMaxSupportedSize(caps: MediaCodecInfo.VideoCapabilities?, ratio: Float): Pair<Int, Int> {
        if (caps == null) return ExportSizes.sizeFor(ratio, 1080)
        // Probar alturas cortas descendentes desde 2160 hasta 480 en pasos de 16
        for (short in 2160 downTo 480 step 16) {
            val (w, h) = ExportSizes.sizeFor(ratio, short)
            if (isSizeOnlySafe(caps, w, h)) return w to h
        }
        return ExportSizes.sizeFor(ratio, 720)
    }

    private fun isSupportedSafe(caps: MediaCodecInfo.VideoCapabilities, w: Int, h: Int, fps: Int): Boolean {
        return try {
            caps.isSizeSupported(w, h) && caps.areSizeAndRateSupported(w, h, fps.toDouble())
        } catch (_: Exception) {
            false
        }
    }

    private fun isSizeOnlySafe(caps: MediaCodecInfo.VideoCapabilities, w: Int, h: Int): Boolean {
        return try {
            caps.isSizeSupported(w, h)
        } catch (_: Exception) {
            false
        }
    }

    private fun isSoftware(name: String): Boolean {
        val n = name.lowercase()
        return n.startsWith("omx.google.") || n.startsWith("c2.android.") || n.contains(".sw.")
    }

    fun buildVideoFormat(codec: VideoCodecType, w: Int, h: Int, fps: Int, quality: Float): MediaFormat {
        val fmt = MediaFormat.createVideoFormat(codec.mime, w, h)
        fmt.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
        fmt.setInteger(MediaFormat.KEY_BIT_RATE, ExportSizes.bitrateFor(w, h, fps, codec, quality))
        fmt.setInteger(MediaFormat.KEY_FRAME_RATE, fps)
        fmt.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        return fmt
    }
}
