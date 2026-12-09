package com.visualizerstudio.vision

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.segmentation.Segmentation
import com.google.mlkit.vision.segmentation.selfie.SelfieSegmenterOptions
import com.visualizerstudio.render.MaskFrame
import com.visualizerstudio.render.SceneAux
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import kotlin.coroutines.resume
import kotlin.math.roundToInt

/**
 * Analizador inteligente del fondo:
 * - Segmenta personas/sujetos usando ML Kit Selfie Segmentation (100% on-device).
 * - Extrae luminancia, bordes, saliencia, horizonte, zonas oscuras y paleta.
 * - Devuelve [SceneAux] (máscaras + paleta para shaders) y sugerencias de colocación.
 */
object SmartBackgroundAnalyzer {

    private const val GRID = 160

    private val segmenter by lazy {
        val opts = SelfieSegmenterOptions.Builder()
            .setDetectorMode(SelfieSegmenterOptions.SINGLE_IMAGE_MODE)
            .build()
        Segmentation.getClient(opts)
    }

    suspend fun analyzeImage(context: Context, bitmap: Bitmap): SmartAnalysisResult = withContext(Dispatchers.Default) {
        val scaled = scaleForAnalysis(bitmap)
        val w = scaled.width
        val h = scaled.height
        val pixels = IntArray(w * h)
        scaled.getPixels(pixels, 0, w, 0, 0, w, h)

        val maskBytes = segmentBitmap(scaled, w, h)
        if (scaled !== bitmap) scaled.recycle()

        val frames = if (maskBytes != null) listOf(MaskFrame(0.0, w, h, maskBytes)) else emptyList()
        SceneAnalysisCore.analyzeGrid(pixels, w, h, maskBytes, frames)
    }

    suspend fun analyzeVideo(context: Context, uri: Uri): SmartAnalysisResult = withContext(Dispatchers.IO) {
        val mmr = MediaMetadataRetriever()
        val masks = ArrayList<MaskFrame>()
        var firstPixels: IntArray? = null
        var firstW = GRID
        var firstH = GRID
        var firstMask: ByteArray? = null

        try {
            mmr.setDataSource(context, uri)
            val durMs = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 3000L
            // Muestrear hasta 12 frames repartidos en el vídeo para que la máscara siga al sujeto
            val sampleCount = (durMs / 750L).toInt().coerceIn(1, 12)
            for (i in 0 until sampleCount) {
                val timeUs = if (sampleCount == 1) 0L else (i * durMs * 1000L) / (sampleCount - 1)
                val frame = mmr.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC) ?: continue
                val scaled = scaleForAnalysis(frame)
                val w = scaled.width
                val h = scaled.height
                val mask = segmentBitmap(scaled, w, h)
                if (i == 0) {
                    firstW = w; firstH = h
                    firstPixels = IntArray(w * h)
                    scaled.getPixels(firstPixels, 0, w, 0, 0, w, h)
                    firstMask = mask
                }
                if (mask != null) {
                    masks.add(MaskFrame(timeUs / 1_000_000.0, w, h, mask))
                }
                if (scaled !== frame) scaled.recycle()
                frame.recycle()
            }
        } catch (_: Exception) {
        } finally {
            try { mmr.release() } catch (_: Exception) {}
        }

        val px = firstPixels ?: IntArray(GRID * GRID) { 0xFF101020.toInt() }
        SceneAnalysisCore.analyzeGrid(px, firstW, firstH, firstMask, masks)
    }

    fun toSceneAux(res: SmartAnalysisResult): SceneAux = SceneAux(masks = res.maskFrames, palette = res.palette)

    private fun scaleForAnalysis(src: Bitmap): Bitmap {
        val maxD = maxOf(src.width, src.height).coerceAtLeast(1)
        if (maxD <= 256) return src
        val s = 224f / maxD
        val w = (src.width * s).roundToInt().coerceAtLeast(32)
        val h = (src.height * s).roundToInt().coerceAtLeast(32)
        return Bitmap.createScaledBitmap(src, w, h, true)
    }

    private suspend fun segmentBitmap(bmp: Bitmap, targetW: Int, targetH: Int): ByteArray? =
        suspendCancellableCoroutine { cont ->
            try {
                val image = InputImage.fromBitmap(bmp, 0)
                segmenter.process(image)
                    .addOnSuccessListener { segMask ->
                        try {
                            val mw = segMask.width
                            val mh = segMask.height
                            val buf: ByteBuffer = segMask.buffer
                            buf.rewind()
                            val floats = FloatArray(mw * mh)
                            buf.asFloatBuffer().get(floats)

                            val out = ByteArray(targetW * targetH)
                            for (y in 0 until targetH) {
                                val sy = (y * mh / targetH).coerceIn(0, mh - 1)
                                for (x in 0 until targetW) {
                                    val sx = (x * mw / targetW).coerceIn(0, mw - 1)
                                    val conf = floats[sy * mw + sx].coerceIn(0f, 1f)
                                    out[y * targetW + x] = (conf * 255f).roundToInt().toByte()
                                }
                            }
                            if (cont.isActive) cont.resume(out)
                        } catch (_: Exception) {
                            if (cont.isActive) cont.resume(null)
                        }
                    }
                    .addOnFailureListener {
                        if (cont.isActive) cont.resume(null)
                    }
            } catch (_: Exception) {
                if (cont.isActive) cont.resume(null)
            }
        }
}
