package com.visualizerstudio.export

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import com.visualizerstudio.render.SurfaceTextureHolder
import com.visualizerstudio.render.VideoBackgroundSource

/**
 * Decodificador de vídeo frame a frame para la exportación offline.
 * Decodifica el vídeo de fondo hacia un [SurfaceTextureHolder] en el hilo GL,
 * avanzando en bucle cuando el vídeo es más corto que el audio.
 */
class OfflineVideoDecoder(
    private val context: Context,
    private val uri: Uri,
) : VideoBackgroundSource {

    private val cbThread = HandlerThread("VS-VideoDecCb").apply { start() }
    private val holder = SurfaceTextureHolder(handler = Handler(cbThread.looper))

    private val extractor = MediaExtractor()
    private var codec: MediaCodec? = null
    private var videoTrack = -1
    private var videoDurationUs = 1_000_000L
    private var rotationDeg = 0

    override val oesTexture: Int get() = holder.tex
    override var videoWidth: Int = 1280
        private set
    override var videoHeight: Int = 720
        private set
    private val rotatedMatrix = FloatArray(16)
    override val stMatrix: FloatArray get() {
        val m = holder.matrix
        if (rotationDeg == 0 || kotlin.math.abs(m[0]) < 0.5f) return m
        // Si SurfaceTexture no aplicó KEY_ROTATION, rotamos alrededor de (0.5, 0.5)
        android.opengl.Matrix.setIdentityM(rotatedMatrix, 0)
        android.opengl.Matrix.translateM(rotatedMatrix, 0, 0.5f, 0.5f, 0f)
        android.opengl.Matrix.rotateM(rotatedMatrix, 0, -rotationDeg.toFloat(), 0f, 0f, 1f)
        android.opengl.Matrix.translateM(rotatedMatrix, 0, -0.5f, -0.5f, 0f)
        val tmp = FloatArray(16)
        android.opengl.Matrix.multiplyMM(tmp, 0, m, 0, rotatedMatrix, 0)
        return tmp
    }
    override var currentTimeSec: Double = 0.0
        private set

    private var lastDecodedLoopUs = -1L
    private var loopOffsetUs = 0L
    private var inputEos = false
    private var outputEos = false
    private val info = MediaCodec.BufferInfo()

    init {
        extractor.setDataSource(context, uri, null)
        for (i in 0 until extractor.trackCount) {
            val f = extractor.getTrackFormat(i)
            val mime = f.getString(MediaFormat.KEY_MIME) ?: ""
            if (mime.startsWith("video/")) {
                videoTrack = i
                extractor.selectTrack(i)
                val rawW = f.getInteger(MediaFormat.KEY_WIDTH)
                val rawH = f.getInteger(MediaFormat.KEY_HEIGHT)
                rotationDeg = if (f.containsKey(MediaFormat.KEY_ROTATION)) f.getInteger(MediaFormat.KEY_ROTATION) else 0
                if (rotationDeg == 90 || rotationDeg == 270) {
                    videoWidth = rawH
                    videoHeight = rawW
                } else {
                    videoWidth = rawW
                    videoHeight = rawH
                }
                videoDurationUs = if (f.containsKey(MediaFormat.KEY_DURATION)) f.getLong(MediaFormat.KEY_DURATION).coerceAtLeast(100_000L) else 10_000_000L
                codec = MediaCodec.createDecoderByType(mime).apply {
                    configure(f, holder.surface, null, 0)
                    start()
                }
                break
            }
        }
        if (videoTrack < 0) error("El archivo de fondo no contiene pista de vídeo")
    }

    /**
     * Garantiza que en [holder] esté disponible el frame correspondiente a [targetAudioUs]
     * (en módulo [videoDurationUs] para loop continuo).
     */
    fun seekOrAdvanceTo(targetAudioUs: Long) {
        val c = codec ?: return
        val targetLoopUs = targetAudioUs % videoDurationUs
        currentTimeSec = targetLoopUs / 1_000_000.0

        // Si ya tenemos un frame lo bastante cercano, no decodificamos otro
        if (lastDecodedLoopUs >= 0L && kotlin.math.abs(targetLoopUs - lastDecodedLoopUs) < 12_000L) {
            return
        }

        // Si el target dio la vuelta (loop) respecto al último frame decodificado, rebobinar extractor/codec
        if (targetLoopUs < lastDecodedLoopUs) {
            extractor.seekTo(0L, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            c.flush()
            inputEos = false
            outputEos = false
            lastDecodedLoopUs = -1L
        }

        var safety = 0
        while (lastDecodedLoopUs < targetLoopUs && !outputEos && safety++ < 256) {
            if (!inputEos) {
                val inIdx = c.dequeueInputBuffer(10_000)
                if (inIdx >= 0) {
                    val buf = c.getInputBuffer(inIdx)!!
                    val sz = extractor.readSampleData(buf, 0)
                    val pts = extractor.sampleTime
                    if (sz < 0) {
                        c.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputEos = true
                    } else {
                        c.queueInputBuffer(inIdx, 0, sz, pts, 0)
                        extractor.advance()
                    }
                }
            }

            val outIdx = c.dequeueOutputBuffer(info, 10_000)
            if (outIdx >= 0) {
                val render = info.size > 0
                val pts = info.presentationTimeUs
                c.releaseOutputBuffer(outIdx, render)
                if (render) {
                    holder.awaitFrame(250)
                    lastDecodedLoopUs = pts
                }
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                    outputEos = true
                    if (lastDecodedLoopUs < targetLoopUs) {
                        // El archivo terminó justo antes del final: reiniciar para el siguiente ciclo
                        extractor.seekTo(0L, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                        c.flush()
                        inputEos = false
                        outputEos = false
                        lastDecodedLoopUs = 0L
                        break
                    }
                }
            }
        }
    }

    override fun updateTexture() {
        holder.updateIfAvailable()
    }

    fun release() {
        try { codec?.stop() } catch (_: Exception) {}
        codec?.release()
        extractor.release()
        holder.release()
        cbThread.quitSafely()
    }
}
