package com.visualizerstudio.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.visualizerstudio.model.AudioReactivity
import com.visualizerstudio.model.BlendMode
import com.visualizerstudio.model.ColorConfig
import com.visualizerstudio.model.ColorMode
import com.visualizerstudio.model.DataSource
import com.visualizerstudio.model.FrequencyBand
import com.visualizerstudio.model.Layer
import com.visualizerstudio.model.LayerCommon
import com.visualizerstudio.model.LogoLayer
import com.visualizerstudio.model.MaskConfig
import com.visualizerstudio.model.MaskType
import com.visualizerstudio.model.MirrorMode
import com.visualizerstudio.model.MotionType
import com.visualizerstudio.model.ParticleLayer
import com.visualizerstudio.model.ParticleMode
import com.visualizerstudio.model.ParticleType
import com.visualizerstudio.model.ReactionType
import com.visualizerstudio.model.ResponseCurve
import com.visualizerstudio.model.SpectrumLayer
import com.visualizerstudio.model.SpectrumShape
import com.visualizerstudio.model.SpectrumStyle

private enum class InspectorSection(val label: String) {
    DESIGN("Diseño"),
    AUDIO("Audio"),
    COLOR("Color y Máscara"),
    TRANSFORM("Posición"),
}

/**
 * Panel deslizable de ajustes completos por capa. Todos los sliders actualizan
 * el [Project] al instante para ver el cambio en vivo sobre la vista previa.
 */
@Composable
fun LayerInspector(
    layer: Layer,
    drawingFreeform: Boolean,
    hasSubjectMask: Boolean,
    onToggleFreeformDraw: () -> Unit,
    onPickLogo: () -> Unit,
    onPickParticleImage: (String) -> Unit,
    onChange: (Layer) -> Unit,
) {
    var section by remember(layer.common.id) { mutableStateOf(InspectorSection.DESIGN) }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        ChipSelector(
            options = InspectorSection.entries,
            selected = section,
            textOf = { it.label },
            onSelect = { section = it },
        )

        when (section) {
            InspectorSection.DESIGN -> {
                when (layer) {
                    is SpectrumLayer -> SpectrumDesignSection(
                        layer = layer,
                        drawingFreeform = drawingFreeform,
                        onToggleFreeformDraw = onToggleFreeformDraw,
                        onChange = { onChange(it) },
                    )
                    is LogoLayer -> LogoDesignSection(
                        layer = layer,
                        onPickLogo = onPickLogo,
                        onChange = { onChange(it) },
                    )
                    is ParticleLayer -> ParticleDesignSection(
                        layer = layer,
                        onPickParticleImage = { onPickParticleImage(layer.common.id) },
                        onChange = { onChange(it) },
                    )
                }
            }
            InspectorSection.AUDIO -> {
                when (layer) {
                    is SpectrumLayer -> ReactivitySection(layer.reactivity) { onChange(layer.copy(reactivity = it)) }
                    is LogoLayer -> LogoAudioSection(layer) { onChange(it) }
                    is ParticleLayer -> ReactivitySection(layer.reactivity) { onChange(layer.copy(reactivity = it)) }
                }
            }
            InspectorSection.COLOR -> {
                ColorAndMaskSection(
                    layer = layer,
                    hasSubjectMask = hasSubjectMask,
                    onChange = onChange,
                )
            }
            InspectorSection.TRANSFORM -> {
                TransformSection(layer.common) { onChange(layer.withCommon(it)) }
                if (layer is SpectrumLayer) {
                    SpectrumMotionSection(layer) { onChange(it) }
                }
            }
        }
    }
}

