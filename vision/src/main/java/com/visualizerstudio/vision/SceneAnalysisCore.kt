package com.visualizerstudio.vision

import com.visualizerstudio.model.AudioReactivity
import com.visualizerstudio.model.BlendMode
import com.visualizerstudio.model.ColorConfig
import com.visualizerstudio.model.ColorMode
import com.visualizerstudio.model.FrequencyBand
import com.visualizerstudio.model.LayerCommon
import com.visualizerstudio.model.MaskConfig
import com.visualizerstudio.model.MaskType
import com.visualizerstudio.model.MirrorMode
import com.visualizerstudio.model.SpectrumLayer
import com.visualizerstudio.model.SpectrumShape
import com.visualizerstudio.model.SpectrumStyle
import com.visualizerstudio.model.Transform
import com.visualizerstudio.render.MaskFrame
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

enum class SuggestionKind(val label: String) {
    BEHIND_SUBJECT("Detrás del sujeto"),
    DARK_ZONE("Zona oscura"),
    HORIZON("Sobre el horizonte"),
    CONTOUR("Siguiendo contorno"),
}

data class SceneSuggestion(
    val kind: SuggestionKind,
    val title: String,
    val description: String,
    val score: Float,
    val layer: SpectrumLayer,
)

data class SmartAnalysisResult(
    val palette: IntArray,
    val maskFrames: List<MaskFrame>,
    val hasSubject: Boolean,
    val subjectCoverage: Float,
    val horizonY: Float?,
    val darkZone: Pair<Float, Float>,
    val suggestions: List<SceneSuggestion>,
)

/**
 * Núcleo matemático de análisis visual del fondo (puro Kotlin, testeable en JVM).
 * Trabaja sobre imágenes reescaladas a una rejilla rápida (ej. 160×160).
 */
object SceneAnalysisCore {

