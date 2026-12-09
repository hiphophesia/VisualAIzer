package com.visualizerstudio.model

/**
 * 10 estilos de ejemplo listos para usar. Se definen en código para que el
 * compilador valide todos los campos; se pueden exportar a JSON desde la app.
 */
object BuiltInPresets {

    private fun c(hex: Long) = hex.toInt()

    val all: List<StylePreset> by lazy {
        listOf(neon(), glitch(), lofi(), club(), minimal(), retroVhs(), galaxy(), fire(), ocean(), kaleido())
    }

    private fun neon() = StylePreset(
        name = "Neón", description = "Anillo neón con glow y bloom",
        layers = listOf(
            SpectrumLayer(
                common = LayerCommon(name = "Anillo neón", transform = Transform(0.5f, 0.5f), blend = BlendMode.ADD),
                shape = SpectrumShape.CIRCLE, style = SpectrumStyle.BARS, barCount = 96, width = 0.5f, height = 0.18f,
                spacing = 0.45f, mirror = MirrorMode.SYMMETRIC, glow = 1.2f,
                color = ColorConfig(ColorMode.GRADIENT, c(0xFF00F0FF), c(0xFFFF00E6), c(0xFF00F0FF)),
                reactivity = AudioReactivity(FrequencyBand.FULL, gain = 1.2f),
            ),
            SpectrumLayer(
                common = LayerCommon(name = "Línea interior", blend = BlendMode.ADD),
                shape = SpectrumShape.CIRCLE, style = SpectrumStyle.LINE, barCount = 128, width = 0.46f, height = 0.05f,
                thickness = 0.005f, mirror = MirrorMode.SYMMETRIC, glow = 1f,
                color = ColorConfig(ColorMode.SOLID, c(0xFFFFFFFF)),
                reactivity = AudioReactivity(FrequencyBand.BASS, reaction = ReactionType.BEAT),
            ),
        ),
        effects = EffectsConfig(
            bloom = EffectParam(true, 0.8f, 0.6f), vignette = EffectParam(true, 0.6f, 0.4f),
            chromatic = EffectParam(true, 0.25f, 0.8f),
        ),
        backgroundDim = 0.35f, backgroundPulse = 0.25f,
    )

    private fun glitch() = StylePreset(
        name = "Glitch", description = "Barras duras, RGB split y bloques digitales",
        layers = listOf(
            SpectrumLayer(
                common = LayerCommon(name = "Barras glitch", transform = Transform(0.5f, 0.82f)),
                shape = SpectrumShape.LINE_H, style = SpectrumStyle.BARS, barCount = 48, height = 0.3f, spacing = 0.2f,
                cornerRadius = 0f, glow = 0.3f, color = ColorConfig(ColorMode.SOLID, c(0xFF00FF66)),
                reactivity = AudioReactivity(FrequencyBand.FULL, reaction = ReactionType.PEAK, gain = 1.3f),
            ),
        ),
        effects = EffectsConfig(
            glitch = EffectParam(true, 0.7f, 0.9f, FrequencyBand.FULL), chromatic = EffectParam(true, 0.5f, 0.9f),
            shake = EffectParam(true, 0.3f, 1f), flash = EffectParam(true, 0.2f, 1f),
        ),
        backgroundDim = 0.2f, backgroundShake = 0.3f,
    )

    private fun lofi() = StylePreset(
        name = "Lo-fi", description = "Onda suave, tonos cálidos y VHS ligero",
        layers = listOf(
            SpectrumLayer(
                common = LayerCommon(name = "Onda lo-fi", transform = Transform(0.5f, 0.78f), opacity = 0.9f),
                shape = SpectrumShape.LINE_H, style = SpectrumStyle.FILLED, barCount = 64, height = 0.15f, glow = 0.3f,
                color = ColorConfig(ColorMode.GRADIENT, c(0xFFFFC28A), c(0xFFFF8FA3), c(0xFFB59CFF), alongHeight = true),
                reactivity = AudioReactivity(FrequencyBand.FULL, attackMs = 60f, releaseMs = 450f),
            ),
            ParticleLayer(
                common = LayerCommon(name = "Polvo", opacity = 0.6f, blend = BlendMode.SCREEN),
                particle = ParticleType.SNOW, mode = ParticleMode.FLOAT, count = 60, size = 0.012f, speed = 0.05f,
                color = ColorConfig(ColorMode.SOLID, c(0xFFFFE8C8)),
            ),
        ),
        effects = EffectsConfig(vhs = EffectParam(true, 0.35f, 0.2f), vignette = EffectParam(true, 0.7f, 0.2f)),
        backgroundDim = 0.15f, kenBurns = true,
    )

