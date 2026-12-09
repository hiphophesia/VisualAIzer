package com.visualizerstudio.app.ui

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.visualizerstudio.app.EditorTab
import com.visualizerstudio.app.StudioViewModel
import com.visualizerstudio.app.ui.preview.VisualizerGlView
import kotlinx.coroutines.delay

@Composable
fun StudioScreen(
    vm: StudioViewModel,
    onPickImage: () -> Unit,
    onPickVideo: () -> Unit,
    onPickAudio: () -> Unit,
    onPickLogo: () -> Unit,
    onPickParticleImage: (String) -> Unit,
    onImportJson: () -> Unit,
    onExportJson: (String) -> Unit,
    onOpenVideo: (Uri) -> Unit,
) {
    val state by vm.state.collectAsState()
    val context = LocalContext.current

    // Ocultar banner de aviso automáticamente tras 3 s
    LaunchedEffect(state.statusBanner) {
        if (state.statusBanner != null) {
            delay(3000)
            vm.clearBanner()
        }
    }

    var glViewRef by remember { mutableStateOf<VisualizerGlView?>(null) }

    DisposableEffect(Unit) {
        onDispose { glViewRef?.releaseGl() }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(VsColors.Bg)
            .safeDrawingPadding(),
    ) {
        // Cabecera compacta
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Visualizer", fontSize = 17.sp, fontWeight = FontWeight.Bold, color = VsColors.TextPrimary)
                Text("Studio", fontSize = 17.sp, fontWeight = FontWeight.Bold, color = VsColors.Accent)
            }
            if (state.statusBanner != null) {
                Text(
                    state.statusBanner!!,
                    fontSize = 11.sp,
                    color = VsColors.Accent,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(VsColors.Surface2)
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                )
            } else {
                TextButton(onClick = { vm.selectTab(EditorTab.PRESETS) }) {
                    Text("Presets (${state.project.layers.size} capas)", fontSize = 12.sp, color = VsColors.Accent)
                }
            }
        }

        // Vista previa grande arriba con relación de aspecto adaptable al instante
        val ratio = state.project.format.ratio().coerceIn(0.35f, 3.0f)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(0.44f)
                .background(Color.Black)
                .padding(6.dp),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .then(
                        if (ratio >= 1f) Modifier.fillMaxWidth().aspectRatio(ratio, matchHeightConstraintsFirst = true)
                        else Modifier.fillMaxHeight().aspectRatio(ratio, matchHeightConstraintsFirst = false)
                    )
                    .clip(RoundedCornerShape(10.dp))
                    .border(
                        width = if (state.drawingFreeform) 2.dp else 1.dp,
                        color = if (state.drawingFreeform) VsColors.Pink else VsColors.Border,
                        shape = RoundedCornerShape(10.dp),
                    ),
            ) {
                AndroidView(
                    factory = { ctx ->
                        VisualizerGlView(
                            context = ctx,
                            getTimeSec = { vm.playback.currentTimeSec() },
                            onDragLayer = { dx, dy -> vm.onLayerDragged(dx, dy) },
                            onFreeformStroke = { pts -> vm.onFreeformStroke(pts) },
                        ).also { glViewRef = it }
                    },
                    update = { view ->
                        view.updateSceneState(
                            project = state.project,
                            analysis = state.analysis,
                            aux = state.sceneAux,
                            bgBitmap = state.bgBitmap,
                            isPlaying = state.isPlaying,
                            drawMode = state.drawingFreeform,
                        )
                    },
                    modifier = Modifier.fillMaxSize(),
                )

                if (state.drawingFreeform) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(8.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(VsColors.Pink.copy(alpha = 0.88f))
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                    ) {
                        Text(
                            "Dibuja con el dedo sobre la imagen para trazar el espectro",
                            fontSize = 11.sp,
                            color = Color.White,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
        }

        // Barra de reproducción sincronizada
        val startMs = state.project.audio.trimStartMs
        val endMs = vm.playback.effectiveEndMs().coerceAtLeast(startMs + 200L)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(VsColors.Surface1)
                .padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Button(
                onClick = { vm.togglePlay() },
                colors = ButtonDefaults.buttonColors(containerColor = VsColors.Accent, contentColor = Color.Black),
                modifier = Modifier.height(32.dp),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp, vertical = 0.dp),
            ) {
                Text(if (state.isPlaying) "Pausa" else "Play", fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.width(8.dp))
            Text(formatTimeMs(state.playheadMs), fontSize = 11.sp, color = VsColors.TextMuted)
            Slider(
                value = state.playheadMs.coerceIn(startMs, endMs).toFloat(),
                onValueChange = { vm.seekToMs(it.toLong()) },
                valueRange = startMs.toFloat()..endMs.toFloat(),
                modifier = Modifier.weight(1f).height(26.dp).padding(horizontal = 6.dp),
                colors = SliderDefaults.colors(
                    thumbColor = VsColors.Accent,
                    activeTrackColor = VsColors.Accent,
                    inactiveTrackColor = VsColors.Surface2,
                ),
            )
            Text(formatTimeMs(endMs), fontSize = 11.sp, color = VsColors.TextMuted)
        }

        // Pestañas del flujo (1 Fondo -> 2 Audio -> 3 Capas / Efectos -> 4 Formato -> 5 Exportar)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(VsColors.Surface1)
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 8.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            EditorTab.entries.forEach { tab ->
                val active = tab == state.activeTab
                val title = if (tab.step > 0 && tab != EditorTab.EFFECTS) "${tab.step}.${tab.label}" else tab.label
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (active) VsColors.Accent else VsColors.Surface2)
                        .border(1.dp, if (active) VsColors.Accent else VsColors.Border, RoundedCornerShape(10.dp))
                        .clickable { vm.selectTab(tab) }
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Text(
                        title,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (active) Color.Black else VsColors.TextPrimary,
                    )
                }
            }
        }

        // Panel inferior deslizable de ajustes
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(0.56f)
                .verticalScroll(rememberScrollState())
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            when (state.activeTab) {
                EditorTab.BACKGROUND -> BackgroundPanel(
                    state = state,
                    onPickImage = onPickImage,
                    onPickVideo = onPickVideo,
                    onSolidColor = { vm.setBackgroundNone(it) },
                    onUpdateBg = { bg -> vm.updateProject { it.copy(background = bg) } },
                    onReanalyze = { vm.reanalyzeBackground() },
                    onApplySuggestion = { sug -> vm.applySmartSuggestion(sug) },
                )

                EditorTab.AUDIO -> AudioPanel(
                    state = state,
                    onPickAudio = onPickAudio,
                    onTrimChange = { s, e ->
                        vm.updateProject { p -> p.copy(audio = p.audio.copy(trimStartMs = s, trimEndMs = e)) }
                    },
                    onSeek = { vm.seekToMs(it) },
                    onChangeFft = { vm.changeFftSize(it) },
                )

                EditorTab.LAYERS -> LayersPanel(
                    state = state,
                    onSelectLayer = { vm.selectLayer(it) },
                    onAddLayer = { vm.addLayer(it) },
                    onUpdateLayer = { id, fn -> vm.updateProject { it.updateLayer(id, fn) } },
                    onMoveLayer = { id, d -> vm.moveLayer(id, d) },
                    onDuplicateLayer = { vm.duplicateLayer(it) },
                    onRemoveLayer = { vm.removeLayer(it) },
                    onToggleFreeformDraw = { vm.setDrawingFreeform(!state.drawingFreeform) },
                    onPickLogo = onPickLogo,
                    onPickParticleImage = onPickParticleImage,
                )

                EditorTab.EFFECTS -> EffectsPanel(
                    fx = state.project.effects,
                    onChange = { fx -> vm.updateProject { it.copy(effects = fx) } },
                )

                EditorTab.FORMAT -> FormatPanel(
                    project = state.project,
                    onChangeFormat = { aspect, cw, ch ->
                        vm.updateProject { p -> p.copy(format = p.format.copy(aspect = aspect, customW = cw, customH = ch)) }
                    },
                )

                EditorTab.EXPORT -> ExportPanel(
                    state = state,
                    onUpdateExport = { res, fps, codec, qual ->
                        vm.updateProject { p ->
                            p.copy(export = p.export.copy(resolution = res, fps = fps, codec = codec, quality = qual))
                        }
                        vm.refreshCodecCapabilities()
                    },
                    onStartExport = { vm.startExport() },
                    onCancelExport = { vm.cancelExport() },
                    onOpenVideo = { uriStr -> onOpenVideo(Uri.parse(uriStr)) },
                )

                EditorTab.PRESETS -> PresetsPanel(
                    state = state,
                    onApplyPreset = { vm.applyPreset(it) },
                    onSaveCustomPreset = { vm.saveCustomPreset(it) },
                    onSaveProject = { vm.saveProject(it) },
                    onLoadProject = { vm.loadProject(it) },
                    onImportJson = onImportJson,
                    onExportJson = { onExportJson(state.project.name) },
                )
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}