    fun analyzeGrid(
        argb: IntArray,
        w: Int,
        h: Int,
        subjectMask: ByteArray?, // w*h, 0..255
        maskFrames: List<MaskFrame> = emptyList(),
    ): SmartAnalysisResult {
        val n = w * h
        val luma = FloatArray(n)
        for (i in 0 until n) {
            val c = argb[i]
            val r = ((c ushr 16) and 0xFF) / 255f
            val g = ((c ushr 8) and 0xFF) / 255f
            val b = (c and 0xFF) / 255f
            luma[i] = 0.2126f * r + 0.7152f * g + 0.0722f * b
        }

        // Gradientes Sobel (horizontal y vertical)
        val edge = FloatArray(n)
        val horizEdge = FloatArray(n)
        for (y in 1 until h - 1) {
            for (x in 1 until w - 1) {
                val gx = -luma[(y - 1) * w + (x - 1)] + luma[(y - 1) * w + (x + 1)] -
                    2f * luma[y * w + (x - 1)] + 2f * luma[y * w + (x + 1)] -
                    luma[(y + 1) * w + (x - 1)] + luma[(y + 1) * w + (x + 1)]
                val gy = -luma[(y - 1) * w + (x - 1)] - 2f * luma[(y - 1) * w + x] - luma[(y - 1) * w + (x + 1)] +
                    luma[(y + 1) * w + (x - 1)] + 2f * luma[(y + 1) * w + x] + luma[(y + 1) * w + (x + 1)]
                val idx = y * w + x
                edge[idx] = hypot(gx, gy).coerceIn(0f, 1.5f)
                horizEdge[idx] = abs(gy).coerceIn(0f, 1.5f)
            }
        }

        // Saliencia = desviación local respecto al promedio global + peso central
        var meanLuma = 0f
        for (v in luma) meanLuma += v
        meanLuma /= max(1, n)

        val salience = FloatArray(n)
        for (y in 0 until h) {
            val dy = (y.toFloat() / h - 0.5f) * 2f
            for (x in 0 until w) {
                val dx = (x.toFloat() / w - 0.5f) * 2f
                val centerBias = (1f - hypot(dx, dy) * 0.6f).coerceAtLeast(0.1f)
                val i = y * w + x
                salience[i] = abs(luma[i] - meanLuma) * 0.6f + edge[i] * 0.4f * centerBias
            }
        }

        // 1. Paleta dominante (3 colores vibrantes/representativos)
        val palette = extractPalette(argb)

        // 2. Detección de sujeto desde la máscara
        var subjectCount = 0
        var sumSx = 0.0
        var sumSy = 0.0
        var minSx = w; var maxSx = 0; var minSy = h; var maxSy = 0
        if (subjectMask != null && subjectMask.size == n) {
            for (y in 0 until h) {
                for (x in 0 until w) {
                    val m = subjectMask[y * w + x].toInt() and 0xFF
                    if (m >= 128) {
                        subjectCount++
                        sumSx += x
                        sumSy += y
                        if (x < minSx) minSx = x; if (x > maxSx) maxSx = x
                        if (y < minSy) minSy = y; if (y > maxSy) maxSy = y
                    }
                }
            }
        }
        val subjectCoverage = subjectCount.toFloat() / max(1, n)
        val hasSubject = subjectCoverage in 0.04f..0.82f

        // 3. Zona oscura con menor saliencia (mediante sumas prefijas 2D)
        val darkScore = FloatArray(n) { i ->
            val subjPenalty = if (subjectMask != null && (subjectMask[i].toInt() and 0xFF) >= 128) 1.5f else 0f
            luma[i] * 0.55f + edge[i] * 0.25f + salience[i] * 0.2f + subjPenalty
        }
        val (darkX, darkY, darkQuality) = findBestWindow(darkScore, w, h)

        // 4. Horizonte estimado (fila con máxima energía de borde horizontal en 22%..78% de altura)
        var bestHorizonRow = -1
        var bestHorizonScore = 0f
        val yLo = (h * 0.22f).toInt()
        val yHi = (h * 0.78f).toInt()
        val rowScores = FloatArray(h)
        for (y in yLo until yHi) {
            var acc = 0f
            for (x in 1 until w - 1) acc += horizEdge[y * w + x]
            rowScores[y] = acc / max(1, w - 2)
            if (rowScores[y] > bestHorizonScore) {
                bestHorizonScore = rowScores[y]
                bestHorizonRow = y
            }
        }
        val avgRow = rowScores.slice(yLo until yHi).average().toFloat().coerceAtLeast(1e-4f)
        val horizonY = if (bestHorizonRow >= 0 && bestHorizonScore > avgRow * 1.45f && bestHorizonScore > 0.06f) {
            bestHorizonRow.toFloat() / h
        } else null

        // 5. Generar sugerencias ordenadas por calidad
        val suggestions = ArrayList<SceneSuggestion>()
        val accent1 = palette.getOrElse(0) { 0xFF00E5FF.toInt() }
        val accent2 = palette.getOrElse(1) { 0xFFB400FF.toInt() }
        val accent3 = palette.getOrElse(2) { 0xFFFF2E88.toInt() }

        if (hasSubject) {
            val scx = (sumSx / subjectCount / w).toFloat().coerceIn(0.2f, 0.8f)
            val scy = (sumSy / subjectCount / h).toFloat().coerceIn(0.2f, 0.8f)
            val subjSpan = max((maxSx - minSx).toFloat() / w, (maxSy - minSy).toFloat() / h).coerceIn(0.25f, 0.75f)
            suggestions.add(
                SceneSuggestion(
                    kind = SuggestionKind.BEHIND_SUBJECT,
                    title = "Detrás del sujeto",
                    description = "Anillo luminoso detrás de la silueta detectada (${(subjectCoverage * 100).toInt()}% del encuadre)",
                    score = 0.96f,
                    layer = SpectrumLayer(
                        common = LayerCommon(
                            name = "Detrás del sujeto",
                            transform = Transform(x = scx, y = scy),
                            blend = BlendMode.ADD,
                            mask = MaskConfig(type = MaskType.BEHIND_SUBJECT),
                        ),
                        shape = SpectrumShape.CIRCLE,
                        style = SpectrumStyle.BARS,
                        barCount = 96,
                        width = (subjSpan * 1.1f).coerceIn(0.42f, 0.85f),
                        height = 0.20f,
                        spacing = 0.4f,
                        mirror = MirrorMode.SYMMETRIC,
                        glow = 1.0f,
                        color = ColorConfig(ColorMode.GRADIENT, accent1, accent2, accent3),
                        reactivity = AudioReactivity(FrequencyBand.FULL, gain = 1.2f),
                    ),
                )
            )

            // Sugerencia de contorno siguiendo el borde del sujeto
            val contourPts = extractSubjectContour(subjectMask!!, w, h, maxPoints = 32)
            if (contourPts.size >= 12) {
                suggestions.add(
                    SceneSuggestion(
                        kind = SuggestionKind.CONTOUR,
                        title = "Contorno del sujeto",
                        description = "Trazo libre ajustado a la silueta superior del sujeto",
                        score = 0.85f,
                        layer = SpectrumLayer(
                            common = LayerCommon(
                                name = "Contorno inteligente",
                                transform = Transform(0.5f, 0.5f),
                                blend = BlendMode.SCREEN,
                            ),
                            shape = SpectrumShape.FREEFORM,
                            style = SpectrumStyle.LINE,
                            barCount = 72,
                            height = 0.08f,
                            thickness = 0.008f,
                            glow = 0.9f,
                            color = ColorConfig(ColorMode.BACKGROUND, accent1, accent2, accent3),
                            freeformPoints = contourPts,
                        ),
                    )
                )
            }
        }

        // Sugerencia de zona oscura
        suggestions.add(
            SceneSuggestion(
                kind = SuggestionKind.DARK_ZONE,
                title = "Zona oscura",
                description = "Ubicado en la zona más limpia y oscura para máximo contraste",
                score = (0.78f + darkQuality * 0.15f).coerceIn(0.5f, 0.94f),
                layer = SpectrumLayer(
                    common = LayerCommon(
                        name = "Zona oscura",
                        transform = Transform(x = darkX, y = darkY),
                        blend = BlendMode.ADD,
                    ),
                    shape = SpectrumShape.LINE_H,
                    style = SpectrumStyle.BARS,
                    barCount = 64,
                    width = 0.78f,
                    height = 0.22f,
                    spacing = 0.35f,
                    mirror = if (darkY < 0.72f) MirrorMode.MIRROR else MirrorMode.NONE,
                    glow = 0.7f,
                    color = ColorConfig(ColorMode.BACKGROUND, accent1, accent2, accent3),
                ),
            )
        )

        // Sugerencia de horizonte si existe o en su defecto siguiendo los bordes dominantes
        if (horizonY != null) {
            suggestions.add(
                SceneSuggestion(
                    kind = SuggestionKind.HORIZON,
                    title = "Línea de horizonte",
                    description = "Onda horizontal alineada al horizonte detectado (${(horizonY * 100).toInt()}%)",
                    score = 0.88f,
                    layer = SpectrumLayer(
                        common = LayerCommon(
                            name = "Horizonte",
                            transform = Transform(x = 0.5f, y = horizonY),
                            blend = BlendMode.SCREEN,
                        ),
                        shape = SpectrumShape.LINE_H,
                        style = SpectrumStyle.FILLED,
                        barCount = 80,
                        width = 1.0f,
                        height = 0.16f,
                        mirror = MirrorMode.SYMMETRIC,
                        glow = 0.8f,
                        color = ColorConfig(ColorMode.BACKGROUND, accent1, accent2, accent3, alongHeight = true),
                    ),
                )
            )
        } else if (!hasSubject) {
            val edgeContour = extractDominantEdgeRidge(edge, w, h)
            if (edgeContour.size >= 12) {
                suggestions.add(
                    SceneSuggestion(
                        kind = SuggestionKind.CONTOUR,
                        title = "Siguiendo contornos",
                        description = "Curva adaptada a los bordes principales de la imagen",
                        score = 0.74f,
                        layer = SpectrumLayer(
                            common = LayerCommon(
                                name = "Contornos",
                                transform = Transform(0.5f, 0.5f),
                                blend = BlendMode.SCREEN,
                            ),
                            shape = SpectrumShape.FREEFORM,
                            style = SpectrumStyle.LINE,
                            barCount = 72,
                            height = 0.10f,
                            thickness = 0.007f,
                            glow = 0.8f,
                            color = ColorConfig(ColorMode.BACKGROUND, accent1, accent2, accent3),
                            freeformPoints = edgeContour,
                        ),
                    )
                )
            }
        }

        suggestions.sortByDescending { it.score }

        return SmartAnalysisResult(
            palette = palette,
            maskFrames = maskFrames,
            hasSubject = hasSubject,
            subjectCoverage = subjectCoverage,
            horizonY = horizonY,
            darkZone = darkX to darkY,
            suggestions = suggestions,
        )
    }