    private fun club() = StylePreset(
        name = "Club", description = "Barras espejo, flash y explosiones en el beat",
        layers = listOf(
            SpectrumLayer(
                common = LayerCommon(name = "Barras espejo", blend = BlendMode.ADD),
                shape = SpectrumShape.LINE_H, style = SpectrumStyle.BARS, barCount = 72, height = 0.22f,
                mirror = MirrorMode.BOTH, glow = 1f, spacing = 0.35f,
                color = ColorConfig(ColorMode.RAINBOW, rainbowSpeed = 0.15f),
                reactivity = AudioReactivity(FrequencyBand.FULL, gain = 1.4f, reaction = ReactionType.SHOCKWAVE),
            ),
            ParticleLayer(
                common = LayerCommon(name = "Explosiones", blend = BlendMode.ADD),
                particle = ParticleType.SPARKS, mode = ParticleMode.EXPLODE, count = 240, size = 0.025f, spread = 0.9f,
                color = ColorConfig(ColorMode.RAINBOW),
            ),
        ),
        effects = EffectsConfig(
            flash = EffectParam(true, 0.3f, 1f), bloom = EffectParam(true, 0.7f, 0.7f),
            shake = EffectParam(true, 0.35f, 1f), vignette = EffectParam(true, 0.5f, 0.8f),
        ),
        backgroundDim = 0.4f, backgroundPulse = 0.4f,
    )

    private fun minimal() = StylePreset(
        name = "Minimal", description = "Una línea fina y limpia",
        layers = listOf(
            SpectrumLayer(
                common = LayerCommon(name = "Línea", transform = Transform(0.5f, 0.85f)),
                shape = SpectrumShape.LINE_H, style = SpectrumStyle.LINE, barCount = 96, width = 0.8f, height = 0.08f,
                thickness = 0.004f, glow = 0f, mirror = MirrorMode.SYMMETRIC,
                color = ColorConfig(ColorMode.SOLID, c(0xFFFFFFFF)),
                reactivity = AudioReactivity(FrequencyBand.FULL, releaseMs = 300f),
            ),
        ),
        effects = EffectsConfig(),
    )

    private fun retroVhs() = StylePreset(
        name = "Retro VHS", description = "Barras redondeadas sobre cinta VHS",
        layers = listOf(
            SpectrumLayer(
                common = LayerCommon(name = "Barras retro", transform = Transform(0.5f, 0.75f)),
                shape = SpectrumShape.LINE_H, style = SpectrumStyle.BARS, barCount = 32, height = 0.25f, cornerRadius = 1f,
                spacing = 0.4f, glow = 0.5f,
                color = ColorConfig(ColorMode.INTENSITY, c(0xFF2DE2E6), c(0xFFF6019D), c(0xFFFFD319)),
            ),
        ),
        effects = EffectsConfig(
            vhs = EffectParam(true, 0.7f, 0.4f), chromatic = EffectParam(true, 0.3f, 0.5f),
            vignette = EffectParam(true, 0.6f, 0.3f),
        ),
        backgroundDim = 0.2f,
    )

    private fun galaxy() = StylePreset(
        name = "Galaxia", description = "Espiral de puntos y estrellas cayendo",
        layers = listOf(
            SpectrumLayer(
                common = LayerCommon(name = "Espiral", blend = BlendMode.ADD),
                shape = SpectrumShape.SPIRAL, style = SpectrumStyle.DOTS, barCount = 160, width = 0.8f, height = 0.06f,
                thickness = 0.014f, motion = MotionType.ROTATE, motionSpeed = 0.05f, glow = 1f,
                color = ColorConfig(ColorMode.GRADIENT, c(0xFF7F5CFF), c(0xFF00D4FF), c(0xFFFFFFFF)),
            ),
            ParticleLayer(
                common = LayerCommon(name = "Estrellas", blend = BlendMode.ADD),
                particle = ParticleType.STARS, mode = ParticleMode.FALL, count = 90, size = 0.02f, speed = 0.06f,
                color = ColorConfig(ColorMode.SOLID, c(0xFFFFFFFF)),
            ),
        ),
        effects = EffectsConfig(bloom = EffectParam(true, 0.7f, 0.5f), trails = EffectParam(true, 0.5f, 0.2f)),
        backgroundDim = 0.45f,
    )