@Composable
private fun SpectrumDesignSection(
    layer: SpectrumLayer,
    drawingFreeform: Boolean,
    onToggleFreeformDraw: () -> Unit,
    onChange: (SpectrumLayer) -> Unit,
) {
    SectionCard("Forma y estilo de espectro") {
        ChipSelector(
            label = "Forma",
            options = SpectrumShape.entries,
            selected = layer.shape,
            textOf = { it.label },
            onSelect = { onChange(layer.copy(shape = it)) },
        )

        if (layer.shape == SpectrumShape.TEXT) {
            OutlinedTextField(
                value = layer.text,
                onValueChange = { onChange(layer.copy(text = it.take(24))) },
                label = { Text("Texto de contorno") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        } else if (layer.shape == SpectrumShape.STAR) {
            IntSlider("Puntas de estrella", layer.starPoints, 3..12) { onChange(layer.copy(starPoints = it)) }
        } else if (layer.shape == SpectrumShape.SPIRAL) {
            ParamSlider("Vueltas de espiral", layer.spiralTurns, 1f..6f) { onChange(layer.copy(spiralTurns = it)) }
        } else if (layer.shape == SpectrumShape.FREEFORM) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = onToggleFreeformDraw,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (drawingFreeform) VsColors.Pink else VsColors.Accent,
                        contentColor = Color.Black,
                    ),
                    modifier = Modifier.weight(1f),
                ) {
                    Text(if (drawingFreeform) "Listo (terminar trazo)" else "Dibujar en vista previa")
                }
                if (layer.freeformPoints.isNotEmpty()) {
                    OutlinedButton(onClick = { onChange(layer.copy(freeformPoints = emptyList())) }) {
                        Text("Limpiar")
                    }
                }
            }
        }

        ChipSelector(
            label = "Estilo",
            options = SpectrumStyle.entries,
            selected = layer.style,
            textOf = { it.label },
            onSelect = { onChange(layer.copy(style = it)) },
        )
        ChipSelector(
            label = "Fuente",
            options = DataSource.entries,
            selected = layer.source,
            textOf = { it.label },
            onSelect = { onChange(layer.copy(source = it)) },
        )
        ChipSelector(
            label = "Espejo / simetría",
            options = MirrorMode.entries,
            selected = layer.mirror,
            textOf = { it.label },
            onSelect = { onChange(layer.copy(mirror = it)) },
        )

        IntSlider("Número de barras / puntos", layer.barCount, 12..256) { onChange(layer.copy(barCount = it)) }
        ParamSlider("Tamaño / longitud", layer.width, 0.15f..1.5f) { onChange(layer.copy(width = it)) }
        ParamSlider("Altura máxima", layer.height, 0.02f..0.7f) { onChange(layer.copy(height = it)) }

        if (layer.style == SpectrumStyle.BARS) {
            ParamSlider("Separación", layer.spacing, 0f..0.85f) { onChange(layer.copy(spacing = it)) }
            ParamSlider("Esquinas redondeadas", layer.cornerRadius, 0f..1f) { onChange(layer.copy(cornerRadius = it)) }
        } else {
            ParamSlider("Grosor / tamaño punto", layer.thickness, 0.002f..0.04f, format = { "%.3f".format(it) }) {
                onChange(layer.copy(thickness = it))
            }
        }
        ParamSlider("Neón / Glow propio", layer.glow, 0f..2f) { onChange(layer.copy(glow = it)) }
    }
}

@Composable
private fun LogoDesignSection(
    layer: LogoLayer,
    onPickLogo: () -> Unit,
    onChange: (LogoLayer) -> Unit,
) {
    SectionCard("Logo PNG / SVG") {
        Button(
            onClick = onPickLogo,
            colors = ButtonDefaults.buttonColors(containerColor = VsColors.Accent, contentColor = Color.Black),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(if (layer.uri == null) "Importar logo (PNG / SVG)" else "Cambiar imagen de logo")
        }
        ParamSlider("Tamaño", layer.size, 0.08f..1.1f) { onChange(layer.copy(size = it)) }
        ParamSlider("Escala al pulso", layer.scaleAmount, 0f..0.6f) { onChange(layer.copy(scaleAmount = it)) }
        ParamSlider("Brillo al pulso", layer.brightnessAmount, 0f..1.2f) { onChange(layer.copy(brightnessAmount = it)) }
        ParamSlider("Glow al pulso", layer.glowAmount, 0f..1.5f) { onChange(layer.copy(glowAmount = it)) }
        ColorSwatchRow("Color del glow", layer.glowColor) { onChange(layer.copy(glowColor = it)) }
        ParamSlider("Rotación al pulso", layer.rotationAmount, -1f..1f) { onChange(layer.copy(rotationAmount = it)) }
        ParamSlider("Giro continuo (v/s)", layer.spin, -0.5f..0.5f) { onChange(layer.copy(spin = it)) }
        ParamSlider("Shake / vibración", layer.shakeAmount, 0f..1f) { onChange(layer.copy(shakeAmount = it)) }
    }
}

