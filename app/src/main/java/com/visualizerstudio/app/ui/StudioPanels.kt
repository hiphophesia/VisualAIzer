package com.visualizerstudio.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.visualizerstudio.app.StudioUiState
import com.visualizerstudio.export.CodecCapabilities
import com.visualizerstudio.model.AspectPreset
import com.visualizerstudio.model.BackgroundConfig
import com.visualizerstudio.model.BackgroundType
import com.visualizerstudio.model.BuiltInPresets
import com.visualizerstudio.model.EffectParam
import com.visualizerstudio.model.EffectsConfig
import com.visualizerstudio.model.ExportResolution
import com.visualizerstudio.model.ExportSizes
import com.visualizerstudio.model.FrequencyBand
import com.visualizerstudio.model.Layer
import com.visualizerstudio.model.LogoLayer
import com.visualizerstudio.model.MirrorEffectMode
import com.visualizerstudio.model.ParticleLayer
import com.visualizerstudio.model.Project
import com.visualizerstudio.model.SpectrumLayer
import com.visualizerstudio.model.StylePreset
import com.visualizerstudio.model.VideoCodecType
import com.visualizerstudio.vision.SceneSuggestion

// =============================================================================
// 1. FONDO + INTEGRACIÓN INTELIGENTE
// =============================================================================

@Composable
fun BackgroundPanel(
    state: StudioUiState,
    onPickImage: () -> Unit,
    onPickVideo: () -> Unit,
    onSolidColor: (Int) -> Unit,
    onUpdateBg: (BackgroundConfig) -> Unit,
    onReanalyze: () -> Unit,
    onApplySuggestion: (SceneSuggestion) -> Unit,
) {
    val bg = state.project.background
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SectionCard("1 · Fuente de fondo") {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = onPickImage,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (bg.type == BackgroundType.IMAGE) VsColors.Accent else VsColors.Surface2,
                        contentColor = if (bg.type == BackgroundType.IMAGE) Color.Black else VsColors.TextPrimary,
                    ),
                    modifier = Modifier.weight(1f),
                ) { Text("Imagen") }
                Button(
                    onClick = onPickVideo,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (bg.type == BackgroundType.VIDEO) VsColors.Accent else VsColors.Surface2,
                        contentColor = if (bg.type == BackgroundType.VIDEO) Color.Black else VsColors.TextPrimary,
                    ),
                    modifier = Modifier.weight(1f),
                ) { Text("Vídeo (loop)") }
                OutlinedButton(
                    onClick = { onSolidColor(bg.solidColor) },
                    modifier = Modifier.weight(1f),
                ) { Text("Sólido") }
            }
            if (bg.type == BackgroundType.NONE) {
                ColorSwatchRow("Color de fondo", bg.solidColor) { onSolidColor(it) }
            }
        }

        if (bg.type != BackgroundType.NONE) {
            SectionCard("Encuadre y movimiento del fondo") {
                ParamSlider("Zoom", bg.zoom, 0.8f..2.5f) { onUpdateBg(bg.copy(zoom = it)) }
                ParamSlider("Pan horizontal", bg.panX, -1f..1f) { onUpdateBg(bg.copy(panX = it)) }
                ParamSlider("Pan vertical", bg.panY, -1f..1f) { onUpdateBg(bg.copy(panY = it)) }
                ParamSlider("Oscurecer fondo", bg.dim, 0f..0.85f) { onUpdateBg(bg.copy(dim = it)) }
                ToggleRow("Zoom / pan suave (Ken Burns)", bg.kenBurns) { onUpdateBg(bg.copy(kenBurns = it)) }
                if (bg.kenBurns) {
                    ParamSlider("Amplitud Ken Burns", bg.kenBurnsAmount, 0.02f..0.25f) {
                        onUpdateBg(bg.copy(kenBurnsAmount = it))
                    }
                    ParamSlider("Velocidad Ken Burns", bg.kenBurnsSpeed, 0.01f..0.2f) {
                        onUpdateBg(bg.copy(kenBurnsSpeed = it))
                    }
                }
            }
        }

        SectionCard("Reacción del fondo al beat") {
            ParamSlider("Pulso de escala", bg.beatPulse, 0f..1f) { onUpdateBg(bg.copy(beatPulse = it)) }
            ParamSlider("Vibración / shake", bg.beatShake, 0f..1f) { onUpdateBg(bg.copy(beatShake = it)) }
            ChipSelector(
                label = "Banda del pulso",
                options = listOf(FrequencyBand.SUB_BASS, FrequencyBand.BASS, FrequencyBand.MID, FrequencyBand.FULL),
                selected = bg.pulseBand,
                textOf = { it.label },
                onSelect = { onUpdateBg(bg.copy(pulseBand = it)) },
            )
        }

        SectionCard("Integración inteligente (IA / Visión)") {
            if (bg.type == BackgroundType.NONE) {
                Text(
                    "Carga una imagen o vídeo para detectar sujeto, horizonte, zonas oscuras y paleta automática.",
                    fontSize = 12.sp,
                    color = VsColors.TextMuted,
                )
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        if (state.visionAnalyzing) "Analizando escena con ML Kit…" else "Análisis de escena listo",
                        fontSize = 12.sp,
                        color = if (state.visionAnalyzing) VsColors.Accent else VsColors.TextPrimary,
                    )
                    TextButton(onClick = onReanalyze, enabled = !state.visionAnalyzing) {
                        Text("Reanalizar", color = VsColors.Accent)
                    }
                }
                if (state.visionAnalyzing) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = VsColors.Accent)
                }
                state.smartResult?.let { res ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("Paleta extraída:", fontSize = 11.sp, color = VsColors.TextMuted)
                        res.palette.forEach { col ->
                            Box(
                                modifier = Modifier
                                    .size(18.dp)
                                    .clip(CircleShape)
                                    .background(Color(col))
                                    .border(1.dp, VsColors.Border, CircleShape),
                            )
                        }
                        if (res.hasSubject) {
                            Text("• Sujeto detectado", fontSize = 11.sp, color = VsColors.Accent)
                        }
                        res.horizonY?.let { hy ->
                            Text("• Horizonte ${(hy * 100).toInt()}%", fontSize = 11.sp, color = VsColors.AccentAlt)
                        }
                    }

                    res.suggestions.forEach { sug ->
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(VsColors.Surface2)
                                .border(1.dp, VsColors.Border, RoundedCornerShape(10.dp))
                                .clickable { onApplySuggestion(sug) }
                                .padding(10.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(sug.title, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = VsColors.TextPrimary)
                                    Text(sug.description, fontSize = 11.sp, color = VsColors.TextMuted)
                                }
                                Spacer(Modifier.width(8.dp))
                                Text("+ Aplicar", fontSize = 12.sp, color = VsColors.Accent, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }
        }
    }
}

