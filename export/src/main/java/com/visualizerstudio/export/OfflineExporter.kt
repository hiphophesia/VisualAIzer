package com.visualizerstudio.export

import android.content.ContentValues
import android.content.Context
import android.graphics.BitmapFactory
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import com.visualizerstudio.audio.AudioAnalysis
import com.visualizerstudio.audio.AudioAnalyzer
import com.visualizerstudio.audio.AudioDecoder
import com.visualizerstudio.audio.DemoSignal
import com.visualizerstudio.layers.VisualizerScene
import com.visualizerstudio.model.BackgroundType
import com.visualizerstudio.model.Project
import com.visualizerstudio.render.EglCore
import com.visualizerstudio.render.SceneAux
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.roundToLong

data class ExportProgress(
    val running: Boolean = false,
    val progress: Float = 0f,
    val currentFrame: Int = 0,
    val totalFrames: Int = 0,
    val statusText: String = "",
    val outputUri: String? = null,
    val error: String? = null,
    val width: Int = 0,
    val height: Int = 0,
)

/**
 * Límite de muestras retenidas en [MuxerCoordinator] antes de que el muxer
 * arranque (T50/A2). El audio registra su pista en los primeros frames en el
 * caso normal, así que 256 muestras de vídeo (~8,5 s a 30 fps, ~4,3 s a 60 fps)
 * es un margen amplio; superarlo significa que el audio va muy retrasado o ha
 * fallado, y seguir reteniendo crecería sin cota hasta OOM en vídeos largos.
 * El límite de bytes (32 MiB) cubre además el caso de muestras grandes
 * (4K / bitrate alto). Al superarse cualquiera de los dos, [writeSample] falla
 * explícitamente en vez de seguir acumulando.
 */
internal const val MAX_PENDING_SAMPLES = 256
internal const val MAX_PENDING_BYTES = 32L * 1024L * 1024L // 32 MiB

/**
 * Tiempo máximo total (wall-clock) de un drenaje EOS, en vídeo y en audio,
 * incluida la ruta del audio demo (T51/A3). 15 s es el tope pedido; un encoder
 * sano emite EOS mucho antes. Superarlo aborta la exportación con error en
 * vez de dejar el servicio colgado.
 */
internal const val EOS_DRAIN_TIMEOUT_MS = 15_000L

/**
 * Contabilidad pura (sin Android) del buffer de muestras pendientes del
 * muxer. Sin sincronización propia: debe usarse bajo el lock de
 * [MuxerCoordinator] (o desde un solo hilo). [checkAndAdd] lanza
 * [IllegalStateException] antes de reservar la copia, para que el fallo por
 * límite no reserve a su vez memoria.
 */
internal class PendingSampleBuffer(
    private val maxSamples: Int = MAX_PENDING_SAMPLES,
    private val maxBytes: Long = MAX_PENDING_BYTES,
) {
    var sampleCount: Int = 0
        private set
    var totalBytes: Long = 0L
        private set

    fun checkAndAdd(sizeBytes: Int) {
        require(sizeBytes >= 0) { "Tamaño de muestra negativo: $sizeBytes" }
        if (sampleCount + 1 > maxSamples) {
            throw IllegalStateException(
                "Muxer sin arrancar con $sampleCount muestras pendientes " +
                    "(límite $maxSamples): la pista de audio no llegó a registrarse; " +
                    "abortando para no crecer sin cota en memoria (T50/A2)"
            )
        }
        if (totalBytes + sizeBytes > maxBytes) {
            throw IllegalStateException(
                "Muxer sin arrancar con $totalBytes bytes pendientes " +
                    "(límite $maxBytes bytes): la pista de audio no llegó a registrarse; " +
                    "abortando para no crecer sin cota en memoria (T50/A2)"
            )
        }
        sampleCount++
        totalBytes += sizeBytes
    }

    fun clear() {
        sampleCount = 0
        totalBytes = 0L
    }
}

/**
 * Plazo wall-clock para un drenaje EOS (T51/A3), medido con un reloj
 * monótono ([SystemClock.elapsedRealtime]), nunca contando reintentos: el
 * número de reintentos no acota el tiempo si cada `dequeueOutputBuffer`
 * espera. El reloj es inyectable para poder probar el plazo en JVM puro.
 */