@Composable
private fun ParticleDesignSection(
    layer: ParticleLayer,
    onPickParticleImage: () -> Unit,
    onChange: (ParticleLayer) -> Unit,
) {
    SectionCard("Partículas") {
        ChipSelector(
            label = "Tipo",
            options = ParticleType.entries,
            selected = layer.particle,
            textOf = { it.label },
            onSelect = { onChange(layer.copy(particle = it)) },
        )
        if (layer.particle == ParticleType.EMOJI) {
            OutlinedTextField(
                value = layer.emoji,
                onValueChange = { onChange(layer.copy(emoji = it.take(16))) },
                label = { Text("Emojis (ej. 🔥✨💖🎵)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        } else if (layer.particle == ParticleType.IMAGE) {
            Button(onClick = onPickParticleImage, modifier = Modifier.fillMaxWidth()) {
                Text(if (layer.imageUri == null) "Elegir imagen de partícula" else "Cambiar imagen")
            }
        }
        ChipSelector(
            label = "Movimiento",
            options = ParticleMode.entries,
            selected = layer.mode,
            textOf = { it.label },
            onSelect = { onChange(layer.copy(mode = it)) },
        )
        IntSlider("Cantidad", layer.count, 10..400) { onChange(layer.copy(count = it)) }
        ParamSlider("Tamaño", layer.size, 0.006f..0.12f, format = { "%.3f".format(it) }) { onChange(layer.copy(size = it)) }
        ParamSlider("Velocidad", layer.speed, 0.02f..0.8f) { onChange(layer.copy(speed = it)) }
        ParamSlider("Dispersión", layer.spread, 0.2f..1.4f) { onChange(layer.copy(spread = it)) }
        ParamSlider("Reacción tamaño", layer.sizeReact, 0f..1.5f) { onChange(layer.copy(sizeReact = it)) }
        ParamSlider("Reacción velocidad", layer.speedReact, 0f..2f) { onChange(layer.copy(speedReact = it)) }
        ParamSlider("Giro", layer.spin, 0f..2f) { onChange(layer.copy(spin = it)) }
        ParamSlider("Glow", layer.glow, 0f..2f) { onChange(layer.copy(glow = it)) }
    }
}

@Composable
private fun LogoAudioSection(layer: LogoLayer, onChange: (LogoLayer) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionCard("Curva de respuesta del logo") {
            ChipSelector(
                label = "Curva",
                options = ResponseCurve.entries,
                selected = layer.curve,
                textOf = { it.label },
                onSelect = { onChange(layer.copy(curve = it)) },
            )
        }
        ReactivitySection(layer.reactivity) { onChange(layer.copy(reactivity = it)) }
    }
}

@Composable
private fun ReactivitySection(r: AudioReactivity, onChange: (AudioReactivity) -> Unit) {
    SectionCard("Reacción al audio") {
        ChipSelector(
            label = "Banda de frecuencia",
            options = FrequencyBand.entries,
            selected = r.band,
            textOf = { it.label },
            onSelect = { onChange(r.copy(band = it)) },
        )
        if (r.band == FrequencyBand.CUSTOM) {
            ParamSlider("Frecuencia mínima (Hz)", r.customMinHz, 20f..8000f, format = { "${it.toInt()} Hz" }) {
                onChange(r.copy(customMinHz = minOf(it, r.customMaxHz - 50f)))
            }
            ParamSlider("Frecuencia máxima (Hz)", r.customMaxHz, 100f..16000f, format = { "${it.toInt()} Hz" }) {
                onChange(r.copy(customMaxHz = maxOf(it, r.customMinHz + 50f)))
            }
        }
        ChipSelector(
            label = "Tipo de reacción",
            options = ReactionType.entries,
            selected = r.reaction,
            textOf = { it.label },
            onSelect = { onChange(r.copy(reaction = it)) },
        )
        ParamSlider("Sensibilidad", r.sensitivity, 0.2f..2.5f) { onChange(r.copy(sensitivity = it)) }
        ParamSlider("Ganancia", r.gain, 0.2f..3f) { onChange(r.copy(gain = it)) }
        ParamSlider("Ataque (ms)", r.attackMs, 5f..150f, format = { "${it.toInt()} ms" }) { onChange(r.copy(attackMs = it)) }
        ParamSlider("Suavizado / release (ms)", r.releaseMs, 30f..800f, format = { "${it.toInt()} ms" }) {
            onChange(r.copy(releaseMs = it))
        }
    }
}

@Composable
private fun ColorAndMaskSection(
    layer: Layer,
    hasSubjectMask: Boolean,
    onChange: (Layer) -> Unit,
) {
    val common = layer.common
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val colorCfg: ColorConfig? = when (layer) {
            is SpectrumLayer -> layer.color
            is ParticleLayer -> layer.color
            is LogoLayer -> null
        }
        if (colorCfg != null) {
            fun updateColor(c: ColorConfig) {
                when (layer) {
                    is SpectrumLayer -> onChange(layer.copy(color = c))
                    is ParticleLayer -> onChange(layer.copy(color = c))
                    is LogoLayer -> Unit
                }
            }
            SectionCard("Colores") {
                ChipSelector(
                    label = "Modo de color",
                    options = ColorMode.entries,
                    selected = colorCfg.mode,
                    textOf = { it.label },
                    onSelect = { updateColor(colorCfg.copy(mode = it)) },
                )
                if (colorCfg.mode == ColorMode.RAINBOW) {
                    ParamSlider("Velocidad arcoíris", colorCfg.rainbowSpeed, 0f..0.8f) {
                        updateColor(colorCfg.copy(rainbowSpeed = it))
                    }
                } else if (colorCfg.mode != ColorMode.BACKGROUND) {
                    ColorSwatchRow("Color 1", colorCfg.color1) { updateColor(colorCfg.copy(color1 = it)) }
                    if (colorCfg.mode != ColorMode.SOLID) {
                        ColorSwatchRow("Color 2", colorCfg.color2) { updateColor(colorCfg.copy(color2 = it)) }
                        ColorSwatchRow("Color 3", colorCfg.color3) { updateColor(colorCfg.copy(color3 = it)) }
                    }
                } else {
                    Text("Usa automáticamente la paleta dominante extraída del fondo.", fontSize = 11.sp, color = VsColors.TextMuted)
                }
                if (layer is SpectrumLayer && (colorCfg.mode == ColorMode.GRADIENT || colorCfg.mode == ColorMode.BACKGROUND)) {
                    ToggleRow("Degradado a lo largo de la barra", colorCfg.alongHeight) {
                        updateColor(colorCfg.copy(alongHeight = it))
                    }
                }
            }
        }

        SectionCard("Mezcla y máscara") {
            ChipSelector(
                label = "Modo de mezcla",
                options = BlendMode.entries,
                selected = common.blend,
                textOf = { it.label },
                onSelect = { onChange(layer.withCommon(common.copy(blend = it))) },
            )
            ParamSlider("Opacidad", common.opacity, 0.05f..1f) {
                onChange(layer.withCommon(common.copy(opacity = it)))
            }
            ChipSelector(
                label = "Máscara",
                options = MaskType.entries,
                selected = common.mask.type,
                textOf = { it.label },
                onSelect = { onChange(layer.withCommon(common.copy(mask = common.mask.copy(type = it)))) },
            )
            if (common.mask.type == MaskType.BEHIND_SUBJECT && !hasSubjectMask) {
                Text(
                    "Carga una imagen o vídeo con persona/sujeto (o pulsa Reanalizar en Fondo) para activar la segmentación.",
                    fontSize = 11.sp,
                    color = VsColors.Pink,
                )
            }
            if (common.mask.type != MaskType.NONE) {
                ToggleRow("Invertir máscara", common.mask.invert) {
                    onChange(layer.withCommon(common.copy(mask = common.mask.copy(invert = it))))
                }
            }
            if (common.mask.type == MaskType.RECT || common.mask.type == MaskType.ELLIPSE) {
                val m = common.mask
                fun updateMask(next: MaskConfig) = onChange(layer.withCommon(common.copy(mask = next)))
                ParamSlider("Centro X", m.cx, 0f..1f) { updateMask(m.copy(cx = it)) }
                ParamSlider("Centro Y", m.cy, 0f..1f) { updateMask(m.copy(cy = it)) }
                ParamSlider("Ancho", m.hw, 0.05f..0.7f) { updateMask(m.copy(hw = it)) }
                ParamSlider("Alto", m.hh, 0.05f..0.7f) { updateMask(m.copy(hh = it)) }
                ParamSlider("Suavizado borde", m.feather, 0.005f..0.2f) { updateMask(m.copy(feather = it)) }
            }
        }
    }
}

@Composable
private fun TransformSection(common: LayerCommon, onChange: (LayerCommon) -> Unit) {
    val tr = common.transform
    SectionCard("Posición y escala (o arrastra sobre el vídeo)") {
        ParamSlider("Posición X", tr.x, 0f..1f) { onChange(common.copy(transform = tr.copy(x = it))) }
        ParamSlider("Posición Y", tr.y, 0f..1f) { onChange(common.copy(transform = tr.copy(y = it))) }
        ParamSlider("Escala", tr.scale, 0.25f..2.5f) { onChange(common.copy(transform = tr.copy(scale = it))) }
        ParamSlider("Rotación (°)", tr.rotation, -180f..180f, format = { "${it.toInt()}°" }) {
            onChange(common.copy(transform = tr.copy(rotation = it)))
        }
    }
}

@Composable
private fun SpectrumMotionSection(layer: SpectrumLayer, onChange: (SpectrumLayer) -> Unit) {
    SectionCard("Movimiento continuo") {
        ChipSelector(
            label = "Tipo",
            options = MotionType.entries,
            selected = layer.motion,
            textOf = { it.label },
            onSelect = { onChange(layer.copy(motion = it)) },
        )
        if (layer.motion != MotionType.NONE) {
            ParamSlider("Velocidad", layer.motionSpeed, 0.01f..0.6f) { onChange(layer.copy(motionSpeed = it)) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = { onChange(layer.copy(motionDirection = 1)) },
                    modifier = Modifier.weight(1f),
                ) { Text(if (layer.motionDirection >= 0) "● Sentido +" else "Sentido +") }
                OutlinedButton(
                    onClick = { onChange(layer.copy(motionDirection = -1)) },
                    modifier = Modifier.weight(1f),
                ) { Text(if (layer.motionDirection < 0) "● Sentido −" else "Sentido −") }
            }
        }
    }
}