// =============================================================================
// 2. AUDIO Y RECORTE CON WAVEFORM
// =============================================================================

@Composable
fun AudioPanel(
    state: StudioUiState,
    onPickAudio: () -> Unit,
    onTrimChange: (Long, Long) -> Unit,
    onSeek: (Long) -> Unit,
    onChangeFft: (Int) -> Unit,
) {
    val audio = state.project.audio
    val durMs = state.analysis.durationMs.coerceAtLeast(1000L)
    val effEnd = if (audio.trimEndMs <= 0L || audio.trimEndMs > durMs) durMs else audio.trimEndMs
    val overview = remember(state.analysis) { state.analysis.overview(96) }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SectionCard("2 · Archivo de audio (MP3 / WAV / M4A / FLAC)") {
            Button(
                onClick = onPickAudio,
                colors = ButtonDefaults.buttonColors(containerColor = VsColors.Accent, contentColor = Color.Black),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(audio.displayName?.let { "Cambiar audio ($it)" } ?: "Cargar archivo de audio")
            }
            if (audio.uri == null) {
                Text(
                    "Actualmente reproduciendo ritmo demo a 120 BPM para vista previa instantánea.",
                    fontSize = 11.sp,
                    color = VsColors.TextMuted,
                )
            }
            if (state.audioAnalyzing) {
                Text("Analizando FFT y beats… ${(state.audioProgress * 100).toInt()}%", fontSize = 12.sp, color = VsColors.Accent)
                LinearProgressIndicator(progress = { state.audioProgress }, modifier = Modifier.fillMaxWidth(), color = VsColors.Accent)
            }
            state.audioError?.let { err ->
                Text(err, fontSize = 12.sp, color = VsColors.Pink)
            }
        }

        SectionCard("Recortar tramo (toca o arrastra los extremos)") {
            WaveformTrimBar(
                overview = overview,
                durationMs = durMs,
                trimStartMs = audio.trimStartMs,
                trimEndMs = effEnd,
                playheadMs = state.playheadMs,
                onTrimChange = onTrimChange,
                onSeek = onSeek,
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Inicio: ${formatTimeMs(audio.trimStartMs)}", fontSize = 11.sp, color = VsColors.AccentAlt)
                Text("Duración salida: ${formatTimeMs(effEnd - audio.trimStartMs)}", fontSize = 11.sp, color = VsColors.TextPrimary)
                Text("Fin: ${formatTimeMs(effEnd)}", fontSize = 11.sp, color = VsColors.Pink)
            }
            ParamSlider(
                label = "Inicio del tramo",
                value = audio.trimStartMs.toFloat(),
                range = 0f..(effEnd - 500L).coerceAtLeast(0L).toFloat(),
                onChange = { onTrimChange(it.toLong(), effEnd) },
                format = { formatTimeMs(it.toLong()) },
            )
            ParamSlider(
                label = "Fin del tramo",
                value = effEnd.toFloat(),
                range = (audio.trimStartMs + 500L).coerceAtMost(durMs).toFloat()..durMs.toFloat(),
                onChange = { onTrimChange(audio.trimStartMs, it.toLong()) },
                format = { formatTimeMs(it.toLong()) },
            )
        }

        SectionCard("Resolución espectral (FFT con ventana Hann)") {
            ChipSelector(
                options = listOf(2048, 4096),
                selected = audio.fftSize,
                textOf = { "$it muestras" },
                onSelect = onChangeFft,
            )
        }
    }
}

