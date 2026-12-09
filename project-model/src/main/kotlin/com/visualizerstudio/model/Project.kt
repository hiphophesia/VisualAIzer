package com.visualizerstudio.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.util.UUID

fun newId(): String = UUID.randomUUID().toString().substring(0, 8)

/**
 * Proyecto completo. Es inmutable: la UI crea copias con `copy()` y el
 * renderer lee siempre la última instancia publicada (sin locks).
 *
 * Sistema de coordenadas usado por todo el modelo:
 *  - Posiciones (x, y) normalizadas al fotograma: (0,0) arriba-izquierda, (1,1) abajo-derecha.
 *  - Tamaños en "unidades": 1.0 = lado corto del fotograma. Así el layout se adapta
 *    automáticamente al cambiar de formato (9:16 ↔ 16:9 ...).
 */
@Serializable
data class Project(
    val version: Int = 1,
    val name: String = "Proyecto",
    val background: BackgroundConfig = BackgroundConfig(),
    val audio: AudioConfig = AudioConfig(),
    val format: FormatConfig = FormatConfig(),
    val layers: List<Layer> = emptyList(),
    val effects: EffectsConfig = EffectsConfig(),
    val export: ExportConfig = ExportConfig(),
) {
    /** Duración de salida en segundos (tramo de audio recortado); null si no se conoce. */
    fun outputDurationSec(audioDurationMs: Long?): Double? {
        val total = audioDurationMs ?: return null
        val end = if (audio.trimEndMs <= 0 || audio.trimEndMs > total) total else audio.trimEndMs
        return ((end - audio.trimStartMs).coerceAtLeast(100)) / 1000.0
    }

    fun layer(id: String?): Layer? = layers.firstOrNull { it.common.id == id }

    fun updateLayer(id: String, f: (Layer) -> Layer): Project =
        copy(layers = layers.map { if (it.common.id == id) f(it) else it })
}

@Serializable
data class BackgroundConfig(
    val type: BackgroundType = BackgroundType.NONE,
    val uri: String? = null,
    /** Color de fondo cuando no hay medio (ARGB). */
    val solidColor: Int = 0xFF0B0B14.toInt(),
    val zoom: Float = 1f,
    /** Desplazamiento -1..1 dentro del margen disponible tras el recorte "cover". */
    val panX: Float = 0f,
    val panY: Float = 0f,
    /** Zoom/paneo suave automático (Ken Burns). */
    val kenBurns: Boolean = false,
    val kenBurnsAmount: Float = 0.08f,
    val kenBurnsSpeed: Float = 0.05f,
    /** Pulso de escala con el beat (0..1). */
    val beatPulse: Float = 0f,
    /** Vibración con el beat (0..1). */
    val beatShake: Float = 0f,
    val pulseBand: FrequencyBand = FrequencyBand.BASS,
    /** Oscurecer el fondo para que resalten los espectros (0..1). */
    val dim: Float = 0f,
)

@Serializable
data class AudioConfig(
    val uri: String? = null,
    val displayName: String? = null,
    val trimStartMs: Long = 0,
    /** <= 0 significa "hasta el final". */
    val trimEndMs: Long = -1,
    /** Tamaño de la FFT de análisis (2048 o 4096). */
    val fftSize: Int = 2048,
)

@Serializable
data class FormatConfig(
    val aspect: AspectPreset = AspectPreset.R9_16,
    val customW: Int = 1080,
    val customH: Int = 1350,
) {
    /** Relación ancho/alto. */
    fun ratio(): Float = if (aspect == AspectPreset.CUSTOM) {
        customW.coerceAtLeast(1).toFloat() / customH.coerceAtLeast(1)
    } else aspect.w.toFloat() / aspect.h
}

@Serializable
data class ExportConfig(
    val resolution: ExportResolution = ExportResolution.P1080,
    val fps: Int = 30,
    val codec: VideoCodecType = VideoCodecType.H264,
    /** Multiplicador sobre el bitrate automático (calidad). */
    val quality: Float = 1f,
)

// ---------------------------------------------------------------------------
// Capas
// ---------------------------------------------------------------------------

@Serializable
data class Transform(
    val x: Float = 0.5f,
    val y: Float = 0.5f,
    val scale: Float = 1f,
    /** Grados, sentido horario. */
    val rotation: Float = 0f,
)

@Serializable
data class MaskConfig(
    val type: MaskType = MaskType.NONE,
    val invert: Boolean = false,
    /** Centro y semitamaño del rectángulo/elipse en coordenadas normalizadas del fotograma. */
    val cx: Float = 0.5f,
    val cy: Float = 0.5f,
    val hw: Float = 0.3f,
    val hh: Float = 0.3f,
    val feather: Float = 0.05f,
)

