package com.visualizerstudio.model

import kotlinx.serialization.Serializable

/*
 * Enumeraciones del modelo. Todas llevan una etiqueta en español para la UI.
 * Se serializan por nombre, así que NO renombrar constantes existentes
 * (rompería proyectos guardados); añadir nuevas al final.
 */

/** Rango de frecuencias al que reacciona una capa / efecto. */
@Serializable
enum class FrequencyBand(val minHz: Float, val maxHz: Float, val label: String) {
    FULL(30f, 16000f, "Completo"),
    SUB_BASS(20f, 60f, "Sub-graves"),
    BASS(30f, 250f, "Graves"),
    LOW_MID(250f, 1000f, "Medios-graves"),
    MID(250f, 4000f, "Medios"),
    HIGH_MID(2000f, 6000f, "Medios-agudos"),
    TREBLE(4000f, 16000f, "Agudos"),
    CUSTOM(60f, 8000f, "Personalizada"),
}

/** Cómo se traduce la señal de audio en movimiento. */
@Serializable
enum class ReactionType(val label: String) {
    AMPLITUDE("Amplitud"),
    PEAK("Pico"),
    BEAT("Beat"),
    SHOCKWAVE("Onda expansiva"),
}

@Serializable
enum class BlendMode(val label: String) {
    NORMAL("Normal"), ADD("Añadir"), SCREEN("Trama"), OVERLAY("Superponer"), MULTIPLY("Multiplicar"),
}

@Serializable
enum class MaskType(val label: String) {
    NONE("Sin máscara"), BEHIND_SUBJECT("Detrás del sujeto"), RECT("Rectángulo"), ELLIPSE("Elipse"),
}

@Serializable
enum class ColorMode(val label: String) {
    SOLID("Sólido"), GRADIENT("Degradado"), RAINBOW("Arcoíris"), BACKGROUND("Del fondo"), INTENSITY("Por intensidad"),
}

/** Trayectoria sobre la que se dibuja el espectro. */
@Serializable
enum class SpectrumShape(val label: String, val closed: Boolean) {
    LINE_H("Horizontal", false),
    LINE_V("Vertical", false),
    CIRCLE("Circular", true),
    RING("Anillo", true),
    SPIRAL("Espiral", false),
    HEART("Corazón", true),
    STAR("Estrella", true),
    HEXAGON("Hexágono", true),
    TEXT("Texto", true),
    FREEFORM("Forma libre", false),
}

/** Cómo se dibuja cada punto de la trayectoria. */
@Serializable
enum class SpectrumStyle(val label: String) {
    BARS("Barras"), LINE("Línea/onda"), FILLED("Área rellena"), DOTS("Puntos"),
}

@Serializable
enum class MirrorMode(val label: String) {
    NONE("Ninguno"), MIRROR("Espejo"), SYMMETRIC("Simétrico"), BOTH("Espejo + simétrico"),
}

@Serializable
enum class DataSource(val label: String) {
    SPECTRUM("Espectro"), WAVEFORM("Forma de onda"),
}

@Serializable
enum class MotionType(val label: String) {
    NONE("Estático"), ROTATE("Rotar"), SCROLL("Desplazar"), PULSE("Pulso"),
}

@Serializable
enum class ResponseCurve(val label: String) {
    LINEAR("Lineal"), EASE_OUT("Suave"), EXPONENTIAL("Exponencial"), PUNCH("Golpe"), STEP("Escalón"),
}

@Serializable
enum class ParticleType(val label: String) {
    STARS("Estrellas"), NOTES("Notas"), SPARKS("Chispas"), SNOW("Nieve"), CONFETTI("Confeti"),
    EMOJI("Emojis"), IMAGE("Imagen propia"), SMOKE("Humo/niebla"),
}

@Serializable
enum class ParticleMode(val label: String) {
    FALL("Caída"), RISE("Ascenso"), FLOAT("Flotar"), EXPLODE("Explosión en beat"),
}

@Serializable
enum class BackgroundType { NONE, IMAGE, VIDEO }

@Serializable
enum class MirrorEffectMode(val label: String) {
    HORIZONTAL("Horizontal"), VERTICAL("Vertical"), QUAD("Cuádruple"), REFLECTION_BOTTOM("Reflejo agua"),
}

@Serializable
enum class AspectPreset(val w: Int, val h: Int, val label: String) {
    R9_16(9, 16, "9:16"), R16_9(16, 9, "16:9"), R1_1(1, 1, "1:1"), R4_5(4, 5, "4:5"), R21_9(21, 9, "21:9"),
    CUSTOM(0, 0, "Personalizado"),
}

/** Resoluciones de exportación identificadas por su lado corto. */
@Serializable
enum class ExportResolution(val shortSide: Int, val label: String) {
    P720(720, "720p"), P1080(1080, "1080p"), P1440(1440, "1440p"), P2160(2160, "4K"),
}

@Serializable
enum class VideoCodecType(val mime: String, val label: String) {
    H264("video/avc", "H.264"), HEVC("video/hevc", "HEVC (H.265)"),
}