// =============================================================================
// 3. CAPAS APILABLES + INSPECTOR
// =============================================================================

@Composable
fun LayersPanel(
    state: StudioUiState,
    onSelectLayer: (String) -> Unit,
    onAddLayer: (Layer) -> Unit,
    onUpdateLayer: (String, (Layer) -> Layer) -> Unit,
    onMoveLayer: (String, Int) -> Unit,
    onDuplicateLayer: (String) -> Unit,
    onRemoveLayer: (String) -> Unit,
    onToggleFreeformDraw: () -> Unit,
    onPickLogo: () -> Unit,
    onPickParticleImage: (String) -> Unit,
) {
    val layers = state.project.layers
    val selected = state.project.layer(state.selectedLayerId) ?: layers.firstOrNull()

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SectionCard("3 · Capas apilables") {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Button(
                    onClick = { onAddLayer(SpectrumLayer()) },
                    colors = ButtonDefaults.buttonColors(containerColor = VsColors.Accent, contentColor = Color.Black),
                    modifier = Modifier.weight(1f),
                ) { Text("+ Espectro", fontSize = 12.sp) }
                Button(
                    onClick = { onAddLayer(LogoLayer()); onPickLogo() },
                    colors = ButtonDefaults.buttonColors(containerColor = VsColors.AccentAlt, contentColor = Color.White),
                    modifier = Modifier.weight(1f),
                ) { Text("+ Logo", fontSize = 12.sp) }
                Button(
                    onClick = { onAddLayer(ParticleLayer()) },
                    colors = ButtonDefaults.buttonColors(containerColor = VsColors.Pink, contentColor = Color.White),
                    modifier = Modifier.weight(1f),
                ) { Text("+ Partículas", fontSize = 12.sp) }
            }

            if (layers.isEmpty()) {
                Text("Sin capas activas. Añade un espectro, logo o partículas.", fontSize = 12.sp, color = VsColors.TextMuted)
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    layers.forEachIndexed { idx, l ->
                        val isSel = l.common.id == selected?.common?.id
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (isSel) VsColors.Accent.copy(alpha = 0.14f) else VsColors.Surface2)
                                .border(1.dp, if (isSel) VsColors.Accent else VsColors.Border, RoundedCornerShape(10.dp))
                                .clickable { onSelectLayer(l.common.id) }
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "${idx + 1}. ${l.common.name}",
                                fontSize = 13.sp,
                                fontWeight = if (isSel) FontWeight.Bold else FontWeight.Normal,
                                color = if (l.common.enabled) VsColors.TextPrimary else VsColors.TextMuted,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(onClick = {
                                onUpdateLayer(l.common.id) { cur -> cur.withCommon(cur.common.copy(enabled = !cur.common.enabled)) }
                            }) {
                                Text(if (l.common.enabled) "ON" else "OFF", fontSize = 11.sp, color = if (l.common.enabled) VsColors.Accent else VsColors.TextMuted)
                            }
                            TextButton(onClick = { onMoveLayer(l.common.id, -1) }) { Text("↑", fontSize = 13.sp) }
                            TextButton(onClick = { onMoveLayer(l.common.id, 1) }) { Text("↓", fontSize = 13.sp) }
                            TextButton(onClick = { onDuplicateLayer(l.common.id) }) { Text("+", fontSize = 13.sp) }
                            TextButton(onClick = { onRemoveLayer(l.common.id) }) { Text("✕", fontSize = 12.sp, color = VsColors.Pink) }
                        }
                    }
                }
            }
        }

        if (selected != null) {
            LayerInspector(
                layer = selected,
                drawingFreeform = state.drawingFreeform,
                hasSubjectMask = state.sceneAux.masks.isNotEmpty(),
                onToggleFreeformDraw = onToggleFreeformDraw,
                onPickLogo = onPickLogo,
                onPickParticleImage = onPickParticleImage,
                onChange = { updated -> onUpdateLayer(selected.common.id) { updated } },
            )
        }
    }
}