/** Propiedades comunes a todas las capas. */
@Serializable
data class LayerCommon(
    val id: String = newId(),
    val name: String = "Capa",
    val enabled: Boolean = true,
    val transform: Transform = Transform(),
    val opacity: Float = 1f,
    val blend: BlendMode = BlendMode.NORMAL,
    val mask: MaskConfig = MaskConfig(),
)

@Serializable
data class AudioReactivity(
    val band: FrequencyBand = FrequencyBand.FULL,
    val customMinHz: Float = 60f,
    val customMaxHz: Float = 8000f,
    /** 0.1..2 — más alto = reacciona a señales más débiles. */
    val sensitivity: Float = 1f,
    /** 0..4 — multiplicador de amplitud. */
    val gain: Float = 1f,
    val attackMs: Float = 25f,
    val releaseMs: Float = 220f,
    val reaction: ReactionType = ReactionType.AMPLITUDE,
) {
    fun minHz(): Float = if (band == FrequencyBand.CUSTOM) customMinHz else band.minHz
    fun maxHz(): Float = if (band == FrequencyBand.CUSTOM) customMaxHz else band.maxHz
}

@Serializable
data class ColorConfig(
    val mode: ColorMode = ColorMode.GRADIENT,
    val color1: Int = 0xFF00E5FF.toInt(),
    val color2: Int = 0xFFB400FF.toInt(),
    val color3: Int = 0xFFFF2E88.toInt(),
    val rainbowSpeed: Float = 0.1f,
    /** Degradado a lo largo de la altura de la barra en vez de a lo largo de la trayectoria. */
    val alongHeight: Boolean = false,
)

/**
 * Capa polimórfica. El discriminador JSON es "kind" (ver [ProjectJson]).
 * Para añadir un tipo nuevo: crear una data class @Serializable que implemente
 * Layer, añadir su renderer en layers-effects y su panel en la UI.
 */
@Serializable
sealed interface Layer {
    val common: LayerCommon
    fun withCommon(c: LayerCommon): Layer
}

@Serializable
@SerialName("spectrum")
data class SpectrumLayer(
    override val common: LayerCommon = LayerCommon(name = "Espectro"),
    val shape: SpectrumShape = SpectrumShape.LINE_H,
    val style: SpectrumStyle = SpectrumStyle.BARS,
    val source: DataSource = DataSource.SPECTRUM,
    val barCount: Int = 64,
    /** Longitud (líneas: fracción del ancho/alto del fotograma) o diámetro (formas) en unidades. */
    val width: Float = 0.9f,
    /** Altura máxima de las barras en unidades. */
    val height: Float = 0.25f,
    /** Altura mínima (en reposo) en unidades. */
    val minHeight: Float = 0.006f,
    /** Grosor de línea / tamaño de punto en unidades. */
    val thickness: Float = 0.008f,
    /** Separación entre barras como fracción del hueco (0..0.9). */
    val spacing: Float = 0.3f,
    /** Esquinas redondeadas (0..1). */
    val cornerRadius: Float = 0.5f,
    val mirror: MirrorMode = MirrorMode.NONE,
    val reactivity: AudioReactivity = AudioReactivity(),
    val color: ColorConfig = ColorConfig(),
    /** Intensidad del glow/neón propio de la capa (0..2). */
    val glow: Float = 0.6f,
    val motion: MotionType = MotionType.NONE,
    val motionSpeed: Float = 0.1f,
    /** +1 / -1 */
    val motionDirection: Int = 1,
    val text: String = "MUSIC",
    val starPoints: Int = 5,
    val spiralTurns: Float = 2.5f,
    /** Puntos de forma libre: pares x,y normalizados al fotograma. */
    val freeformPoints: List<Float> = emptyList(),
) : Layer {
    override fun withCommon(c: LayerCommon) = copy(common = c)
}

@Serializable
@SerialName("logo")
data class LogoLayer(
    override val common: LayerCommon = LayerCommon(name = "Logo"),
    val uri: String? = null,
    /** Tamaño (lado mayor) en unidades. */
    val size: Float = 0.3f,
    val reactivity: AudioReactivity = AudioReactivity(band = FrequencyBand.BASS, reaction = ReactionType.BEAT),
    val curve: ResponseCurve = ResponseCurve.EASE_OUT,
    val scaleAmount: Float = 0.15f,
    val brightnessAmount: Float = 0.3f,
    val glowAmount: Float = 0.6f,
    val glowColor: Int = 0xFFFFFFFF.toInt(),
    val rotationAmount: Float = 0f,
    /** Rotación continua en vueltas por segundo. */
    val spin: Float = 0f,
    val shakeAmount: Float = 0f,
) : Layer {
    override fun withCommon(c: LayerCommon) = copy(common = c)
}