    private fun fire() = StylePreset(
        name = "Fuego", description = "Barras naranja con chispas ascendentes",
        layers = listOf(
            SpectrumLayer(
                common = LayerCommon(name = "Llamas", transform = Transform(0.5f, 0.92f), blend = BlendMode.ADD),
                shape = SpectrumShape.LINE_H, style = SpectrumStyle.BARS, barCount = 80, width = 1f, height = 0.35f,
                spacing = 0.15f, glow = 1.3f,
                color = ColorConfig(ColorMode.GRADIENT, c(0xFFFF2200), c(0xFFFF8800), c(0xFFFFEE66), alongHeight = true),
                reactivity = AudioReactivity(FrequencyBand.FULL, gain = 1.3f),
            ),
            ParticleLayer(
                common = LayerCommon(name = "Chispas", blend = BlendMode.ADD),
                particle = ParticleType.SPARKS, mode = ParticleMode.RISE, count = 150, size = 0.015f, speed = 0.2f,
                color = ColorConfig(ColorMode.GRADIENT, c(0xFFFF5500), c(0xFFFFAA00), c(0xFFFFFF88)),
            ),
        ),
        effects = EffectsConfig(bloom = EffectParam(true, 0.8f, 0.6f), shake = EffectParam(true, 0.2f, 1f)),
        backgroundDim = 0.3f, backgroundPulse = 0.2f,
    )

    private fun ocean() = StylePreset(
        name = "Océano", description = "Ondas en área rellena con reflejo de agua",
        layers = listOf(
            SpectrumLayer(
                common = LayerCommon(name = "Ola 1", transform = Transform(0.5f, 0.62f), opacity = 0.8f, blend = BlendMode.SCREEN),
                shape = SpectrumShape.LINE_H, style = SpectrumStyle.FILLED, barCount = 48, width = 1f, height = 0.12f,
                mirror = MirrorMode.SYMMETRIC, glow = 0.4f,
                color = ColorConfig(ColorMode.GRADIENT, c(0xFF0066FF), c(0xFF00C2FF), c(0xFF8CFFF0), alongHeight = true),
                reactivity = AudioReactivity(FrequencyBand.BASS, attackMs = 80f, releaseMs = 500f),
            ),
            SpectrumLayer(
                common = LayerCommon(name = "Ola 2", transform = Transform(0.5f, 0.64f), opacity = 0.6f, blend = BlendMode.SCREEN),
                shape = SpectrumShape.LINE_H, style = SpectrumStyle.LINE, barCount = 64, width = 1f, height = 0.1f,
                thickness = 0.005f, motion = MotionType.SCROLL, motionSpeed = 0.05f,
                color = ColorConfig(ColorMode.SOLID, c(0xFFBFFFFF)),
                reactivity = AudioReactivity(FrequencyBand.MID),
            ),
        ),
        effects = EffectsConfig(mirror = EffectParam(true, 0.35f, 0f), vignette = EffectParam(true, 0.4f, 0.3f)),
        backgroundDim = 0.1f, kenBurns = true,
    )

    private fun kaleido() = StylePreset(
        name = "Caleidoscopio", description = "Estrella reactiva multiplicada por caleidoscopio",
        layers = listOf(
            SpectrumLayer(
                common = LayerCommon(name = "Estrella", transform = Transform(0.62f, 0.45f), blend = BlendMode.ADD),
                shape = SpectrumShape.STAR, style = SpectrumStyle.BARS, barCount = 120, width = 0.35f, height = 0.1f,
                spacing = 0.5f, glow = 1f, motion = MotionType.ROTATE, motionSpeed = 0.08f,
                color = ColorConfig(ColorMode.RAINBOW, rainbowSpeed = 0.2f),
            ),
        ),
        effects = EffectsConfig(
            kaleidoscope = EffectParam(true, 1f, 0.3f), kaleidoSegments = 8,
            bloom = EffectParam(true, 0.6f, 0.5f), trails = EffectParam(true, 0.4f, 0.3f),
        ),
        backgroundDim = 0.3f,
    )
}