// =============================================================================
// 3B. EFECTOS GLOBALES
// =============================================================================

@Composable
fun EffectsPanel(
    fx: EffectsConfig,
    onChange: (EffectsConfig) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        EffectCard("Neón / Bloom", fx.bloom) { onChange(fx.copy(bloom = it)) }
        EffectCard("Aberración cromática", fx.chromatic) { onChange(fx.copy(chromatic = it)) }
        EffectCard("Glitch digital (RGB + bloques)", fx.glitch) { onChange(fx.copy(glitch = it)) }
        EffectCard("Cinta VHS (tracking + grano)", fx.vhs) { onChange(fx.copy(vhs = it)) }
        EffectCard("Vibración / Shake en beat", fx.shake) { onChange(fx.copy(shake = it)) }
        EffectCard("Flash en beat", fx.flash) { onChange(fx.copy(flash = it)) }
        EffectCard("Viñeta pulsante", fx.vignette) { onChange(fx.copy(vignette = it)) }
        EffectCard("Estelas / Trails", fx.trails) { onChange(fx.copy(trails = it)) }

        SectionCard("Reflejo / Espejo") {
            EffectBody(fx.mirror) { onChange(fx.copy(mirror = it)) }
            if (fx.mirror.enabled) {
                ChipSelector(
                    label = "Modo de espejo",
                    options = MirrorEffectMode.entries,
                    selected = fx.mirrorMode,
                    textOf = { it.label },
                    onSelect = { onChange(fx.copy(mirrorMode = it)) },
                )
            }
        }

        SectionCard("Caleidoscopio") {
            EffectBody(fx.kaleidoscope) { onChange(fx.copy(kaleidoscope = it)) }
            if (fx.kaleidoscope.enabled) {
                IntSlider("Segmentos", fx.kaleidoSegments, 3..16) { onChange(fx.copy(kaleidoSegments = it)) }
            }
        }
    }
}

@Composable
private fun EffectCard(title: String, p: EffectParam, onChange: (EffectParam) -> Unit) {
    SectionCard(title) {
        EffectBody(p, onChange)
    }
}

@Composable
private fun EffectBody(p: EffectParam, onChange: (EffectParam) -> Unit) {
    ToggleRow(if (p.enabled) "Activado" else "Desactivado", p.enabled) { onChange(p.copy(enabled = it)) }
    if (p.enabled) {
        ParamSlider("Intensidad", p.intensity, 0.05f..1.5f) { onChange(p.copy(intensity = it)) }
        ParamSlider("Reactividad al audio", p.reactivity, 0f..1f) { onChange(p.copy(reactivity = it)) }
        ChipSelector(
            label = "Banda",
            options = listOf(FrequencyBand.SUB_BASS, FrequencyBand.BASS, FrequencyBand.MID, FrequencyBand.TREBLE, FrequencyBand.FULL),
            selected = p.band,
            textOf = { it.label },
            onSelect = { onChange(p.copy(band = it)) },
        )
    }
}

// =============================================================================
// 4. FORMATO DE SALIDA
// =============================================================================

