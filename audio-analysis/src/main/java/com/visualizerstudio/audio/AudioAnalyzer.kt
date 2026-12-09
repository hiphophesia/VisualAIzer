package com.visualizerstudio.audio

import android.content.Context
import android.net.Uri
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

/**
 * Punto de entrada del módulo: decodifica y analiza una pista completa con caché
 * en memoria (la usan tanto la UI como el servicio de exportación).
 */
object AudioAnalyzer {

    private val cache = ConcurrentHashMap<String, AudioAnalysis>()

    fun cached(uri: String, fftSize: Int): AudioAnalysis? = cache["$uri#$fftSize"]

    /**
     * Analiza la pista completa (se analiza entera para que recortar no obligue a re-analizar).
     * Bloqueante. [onProgress] recibe 0..1.
     */
    fun analyze(
        context: Context,
        uri: String,
        fftSize: Int = 2048,
        isCancelled: () -> Boolean = { false },
        onProgress: (Float) -> Unit = {},
    ): AudioAnalysis {
        cache["$uri#$fftSize"]?.let { return it }
        var analyzer: StreamingAnalyzer? = null
        var durationUs = 1L
        var mono = FloatArray(0)
        var lastReport = 0L
        AudioDecoder.decode(
            context, Uri.parse(uri), isCancelled = isCancelled,
            onInfo = { durationUs = it.durationUs.coerceAtLeast(1) },
        ) { pcm, frames, channels, sampleRate, ptsUs ->
            val a = analyzer ?: StreamingAnalyzer(sampleRate, fftSize).also { analyzer = it }
            if (mono.size < frames) mono = FloatArray(frames)
            // Mezcla a mono.
            if (channels == 1) System.arraycopy(pcm, 0, mono, 0, frames)
            else for (f in 0 until frames) {
                var s = 0f
                for (c in 0 until channels) s += pcm[f * channels + c]
                mono[f] = s / channels
            }
            a.push(mono, 0, frames)
            if (ptsUs - lastReport > 250_000) { lastReport = ptsUs; onProgress((ptsUs.toFloat() / durationUs).coerceIn(0f, 1f)) }
        }
        if (isCancelled()) throw InterruptedException("Análisis cancelado")
        val result = (analyzer ?: error("No se pudo decodificar el audio")).finish()
        onProgress(1f)
        cache["$uri#$fftSize"] = result
        return result
    }

    /**
     * Análisis de una señal sintética (bombo a 120 BPM, hi-hats y acordes) para que
     * la vista previa se mueva aunque todavía no se haya cargado audio.
     */
    val demo: AudioAnalysis by lazy { analyzeSamples(DemoSignal.generate(44100, 16.0), 44100) }

    /**
     * Analiza las muestras PCM mono dadas y devuelve el análisis completo.
     * @throws IllegalArgumentException si los parámetros no son válidos: se
     * exige `sampleRate > 0` y `fftSize` potencia de 2 (>= 2); la validación
     * vive en el constructor de [StreamingAnalyzer] (H-08/T12), así que los
     * valores por defecto (44100 Hz, fftSize 2048, hop 512, bandCount 128)
     * siguen funcionando igual que antes.
     */
    fun analyzeSamples(samples: FloatArray, sampleRate: Int, fftSize: Int = 2048): AudioAnalysis =
        StreamingAnalyzer(sampleRate, fftSize).apply { push(samples) }.finish()
}

/** Generador de una señal musical sencilla para pruebas y demo. */
object DemoSignal {
    fun generate(sampleRate: Int, seconds: Double, bpm: Double = 120.0): FloatArray {
        val n = (sampleRate * seconds).toInt()
        val out = FloatArray(n)
        val beat = 60.0 / bpm
        var seed = 12345L
        fun noise(): Float { seed = seed * 6364136223846793005L + 1442695040888963407L; return ((seed ushr 33).toInt() / 2147483648f) * 2f - 1f }
        val chords = arrayOf(doubleArrayOf(220.0, 277.2, 329.6), doubleArrayOf(196.0, 246.9, 293.7),
            doubleArrayOf(174.6, 220.0, 261.6), doubleArrayOf(196.0, 246.9, 311.1))
        var kickPhase = 0.0
        for (i in 0 until n) {
            val t = i.toDouble() / sampleRate
            val tb = t % beat
            // Bombo: barrido de 120→45 Hz con caída exponencial.
            val f = 45.0 + 75.0 * exp(-tb * 30)
            kickPhase += 2 * PI * f / sampleRate
            var s = 0.9 * sin(kickPhase) * exp(-tb * 8)
            // Hi-hat en las corcheas a contratiempo.
            val th = (t + beat / 2) % (beat / 2)
            if ((t / (beat / 2)).toInt() % 2 == 1) s += 0.15 * noise() * exp(-th * 60)
            // Acordes que cambian cada compás.
            val chord = chords[((t / (beat * 4)).toInt()) % chords.size]
            val lfo = 0.5 + 0.5 * sin(2 * PI * 0.25 * t)
            for (fr in chord) s += 0.06 * lfo * sin(2 * PI * fr * t) + 0.02 * sin(2 * PI * fr * 4 * t)
            out[i] = s.toFloat().coerceIn(-1f, 1f)
        }
        return out
    }
}
