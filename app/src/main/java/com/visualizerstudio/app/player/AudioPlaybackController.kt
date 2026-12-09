package com.visualizerstudio.app.player

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaPlayer
import android.net.Uri
import com.visualizerstudio.audio.DemoSignal
import kotlin.math.roundToInt

/**
 * Controla la reproducción de audio en la vista previa y expone el tiempo
 * actual dentro de la pista (respetando el tramo recortado [trimStartMs, trimEndMs]).
 * Si todavía no hay archivo de audio cargado, reproduce suavemente o avanza el
 * reloj sobre la señal demo para que la UI y los espectros respondan en vivo.
 */
class AudioPlaybackController(private val context: Context) {

    private var player: MediaPlayer? = null
    private var loadedUri: String? = null

    private var trimStartMs = 0L
    private var trimEndMs = -1L
    private var trackDurationMs = 16_000L

    @Volatile var isPlaying: Boolean = true
        private set
    @Volatile var demoAudioEnabled: Boolean = false
        private set

    // Reloj de respaldo cuando no hay MediaPlayer (pista demo)
    private var demoTrack: AudioTrack? = null
    private var demoAnchorNano = System.nanoTime()
    private var demoBaseMs = 0L

    fun loadUri(uriStr: String?) {
        if (uriStr == loadedUri) return
        setDemoAudioEnabled(false)
        releasePlayer()
        loadedUri = uriStr
        if (uriStr.isNullOrBlank()) {
            trackDurationMs = 16_000L
            demoBaseMs = 0L
            demoAnchorNano = System.nanoTime()
            return
        }
        try {
            val mp = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                setDataSource(context, Uri.parse(uriStr))
                isLooping = true
                prepare()
            }
            player = mp
            trackDurationMs = mp.duration.toLong().coerceAtLeast(1000L)
            val start = trimStartMs.coerceIn(0L, trackDurationMs - 100L)
            mp.seekTo(start.toInt())
            if (isPlaying) mp.start()
        } catch (_: Exception) {
            releasePlayer()
        }
    }

    fun updateTrim(startMs: Long, endMs: Long, totalDurationMs: Long) {
        trackDurationMs = totalDurationMs.coerceAtLeast(1000L)
        trimStartMs = startMs.coerceIn(0L, (trackDurationMs - 200L).coerceAtLeast(0L))
        trimEndMs = if (endMs <= 0L || endMs > trackDurationMs) trackDurationMs else endMs.coerceAtLeast(trimStartMs + 200L)
        val cur = currentPositionMs()
        if (cur < trimStartMs || cur >= effectiveEndMs()) {
            seekToMs(trimStartMs)
        }
    }

    fun effectiveEndMs(): Long =
        if (trimEndMs <= 0L || trimEndMs > trackDurationMs) trackDurationMs else trimEndMs

    fun setPlaying(play: Boolean) {
        if (isPlaying == play) return
        if (play) {
            demoAnchorNano = System.nanoTime()
            isPlaying = true
            player?.let { if (!it.isPlaying) it.start() }
        } else {
            demoBaseMs = currentPositionMs()
            isPlaying = false
            player?.let { if (it.isPlaying) it.pause() }
        }
    }

    fun togglePlay() = setPlaying(!isPlaying)

    fun seekToMs(ms: Long) {
        val clamped = ms.coerceIn(trimStartMs, effectiveEndMs())
        demoBaseMs = clamped
        demoAnchorNano = System.nanoTime()
        try {
            player?.seekTo(clamped.toInt())
        } catch (_: Exception) {}
    }

    /** Tiempo actual de audio en segundos (incluye trimStart). */
    fun currentTimeSec(): Double {
        return currentPositionMs() / 1000.0
    }

    fun currentPositionMs(): Long {
        val mp = player
        val end = effectiveEndMs()
        val span = (end - trimStartMs).coerceAtLeast(200L)
        if (mp != null) {
            return try {
                var pos = mp.currentPosition.toLong()
                if (pos >= end || pos < trimStartMs) {
                    pos = trimStartMs
                    mp.seekTo(pos.toInt())
                }
                pos
            } catch (_: Exception) {
                trimStartMs
            }
        }
        val raw = if (isPlaying) {
            val elapsed = (System.nanoTime() - demoAnchorNano) / 1_000_000L
            demoBaseMs + elapsed
        } else {
            demoBaseMs
        }
        val rel = ((raw - trimStartMs) % span + span) % span
        return trimStartMs + rel
    }

    /** Activa/desactiva sonido demo sintético opcional. */
    fun setDemoAudioEnabled(enabled: Boolean) {
        demoAudioEnabled = enabled
        if (!enabled) {
            demoTrack?.stop()
            demoTrack?.release()
            demoTrack = null
            return
        }
        if (demoTrack != null || player != null) return
        try {
            val sr = 22050
            val floats = DemoSignal.generate(sr, 4.0)
            val shorts = ShortArray(floats.size) { (floats[it] * 16000f).roundToInt().toShort() }
            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sr)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(shorts.size * 2)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build()
            track.write(shorts, 0, shorts.size)
            track.setLoopPoints(0, shorts.size, -1)
            track.play()
            demoTrack = track
        } catch (_: Exception) {}
    }

    private fun releasePlayer() {
        try { player?.stop() } catch (_: Exception) {}
        try { player?.release() } catch (_: Exception) {}
        player = null
    }

    fun release() {
        releasePlayer()
        try { demoTrack?.stop(); demoTrack?.release() } catch (_: Exception) {}
        demoTrack = null
    }
}