@Composable
fun FormatPanel(
    project: Project,
    onChangeFormat: (AspectPreset, Int, Int) -> Unit,
) {
    val fmt = project.format
    var cw by remember(fmt.customW) { mutableStateOf(fmt.customW.toString()) }
    var ch by remember(fmt.customH) { mutableStateOf(fmt.customH.toString()) }

    SectionCard("4 · Relación de aspecto") {
        ChipSelector(
            options = AspectPreset.entries,
            selected = fmt.aspect,
            textOf = { it.label },
            onSelect = { preset -> onChangeFormat(preset, fmt.customW, fmt.customH) },
        )
        if (fmt.aspect == AspectPreset.CUSTOM) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = cw,
                    onValueChange = {
                        cw = it.filter(Char::isDigit).take(4)
                        val w = cw.toIntOrNull()?.coerceIn(100, 4096) ?: fmt.customW
                        onChangeFormat(AspectPreset.CUSTOM, w, fmt.customH)
                    },
                    label = { Text("Ancho") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    value = ch,
                    onValueChange = {
                        ch = it.filter(Char::isDigit).take(4)
                        val h = ch.toIntOrNull()?.coerceIn(100, 4096) ?: fmt.customH
                        onChangeFormat(AspectPreset.CUSTOM, fmt.customW, h)
                    },
                    label = { Text("Alto") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
            }
        }
        val (w1080, h1080) = ExportSizes.sizeFor(fmt, ExportResolution.P1080)
        val (w4k, h4k) = ExportSizes.sizeFor(fmt, ExportResolution.P2160)
        Text(
            "Reencuadre instantáneo • 1080p: ${w1080}×${h1080} • 4K: ${w4k}×${h4k}",
            fontSize = 11.sp,
            color = VsColors.TextMuted,
        )
    }
}

// =============================================================================
// 5. EXPORTACIÓN OFFLINE HASTA 4K
// =============================================================================

@Composable
fun ExportPanel(
    state: StudioUiState,
    onUpdateExport: (ExportResolution, Int, VideoCodecType, Float) -> Unit,
    onStartExport: () -> Unit,
    onCancelExport: () -> Unit,
    onOpenVideo: (String) -> Unit,
) {
    val exp = state.project.export
    val caps = state.codecSupport
    val (resolvedW, resolvedH) = remember(state.project.format, exp) {
        CodecCapabilities.resolveExportSize(state.project.format, exp)
    }
    val (reqW, reqH) = ExportSizes.sizeFor(state.project.format, exp.resolution)
    val downgraded = resolvedW != reqW || resolvedH != reqH

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SectionCard("5 · Configuración de exportación (Render Offline)") {
            ChipSelector(
                label = "Resolución objetivo",
                options = ExportResolution.entries,
                selected = exp.resolution,
                textOf = { res ->
                    val ok = caps == null || res in caps.supportedResolutions
                    if (ok) res.label else "${res.label} (no hw)"
                },
                onSelect = { onUpdateExport(it, exp.fps, exp.codec, exp.quality) },
            )

            if (downgraded) {
                Text(
                    "Este dispositivo no soporta ${reqW}×${reqH} en ${exp.codec.label}. Se exportará a la mayor resolución soportada: ${resolvedW}×${resolvedH}.",
                    fontSize = 11.sp,
                    color = VsColors.Pink,
                )
            } else {
                Text(
                    "Resolución de salida: ${resolvedW}×${resolvedH} • Encoder: ${caps?.encoderName ?: "Estándar"}",
                    fontSize = 11.sp,
                    color = VsColors.Accent,
                )
            }

            ChipSelector(
                label = "Fotogramas por segundo (FPS)",
                options = listOf(30, 60),
                selected = exp.fps,
                textOf = { "$it fps" },
                onSelect = { onUpdateExport(exp.resolution, it, exp.codec, exp.quality) },
            )

            ChipSelector(
                label = "Códec de vídeo (+ Audio AAC)",
                options = VideoCodecType.entries,
                selected = exp.codec,
                textOf = { it.label },
                onSelect = { onUpdateExport(exp.resolution, exp.fps, it, exp.quality) },
            )

            ParamSlider(
                label = "Calidad / Bitrate",
                value = exp.quality,
                range = 0.6f..1.6f,
                format = { "${(it * 100).toInt()}%" },
            ) { onUpdateExport(exp.resolution, exp.fps, exp.codec, it) }
        }

        SectionCard("Renderizado y guardado en galería") {
            val ep = state.exportProgress
            if (ep.running) {
                Text(ep.statusText, fontSize = 12.sp, color = VsColors.Accent)
                LinearProgressIndicator(
                    progress = { ep.progress },
                    modifier = Modifier.fillMaxWidth().height(8.dp),
                    color = VsColors.Accent,
                )
                Text("${(ep.progress * 100).toInt()}%", fontSize = 12.sp, color = VsColors.TextPrimary)
                OutlinedButton(
                    onClick = onCancelExport,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Cancelar exportación", color = VsColors.Pink) }
            } else {
                Button(
                    onClick = onStartExport,
                    colors = ButtonDefaults.buttonColors(containerColor = VsColors.Accent, contentColor = Color.Black),
                    modifier = Modifier.fillMaxWidth().height(46.dp),
                ) {
                    Text("Exportar vídeo (${resolvedW}×${resolvedH} @ ${exp.fps}fps)", fontWeight = FontWeight.Bold)
                }

                ep.outputUri?.let { uriStr ->
                    Spacer(Modifier.height(4.dp))
                    Text("Guardado en Galería (Movies/VisualizerStudio)", fontSize = 12.sp, color = Color(0xFF00FF88))
                    OutlinedButton(onClick = { onOpenVideo(uriStr) }, modifier = Modifier.fillMaxWidth()) {
                        Text("Abrir vídeo exportado")
                    }
                }
                ep.error?.let { err ->
                    Text("Error en exportación: $err", fontSize = 12.sp, color = VsColors.Pink)
                }
            }
        }
    }
}