internal class DrainDeadline(
    private val timeoutMs: Long = EOS_DRAIN_TIMEOUT_MS,
    private val nowMs: () -> Long = { SystemClock.elapsedRealtime() },
) {
    private val deadlineMs: Long = nowMs() + timeoutMs

    fun isExpired(): Boolean = nowMs() >= deadlineMs

    fun remainingMs(): Long = (deadlineMs - nowMs()).coerceAtLeast(0L)
}

/**
 * Coordinador thread-safe de [MediaMuxer]: espera a que todas las pistas activas
 * hayan recibido `INFO_OUTPUT_FORMAT_CHANGED` antes de arrancar el muxer,
 * reteniendo en memoria cualquier paquete temprano.
 *
 * Es `internal` (no `private`) para que los tests unitarios puedan referirse
 * a sus límites ([MAX_PENDING_SAMPLES]/[MAX_PENDING_BYTES]) y a la política
 * de pendientes ([PendingSampleBuffer]); instanciarlo sigue exigiendo un
 * [MediaMuxer] real, así que eso solo se puede probar instrumentado.
 */
internal class MuxerCoordinator(outputPath: String, private val expectedTracks: Int) {
    private val muxer = MediaMuxer(outputPath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    private val lock = Object()
    private var started = false
    private var released = false
    private var addedTracks = 0
    private val pending = ArrayList<Triple<Int, ByteBuffer, MediaCodec.BufferInfo>>()
    private val pendingBuffer = PendingSampleBuffer()
    private val trackIds = HashMap<String, Int>()
    private val startLatch = CountDownLatch(1)

    /** Número de muestras retenidas pendientes de arrancar el muxer. */
    val pendingSampleCount: Int
        get() = synchronized(lock) { pendingBuffer.sampleCount }

    /** Bytes retenidos pendientes de arrancar el muxer. */
    val pendingBytes: Long
        get() = synchronized(lock) { pendingBuffer.totalBytes }

    /** `true` solo si `muxer.start()` llegó a ejecutarse con éxito. */
    val isStarted: Boolean
        get() = synchronized(lock) { started }

    fun registerTrack(key: String, format: MediaFormat): Int {
        synchronized(lock) {
            val id = muxer.addTrack(format)
            trackIds[key] = id
            addedTracks++
            if (addedTracks >= expectedTracks && !started) {
                muxer.start()
                started = true
                try {
                    for ((tid, buf, info) in pending) {
                        muxer.writeSampleData(tid, buf, info)
                    }
                } finally {
                    pending.clear()
                    pendingBuffer.clear()
                    startLatch.countDown()
                }
            }
            return id
        }
    }

    fun writeSample(trackId: Int, data: ByteBuffer, info: MediaCodec.BufferInfo) {
        if (info.size <= 0 || (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) return
        synchronized(lock) {
            val copyInfo = MediaCodec.BufferInfo().apply {
                set(0, info.size, info.presentationTimeUs, info.flags)
            }
            if (!started) {
                // A2: comprobar el límite ANTES de reservar la copia; si el
                // audio no llega, fallar explícitamente en vez de acumular.
                pendingBuffer.checkAndAdd(info.size)
                val copy = ByteBuffer.allocateDirect(info.size)
                data.position(info.offset)
                data.limit(info.offset + info.size)
                copy.put(data)
                copy.flip()
                pending.add(Triple(trackId, copy, copyInfo))
            } else {
                data.position(info.offset)
                data.limit(info.offset + info.size)
                muxer.writeSampleData(trackId, data, copyInfo)
            }
        }
    }

    fun awaitStarted(timeoutMs: Long = 10_000L): Boolean =
        startLatch.await(timeoutMs, TimeUnit.MILLISECONDS)

    /**
     * Libera el muxer. Nunca llama a `stop()` si el muxer no llegó a
     * arrancar (A1: `stop()` sobre un muxer no arrancado lanza
     * `IllegalStateException`); en ese caso solo hace `release()`.
     * Es idempotente. Los errores de limpieza se tragan a propósito, por lo
     * que esta función NUNCA debe usarse como señal de éxito: quien exporta
     * debe validar [awaitStarted] (o [isStarted]) ANTES de llamar aquí, y
     * propagar el fallo si el muxer no arrancó.
     */
    fun finishAndRelease() {
        synchronized(lock) {
            if (released) return
            released = true
            try {
                if (started) muxer.stop()
            } catch (_: Exception) {}
            try {
                muxer.release()
            } catch (_: Exception) {}
        }
    }
}

/**
 * Exportador OFFLINE frame a frame:
 * 1. Usa un contexto EGL + Surface del encoder MediaCodec (H.264 / HEVC).
 * 2. Ejecuta exactamente el mismo [VisualizerScene] que la vista previa.
 * 3. Decodifica el tramo de audio recortado y lo codifica a AAC en paralelo.
 * 4. Muxa vídeo + audio a MP4 y guarda en MediaStore (galería).
 */
object OfflineExporter {
    private const val TAG = "VS-Exporter"

    fun export(
        context: Context,
        project: Project,
        analysis: AudioAnalysis,
        aux: SceneAux,
        isCancelled: () -> Boolean,
        onProgress: (ExportProgress) -> Unit,
    ): Uri {
        val (outW, outH) = CodecCapabilities.resolveExportSize(project.format, project.export)
        val fps = project.export.fps.coerceIn(24, 60)

        val audioDurationMs = analysis.durationMs.coerceAtLeast(1000L)
        val startMs = project.audio.trimStartMs.coerceIn(0L, audioDurationMs - 200L)
        val endMs = if (project.audio.trimEndMs <= 0L || project.audio.trimEndMs > audioDurationMs) {
            audioDurationMs
        } else {
            project.audio.trimEndMs.coerceAtLeast(startMs + 200L)
        }
        val durationSec = (endMs - startMs) / 1000.0
        val totalFrames = (durationSec * fps).roundToLong().toInt().coerceAtLeast(1)

        val tmpFile = File(context.cacheDir, "export_${System.currentTimeMillis()}.mp4")
        if (tmpFile.exists()) tmpFile.delete()

        val muxer = MuxerCoordinator(tmpFile.absolutePath, expectedTracks = 2)

        onProgress(ExportProgress(running = true, progress = 0f, currentFrame = 0, totalFrames = totalFrames,
            statusText = "Preparando encoder ${outW}×${outH} @ ${fps}fps…", width = outW, height = outH))

        var audioError: Throwable? = null
        val audioThread = Thread({
            try {
                encodeAudioTrack(context, project, startMs * 1000L, endMs * 1000L, muxer, isCancelled)
            } catch (t: Throwable) {
                audioError = t
                Log.e(TAG, "Error codificando audio", t)
            }
        }, "VS-AudioExport").apply { start() }

        var egl: EglCore? = null
        var eglSurface: android.opengl.EGLSurface? = null
        var videoEncoder: MediaCodec? = null
        var scene: VisualizerScene? = null
        var videoBg: OfflineVideoDecoder? = null

        try {
            val videoFmt = CodecCapabilities.buildVideoFormat(
                project.export.codec, outW, outH, fps, project.export.quality
            )
            videoEncoder = MediaCodec.createEncoderByType(project.export.codec.mime)
            videoEncoder.configure(videoFmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            val inputSurface = videoEncoder.createInputSurface()
            videoEncoder.start()

            egl = EglCore()
            eglSurface = egl.createWindowSurface(inputSurface)
            egl.makeCurrent(eglSurface)

            scene = VisualizerScene(context)

            // Cargar fondo (imagen o vídeo offline) dentro del hilo GL
            if (project.background.type == BackgroundType.IMAGE && !project.background.uri.isNullOrBlank()) {
                context.contentResolver.openInputStream(Uri.parse(project.background.uri))?.use { stream ->
                    BitmapFactory.decodeStream(stream)?.let { bmp ->
                        scene.setBackgroundImage(bmp)
                        bmp.recycle()
                    }
                }
            } else if (project.background.type == BackgroundType.VIDEO && !project.background.uri.isNullOrBlank()) {
                videoBg = OfflineVideoDecoder(context, Uri.parse(project.background.uri))
            }

            val vInfo = MediaCodec.BufferInfo()
            var videoTrackId = -1

            fun drainVideoEncoder(endOfStream: Boolean) {
                if (endOfStream) videoEncoder!!.signalEndOfInputStream()
                // A3: plazo wall-clock total (15 s), no conteo de reintentos.
                // Nota: el timeout de dequeueOutputBuffer está en microsegundos,
                // así que 10_000 son solo 10 ms por llamada; lo que acota el
                // tiempo total es el deadline, no el número de reintentos.
                val eosDeadline = if (endOfStream) DrainDeadline(EOS_DRAIN_TIMEOUT_MS) else null
                while (true) {
                    val idx = videoEncoder!!.dequeueOutputBuffer(vInfo, if (endOfStream) 10_000 else 0)
                    if (idx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                        if (!endOfStream) break
                        if (eosDeadline!!.isExpired()) {
                            throw IllegalStateException(
                                "Tiempo agotado (${EOS_DRAIN_TIMEOUT_MS}ms) esperando el fin " +
                                    "de stream del encoder de vídeo; el MP4 quedaría incompleto (A3)"
                            )
                        }
                    } else if (idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        videoTrackId = muxer.registerTrack("video", videoEncoder.outputFormat)
                    } else if (idx >= 0) {
                        val buf = videoEncoder.getOutputBuffer(idx)
                        if (buf != null && videoTrackId >= 0) {
                            muxer.writeSample(videoTrackId, buf, vInfo)
                        }
                        videoEncoder.releaseOutputBuffer(idx, false)
                        if ((vInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break
                    }
                }
            }

            val frameDurNs = 1_000_000_000L / fps
            val startSec = startMs / 1000.0

            for (frame in 0 until totalFrames) {
                if (isCancelled()) throw InterruptedException("Exportación cancelada")

                val relSec = frame.toDouble() / fps
                val audioTimeSec = startSec + relSec
                val relUs = (relSec * 1_000_000.0).toLong()

                videoBg?.seekOrAdvanceTo(relUs)

                scene.renderFrame(
                    project = project,
                    analysis = analysis,
                    aux = aux,
                    videoBg = videoBg,
                    outW = outW,
                    outH = outH,
                    timeSec = audioTimeSec,
                    targetFboId = 0,
                )

                egl.setPresentationTime(eglSurface, frame * frameDurNs)
                egl.swap(eglSurface)
                drainVideoEncoder(false)

                if (frame % 4 == 0 || frame == totalFrames - 1) {
                    val p = ((frame + 1).toFloat() / totalFrames).coerceIn(0f, 0.96f)
                    onProgress(
                        ExportProgress(
                            running = true,
                            progress = p,
                            currentFrame = frame + 1,
                            totalFrames = totalFrames,
                            statusText = "Renderizando ${frame + 1}/$totalFrames (${outW}×${outH})",
                            width = outW,
                            height = outH,
                        )
                    )
                }
            }

            while (audioThread.isAlive && !isCancelled()) {
                audioThread.join(250)
            }
            if (isCancelled()) throw InterruptedException("Exportación cancelada")
            audioError?.let { throw it }

            drainVideoEncoder(true)
            // A1: si el muxer nunca arrancó (p. ej. el audio falló antes de
            // registrar su pista), el tmp es un MP4 inválido/vacío: NO se
            // guarda en MediaStore ni se devuelve como éxito. Se borra el
            // temporal y se propaga el error; finishAndRelease() del finally
            // solo libera, sin ocultar este fallo.
            if (!muxer.awaitStarted(5_000)) {
                tmpFile.delete()
                throw IllegalStateException(
                    "La exportación no produjo un MP4 válido: el muxer nunca arrancó " +
                        "(falta al menos una pista; normalmente el audio no llegó a " +
                        "registrarse). Revisa el error de audio previo si lo hubo (A1)"
                )
            }
        } finally {
            try { videoBg?.release() } catch (_: Exception) {}
            try { scene?.release() } catch (_: Exception) {}
            try { if (eglSurface != null) egl?.releaseSurface(eglSurface) } catch (_: Exception) {}
            try { egl?.release() } catch (_: Exception) {}
            try { videoEncoder?.stop() } catch (_: Exception) {}
            try { videoEncoder?.release() } catch (_: Exception) {}
            try { audioThread.join(3_000) } catch (_: Exception) {}
            muxer.finishAndRelease()
        }

        if (isCancelled()) {
            tmpFile.delete()
            throw InterruptedException("Exportación cancelada")
        }

        onProgress(
            ExportProgress(
                running = true, progress = 0.98f, currentFrame = totalFrames, totalFrames = totalFrames,
                statusText = "Guardando en galería…", width = outW, height = outH,
            )
        )
        val savedUri = saveToMediaStore(context, tmpFile, project.name)
        tmpFile.delete()
        return savedUri
    }

    private fun encodeAudioTrack(
        context: Context,
        project: Project,
        startUs: Long,
        endUs: Long,
        muxer: MuxerCoordinator,
        isCancelled: () -> Boolean,
    ) {
        val audioUri = project.audio.uri
        if (audioUri.isNullOrBlank()) {
            // Sin archivo de audio: codificar el audio demo sintético para que el MP4 sea válido y sonoro
            encodeFloatMonoToAac(DemoSignal.generate(44100, (endUs - startUs) / 1_000_000.0), 44100, muxer, isCancelled)
            return
        }

        val info = AudioDecoder.probe(context, Uri.parse(audioUri))
        val targetSr = if (info.sampleRate > 48000) 48000 else info.sampleRate.coerceIn(8000, 48000)
        val ch = info.channels.coerceIn(1, 2)

        val encFmt = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, targetSr, ch).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 192_000)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 65536)
        }
        val aac = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        aac.configure(encFmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        aac.start()

        val outInfo = MediaCodec.BufferInfo()
        var trackId = -1
        var writtenFrames = 0L

        fun drainAac(eos: Boolean) {
            // A3: plazo wall-clock total (15 s); el timeout por llamada es
            // 5_000 µs = 5 ms, lo que acota es el deadline.
            val eosDeadline = if (eos) DrainDeadline(EOS_DRAIN_TIMEOUT_MS) else null
            while (true) {
                val idx = aac.dequeueOutputBuffer(outInfo, if (eos) 5_000 else 0)
                if (idx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                    if (!eos) break
                    if (eosDeadline!!.isExpired()) {
                        throw IllegalStateException(
                            "Tiempo agotado (${EOS_DRAIN_TIMEOUT_MS}ms) esperando el fin " +
                                "de stream del encoder AAC; el MP4 quedaría incompleto (A3)"
                        )
                    }
                } else if (idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    trackId = muxer.registerTrack("audio", aac.outputFormat)
                } else if (idx >= 0) {
                    val ob = aac.getOutputBuffer(idx)
                    if (ob != null && trackId >= 0) {
                        muxer.writeSample(trackId, ob, outInfo)
                    }
                    aac.releaseOutputBuffer(idx, false)
                    if ((outInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break
                }
            }
        }

        try {
            var resampledBuf = FloatArray(0)
            AudioDecoder.decode(context, Uri.parse(audioUri), startUs, endUs, isCancelled) { pcm, frames, decCh, decSr, _ ->
                val actualSrc = if (decSr == targetSr) pcm else {
                    val outFrames = ((frames.toLong() * targetSr) / decSr).toInt().coerceAtLeast(1)
                    val needed = outFrames * decCh
                    if (resampledBuf.size < needed) resampledBuf = FloatArray(needed)
                    for (f in 0 until outFrames) {
                        val pos = f.toDouble() * (frames - 1) / maxOf(1, outFrames - 1)
                        val f0 = pos.toInt().coerceIn(0, frames - 1)
                        val f1 = minOf(f0 + 1, frames - 1)
                        val frac = (pos - f0).toFloat()
                        for (c in 0 until decCh) {
                            resampledBuf[f * decCh + c] = pcm[f0 * decCh + c] * (1f - frac) + pcm[f1 * decCh + c] * frac
                        }
                    }
                    resampledBuf
                }
                val effFrames = if (decSr == targetSr) frames else ((frames.toLong() * targetSr) / decSr).toInt().coerceAtLeast(1)
                var posFrame = 0
                while (posFrame < effFrames && !isCancelled()) {
                    val inIdx = aac.dequeueInputBuffer(10_000)
                    if (inIdx >= 0) {
                        val ib = aac.getInputBuffer(inIdx)!!
                        ib.clear()
                        ib.order(ByteOrder.LITTLE_ENDIAN)
                        val maxFrames = ib.remaining() / (2 * ch)
                        val chunk = minOf(effFrames - posFrame, maxFrames)
                        for (f in 0 until chunk) {
                            val base = (posFrame + f) * decCh
                            for (c in 0 until ch) {
                                val sample = actualSrc[base + minOf(c, decCh - 1)].coerceIn(-1f, 1f)
                                ib.putShort((sample * 32767f).toInt().toShort())
                            }
                        }
                        val ptsUs = writtenFrames * 1_000_000L / targetSr
                        aac.queueInputBuffer(inIdx, 0, chunk * 2 * ch, ptsUs, 0)
                        writtenFrames += chunk
                        posFrame += chunk
                    }
                    drainAac(false)
                }
            }
            val eosIdx = aac.dequeueInputBuffer(10_000)
            if (eosIdx >= 0) {
                aac.queueInputBuffer(eosIdx, 0, 0, writtenFrames * 1_000_000L / targetSr, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            }
            drainAac(true)
        } finally {
            try { aac.stop() } catch (_: Exception) {}
            aac.release()
        }
    }

    private fun encodeFloatMonoToAac(
        samples: FloatArray,
        sr: Int,
        muxer: MuxerCoordinator,
        isCancelled: () -> Boolean,
    ) {
        val fmt = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sr, 1).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 128_000)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 32768)
        }
        val aac = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        aac.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        aac.start()
        val info = MediaCodec.BufferInfo()
        var trackId = -1

        fun drain(eos: Boolean) {
            // A3: esta ruta (audio demo) antes no tenía límite en EOS: si el
            // encoder nunca emitía EOS, el bucle era infinito. Mismo plazo
            // wall-clock total de 15 s que en vídeo y en AAC con audio real.
            val eosDeadline = if (eos) DrainDeadline(EOS_DRAIN_TIMEOUT_MS) else null
            while (true) {
                val idx = aac.dequeueOutputBuffer(info, if (eos) 5_000 else 0)
                if (idx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                    if (!eos) break
                    if (eosDeadline!!.isExpired()) {
                        throw IllegalStateException(
                            "Tiempo agotado (${EOS_DRAIN_TIMEOUT_MS}ms) esperando el fin " +
                                "de stream del encoder AAC (audio demo); el MP4 quedaría incompleto (A3)"
                        )
                    }
                }
                else if (idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) { trackId = muxer.registerTrack("audio", aac.outputFormat) }
                else if (idx >= 0) {
                    val ob = aac.getOutputBuffer(idx)
                    if (ob != null && trackId >= 0) muxer.writeSample(trackId, ob, info)
                    aac.releaseOutputBuffer(idx, false)
                    if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break
                }
            }
        }

        try {
            var pos = 0
            while (pos < samples.size && !isCancelled()) {
                val inIdx = aac.dequeueInputBuffer(10_000)
                if (inIdx >= 0) {
                    val ib = aac.getInputBuffer(inIdx)!!
                    ib.clear(); ib.order(ByteOrder.LITTLE_ENDIAN)
                    val chunk = minOf(samples.size - pos, ib.remaining() / 2)
                    for (i in 0 until chunk) ib.putShort((samples[pos + i].coerceIn(-1f, 1f) * 32767f).toInt().toShort())
                    aac.queueInputBuffer(inIdx, 0, chunk * 2, pos * 1_000_000L / sr, 0)
                    pos += chunk
                }
                drain(false)
            }
            val eosIdx = aac.dequeueInputBuffer(10_000)
            if (eosIdx >= 0) aac.queueInputBuffer(eosIdx, 0, 0, pos * 1_000_000L / sr, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            drain(true)
        } finally {
            try { aac.stop() } catch (_: Exception) {}
            aac.release()
        }
    }

    private fun saveToMediaStore(context: Context, file: File, projectName: String): Uri {
        val safeName = projectName.replace(Regex("[^A-Za-z0-9_-]"), "_").ifBlank { "Visualizer" }
        val fileName = "${safeName}_${System.currentTimeMillis()}.mp4"
        val resolver = context.contentResolver

        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, fileName)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            if (Build.VERSION.SDK_INT >= 29) {
                put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/VisualizerStudio")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            } else {
                val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES), "VisualizerStudio")
                dir.mkdirs()
                put(MediaStore.Video.Media.DATA, File(dir, fileName).absolutePath)
            }
        }

        val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            ?: error("No se pudo crear entrada en MediaStore")

        resolver.openOutputStream(uri)?.use { out ->
            file.inputStream().use { inp -> inp.copyTo(out) }
        } ?: error("No se pudo escribir el vídeo en MediaStore")

        if (Build.VERSION.SDK_INT >= 29) {
            values.clear()
            values.put(MediaStore.Video.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
        }
        return uri
    }
}