@Serializable
@SerialName("particles")
data class ParticleLayer(
    override val common: LayerCommon = LayerCommon(name = "Partículas", blend = BlendMode.SCREEN),
    val particle: ParticleType = ParticleType.STARS,
    val mode: ParticleMode = ParticleMode.FALL,
    val count: Int = 120,
    /** Tamaño base en unidades. */
    val size: Float = 0.03f,
    val speed: Float = 0.15f,
    /** Cuánto crecen con el audio. */
    val sizeReact: Float = 0.6f,
    /** Cuánto se aceleran con el audio. */
    val speedReact: Float = 1f,
    val spin: Float = 0.3f,
    val spread: Float = 0.6f,
    val reactivity: AudioReactivity = AudioReactivity(band = FrequencyBand.BASS),
    val color: ColorConfig = ColorConfig(mode = ColorMode.SOLID, color1 = 0xFFFFFFFF.toInt()),
    val emoji: String = "🔥✨💖🎵",
    val imageUri: String? = null,
    val glow: Float = 0.3f,
) : Layer {
    override fun withCommon(c: LayerCommon) = copy(common = c)
}

// ---------------------------------------------------------------------------
// Efectos globales (post-proceso)
// ---------------------------------------------------------------------------

@Serializable
data class EffectParam(
    val enabled: Boolean = false,
    val intensity: Float = 0.5f,
    /** 0 = constante, 1 = totalmente dirigido por el audio. */
    val reactivity: Float = 0.7f,
    val band: FrequencyBand = FrequencyBand.BASS,
)

@Serializable
data class EffectsConfig(
    val kaleidoscope: EffectParam = EffectParam(intensity = 1f, reactivity = 0.3f),
    val kaleidoSegments: Int = 6,
    val mirror: EffectParam = EffectParam(intensity = 0.35f, reactivity = 0f),
    val mirrorMode: MirrorEffectMode = MirrorEffectMode.REFLECTION_BOTTOM,
    val trails: EffectParam = EffectParam(intensity = 0.6f, reactivity = 0.3f),
    val bloom: EffectParam = EffectParam(intensity = 0.6f, reactivity = 0.5f),
    val shake: EffectParam = EffectParam(intensity = 0.4f),
    val chromatic: EffectParam = EffectParam(intensity = 0.4f),
    val glitch: EffectParam = EffectParam(intensity = 0.5f, band = FrequencyBand.FULL),
    val vhs: EffectParam = EffectParam(intensity = 0.5f, reactivity = 0.3f),
    val flash: EffectParam = EffectParam(intensity = 0.35f),
    val vignette: EffectParam = EffectParam(intensity = 0.5f, reactivity = 0.5f),
)

/** Estilo reutilizable: todo lo visual sin los medios del usuario. */
@Serializable
data class StylePreset(
    val name: String,
    val description: String = "",
    val layers: List<Layer>,
    val effects: EffectsConfig,
    val backgroundDim: Float = 0f,
    val backgroundPulse: Float = 0f,
    val backgroundShake: Float = 0f,
    val kenBurns: Boolean = false,
) {
    /** Aplica el estilo a un proyecto conservando fondo, audio, formato y logo importado. */
    fun applyTo(p: Project): Project {
        val logoUri = p.layers.filterIsInstance<LogoLayer>().firstOrNull()?.uri
        val newLayers = layers.map { l ->
            // IDs nuevos para que el renderer no reutilice estado antiguo.
            val withId = l.withCommon(l.common.copy(id = newId()))
            if (withId is LogoLayer && withId.uri == null && logoUri != null) withId.copy(uri = logoUri) else withId
        }
        return p.copy(
            layers = newLayers,
            effects = effects,
            background = p.background.copy(
                dim = backgroundDim, beatPulse = backgroundPulse,
                beatShake = backgroundShake, kenBurns = kenBurns,
            ),
        )
    }

    companion object {
        fun fromProject(name: String, p: Project) = StylePreset(
            name = name, layers = p.layers, effects = p.effects,
            backgroundDim = p.background.dim, backgroundPulse = p.background.beatPulse,
            backgroundShake = p.background.beatShake, kenBurns = p.background.kenBurns,
        )
    }
}