// =============================================================================
// 6. PRESETS Y PROYECTOS JSON
// =============================================================================

@Composable
fun PresetsPanel(
    state: StudioUiState,
    onApplyPreset: (StylePreset) -> Unit,
    onSaveCustomPreset: (String) -> Unit,
    onSaveProject: (String) -> Unit,
    onLoadProject: (String) -> Unit,
    onImportJson: () -> Unit,
    onExportJson: () -> Unit,
) {
    var presetName by remember { mutableStateOf("") }
    var projectName by remember(state.project.name) { mutableStateOf(state.project.name) }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SectionCard("10 estilos listos para usar") {
            BuiltInPresets.all.chunked(2).forEach { pair ->
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    pair.forEach { preset ->
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(10.dp))
                                .background(VsColors.Surface2)
                                .border(1.dp, VsColors.Border, RoundedCornerShape(10.dp))
                                .clickable { onApplyPreset(preset) }
                                .padding(10.dp),
                        ) {
                            Column {
                                Text(preset.name, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = VsColors.Accent)
                                Text(preset.description, fontSize = 11.sp, color = VsColors.TextMuted, maxLines = 2)
                            }
                        }
                    }
                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }

        SectionCard("Guardar estilo propio (JSON)") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = presetName,
                    onValueChange = { presetName = it },
                    label = { Text("Nombre del estilo") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                Button(onClick = { onSaveCustomPreset(presetName); presetName = "" }) {
                    Text("Guardar")
                }
            }
            state.customPresets.forEach { cp ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(VsColors.Surface2)
                        .clickable { onApplyPreset(cp) }
                        .padding(10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(cp.name, fontSize = 13.sp, color = VsColors.TextPrimary)
                    Text("Aplicar", fontSize = 12.sp, color = VsColors.Accent)
                }
            }
        }

        SectionCard("Proyectos guardados (JSON completo)") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = projectName,
                    onValueChange = { projectName = it },
                    label = { Text("Nombre del proyecto") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                Button(onClick = { onSaveProject(projectName) }) {
                    Text("Guardar")
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onImportJson, modifier = Modifier.weight(1f)) { Text("Importar JSON") }
                OutlinedButton(onClick = onExportJson, modifier = Modifier.weight(1f)) { Text("Exportar JSON") }
            }
            state.savedProjects.forEach { fn ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(VsColors.Surface2)
                        .clickable { onLoadProject(fn) }
                        .padding(10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(fn.removeSuffix(".json"), fontSize = 13.sp, color = VsColors.TextPrimary)
                    Text("Cargar", fontSize = 12.sp, color = VsColors.Accent)
                }
            }
        }
    }
}