    /** Encuentra la ventana (aprox 40% × 20%) con menor puntuación de luminancia/borde. */
    private fun findBestWindow(cost: FloatArray, w: Int, h: Int): Triple<Float, Float, Float> {
        val sat = DoubleArray((w + 1) * (h + 1))
        for (y in 0 until h) {
            var rowSum = 0.0
            for (x in 0 until w) {
                rowSum += cost[y * w + x]
                sat[(y + 1) * (w + 1) + (x + 1)] = sat[y * (w + 1) + (x + 1)] + rowSum
            }
        }
        val winW = max(4, (w * 0.48f).toInt())
        val winH = max(4, (h * 0.20f).toInt())
        val area = (winW * winH).toDouble()
        var bestAvg = Double.MAX_VALUE
        var bestCx = 0.5f
        var bestCy = 0.8f
        val marginX = max(1, (w * 0.08f).toInt())
        val marginY = max(1, (h * 0.08f).toInt())
        for (y in marginY..max(marginY, h - winH - marginY)) {
            for (x in marginX..max(marginX, w - winW - marginX)) {
                val sum = sat[(y + winH) * (w + 1) + (x + winW)] -
                    sat[y * (w + 1) + (x + winW)] -
                    sat[(y + winH) * (w + 1) + x] +
                    sat[y * (w + 1) + x]
                val avg = sum / area
                if (avg < bestAvg) {
                    bestAvg = avg
                    bestCx = (x + winW * 0.5f) / w
                    bestCy = (y + winH * 0.5f) / h
                }
            }
        }
        val quality = (1.0 - bestAvg.coerceIn(0.0, 1.0)).toFloat()
        return Triple(bestCx.coerceIn(0.2f, 0.8f), bestCy.coerceIn(0.15f, 0.86f), quality)
    }

