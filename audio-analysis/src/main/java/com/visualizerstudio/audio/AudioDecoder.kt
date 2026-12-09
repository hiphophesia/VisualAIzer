package com.visualizerstudio.audio

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Build
import java.nio.ByteOrder

/**
 * Decodificador de audio genérico (mp3/wav/m4a/aac/flac/ogg…) con
 * MediaExtractor + MediaCodec. Entrega PCM float intercalado en bloques.
 */
object AudioDecoder {

    class Info(val sampleRate: Int, val channels: Int, val durationUs: Long, val mime: String)

    fun interface PcmSink {
        /** @param pcm muestras intercaladas (−1..1), [frames] por canal, [ptsUs] del primer frame. */
        fun onPcm(pcm: FloatArray, frames: Int, channels: Int, sampleRate: Int, ptsUs: Long)
    }

    /** Lee los metadatos sin decodificar. */
    fun probe(context: Context, uri: Uri): Info {
        val ex = MediaExtractor()
        try {
            ex.setDataSource(context, uri, null)
            val track = selectAudioTrack(ex) ?: error("El archivo no contiene pista de audio")
            val f = ex.getTrackFormat(track)
            return Info(
                f.getInteger(MediaFormat.KEY_SAMPLE_RATE),
                f.getInteger(MediaFormat.KEY_CHANNEL_COUNT),
                if (f.containsKey(MediaFormat.KEY_DURATION)) f.getLong(MediaFormat.KEY_DURATION) else 0L,
                f.getString(MediaFormat.KEY_MIME) ?: "",
            )
        } finally {
            ex.release()
        }
    }

    fun selectAudioTrack(ex: MediaExtractor): Int? {
        for (i in 0 until ex.trackCount) {
            if (ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) return i
        }
        return null
    }

    /**
     * Decodifica el tramo [startUs, endUs). Bloqueante: llamar desde un hilo de fondo.
     * @param isCancelled se consulta periódicamente para abortar.
     */
    fun decode(
        context: Context,
        uri: Uri,
        startUs: Long = 0L,
        endUs: Long = Long.MAX_VALUE,
        isCancelled: () -> Boolean = { false },
        onInfo: (Info) -> Unit = {},
        sink: PcmSink,
    ) {
        val ex = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            ex.setDataSource(context, uri, null)
            val track = selectAudioTrack(ex) ?: error("El archivo no contiene pista de audio")
            ex.selectTrack(track)
            val inFormat = ex.getTrackFormat(track)
            val mime = inFormat.getString(MediaFormat.KEY_MIME)!!
            var sampleRate = inFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = inFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            val durationUs = if (inFormat.containsKey(MediaFormat.KEY_DURATION)) inFormat.getLong(MediaFormat.KEY_DURATION) else 0L
            onInfo(Info(sampleRate, channels, durationUs, mime))
            if (startUs > 0) ex.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)

            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(inFormat, null, null, 0)
            codec.start()

            var floatPcm = false
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var scratch = FloatArray(0)

            while (!outputDone) {
                if (isCancelled()) return
                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(10_000)
                    if (inIdx >= 0) {
                        val buf = codec.getInputBuffer(inIdx)!!
                        val size = ex.readSampleData(buf, 0)
                        val pts = ex.sampleTime
                        if (size < 0 || pts >= endUs) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(inIdx, 0, size, pts, 0)
                            ex.advance()
                        }
                    }
                }
                val outIdx = codec.dequeueOutputBuffer(info, 10_000)
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val of = codec.outputFormat
                        sampleRate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        channels = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        floatPcm = Build.VERSION.SDK_INT >= 24 && of.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                            of.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                    }
                    outIdx >= 0 -> {
                        if (info.size > 0) {
                            val ob = codec.getOutputBuffer(outIdx)!!
                            ob.position(info.offset); ob.limit(info.offset + info.size)
                            ob.order(ByteOrder.nativeOrder())
                            val samples = if (floatPcm) info.size / 4 else info.size / 2
                            if (scratch.size < samples) scratch = FloatArray(samples)
                            if (floatPcm) {
                                ob.asFloatBuffer().get(scratch, 0, samples)
                            } else {
                                val sb = ob.asShortBuffer()
                                for (i in 0 until samples) scratch[i] = sb.get(i) / 32768f
                            }
                            var frames = samples / channels
                            var offsetFrames = 0
                            var pts = info.presentationTimeUs
                            // Recorte fino del inicio.
                            if (pts < startUs) {
                                val skip = ((startUs - pts) * sampleRate / 1_000_000L).toInt()
                                offsetFrames = skip.coerceAtMost(frames)
                                pts = startUs
                            }
                            // Recorte fino del final.
                            val maxFrames = if (endUs == Long.MAX_VALUE) Int.MAX_VALUE
                            else ((endUs - pts) * sampleRate / 1_000_000L).toInt().coerceAtLeast(0)
                            frames = minOf(frames - offsetFrames, maxFrames)
                            if (frames > 0) {
                                val out = if (offsetFrames == 0) scratch
                                else scratch.copyOfRange(offsetFrames * channels, (offsetFrames + frames) * channels)
                                sink.onPcm(out, frames, channels, sampleRate, pts)
                            }
                            if (endUs != Long.MAX_VALUE && pts + frames * 1_000_000L / sampleRate >= endUs) {
                                outputDone = true
                            }
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                    }
                }
            }
        } finally {
            try { codec?.stop() } catch (_: Exception) {}
            codec?.release()
            ex.release()
        }
    }
}