    /** Extrae contorno superior de la máscara de sujeto (pares x,y en 0..1). */
    private fun extractSubjectContour(mask: ByteArray, w: Int, h: Int, maxPoints: Int): List<Float> {
        val pts = ArrayList<Float>(maxPoints * 2)
        val step = max(1, w / maxPoints)
        for (x in 0 until w step step) {
            for (y in 2 until h - 2) {
                if ((mask[y * w + x].toInt() and 0xFF) >= 128) {
                    pts.add(x.toFloat() / w)
                    pts.add(y.toFloat() / h)
                    break
                }
            }
        }
        return pts
    }

    /** Extrae la cresta de bordes más fuerte columna a columna. */
    private fun extractDominantEdgeRidge(edge: FloatArray, w: Int, h: Int): List<Float> {
        val pts = ArrayList<Float>(48)
        val step = max(1, w / 24)
        var prevY = h * 0.5f
        for (x in 2 until w - 2 step step) {
            var bestY = prevY.toInt()
            var bestVal = 0f
            for (y in (h * 0.15f).toInt() until (h * 0.85f).toInt()) {
                val e = edge[y * w + x]
                // Ligera continuidad con el punto anterior
                val score = e - abs(y - prevY) / h * 0.15f
                if (score > bestVal) {
                    bestVal = score
                    bestY = y
                }
            }
            prevY = prevY * 0.4f + bestY * 0.6f
            pts.add(x.toFloat() / w)
            pts.add((prevY / h).coerceIn(0.1f, 0.9f))
        }
        return pts
    }

    /** Cuantización en cubo RGB 6×6×6 priorizando colores vibrantes y con presencia. */
    fun extractPalette(argb: IntArray): IntArray {
        val bins = 216
        val counts = FloatArray(bins)
        val sumR = DoubleArray(bins)
        val sumG = DoubleArray(bins)
        val sumB = DoubleArray(bins)

        for (c in argb) {
            val r = (c ushr 16) and 0xFF
            val g = (c ushr 8) and 0xFF
            val b = c and 0xFF
            val mx = max(r, max(g, b))
            val mn = min(r, min(g, b))
            val sat = if (mx > 0) (mx - mn).toFloat() / mx else 0f
            val luma = (0.299f * r + 0.587f * g + 0.114f * b) / 255f
            // Descartar casi-negros y casi-blancos salvo si la imagen entera es así
            val weight = (0.25f + sat * 2.2f) * (if (luma in 0.12f..0.92f) 1.0f else 0.25f)

            val bi = ((r * 6 / 256) * 36) + ((g * 6 / 256) * 6) + (b * 6 / 256)
            counts[bi] += weight
            sumR[bi] += r * weight.toDouble()
            sumG[bi] += g * weight.toDouble()
            sumB[bi] += b * weight.toDouble()
        }

        val order = (0 until bins).filter { counts[it] > 0f }.sortedByDescending { counts[it] }
        val chosen = ArrayList<Int>(3)
        for (bi in order) {
            val w = counts[bi]
            val r = (sumR[bi] / w).toInt().coerceIn(0, 255)
            val g = (sumG[bi] / w).toInt().coerceIn(0, 255)
            val b = (sumB[bi] / w).toInt().coerceIn(0, 255)
            val col = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            val tooClose = chosen.any { prev ->
                val pr = (prev ushr 16) and 0xFF; val pg = (prev ushr 8) and 0xFF; val pb = prev and 0xFF
                sqrt(((r - pr) * (r - pr) + (g - pg) * (g - pg) + (b - pb) * (b - pb)).toDouble()) < 55.0
            }
            if (!tooClose) chosen.add(col)
            if (chosen.size == 3) break
        }
        if (chosen.isEmpty()) chosen.add(0xFF00E5FF.toInt())
        while (chosen.size < 3) chosen.add(chosen.last())
        return chosen.toIntArray()
    }
}
