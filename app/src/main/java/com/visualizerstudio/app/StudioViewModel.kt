package com.visualizerstudio.app

import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.visualizerstudio.app.player.AudioPlaybackController
import com.visualizerstudio.audio.AudioAnalysis
import com.visualizerstudio.audio.AudioAnalyzer
import com.visualizerstudio.export.CodecCapabilities
import com.visualizerstudio.export.ExportBus
import com.visualizerstudio.export.ExportProgress
import com.visualizerstudio.export.ExportService
import com.visualizerstudio.model.BackgroundConfig
import com.visualizerstudio.model.BackgroundType
import com.visualizerstudio.model.BuiltInPresets
import com.visualizerstudio.model.Layer
import com.visualizerstudio.model.LogoLayer
import com.visualizerstudio.model.ParticleLayer
import com.visualizerstudio.model.Project
import com.visualizerstudio.model.ProjectJson
import com.visualizerstudio.model.SpectrumLayer
import com.visualizerstudio.model.SpectrumShape
import com.visualizerstudio.model.StylePreset
import com.visualizerstudio.model.newId
import com.visualizerstudio.render.SceneAux
import com.visualizerstudio.vision.SceneSuggestion
import com.visualizerstudio.vision.SmartAnalysisResult
import com.visualizerstudio.vision.SmartBackgroundAnalyzer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

enum class EditorTab(val step: Int, val label: String) {
    BACKGROUND(1, "Fondo"),
    AUDIO(2, "Audio"),
    LAYERS(3, "Capas"),
    EFFECTS(3, "Efectos"),
    FORMAT(4, "Formato"),
    EXPORT(5, "Exportar"),
    PRESETS(0, "Presets"),
}

data class StudioUiState(
    val project: Project = BuiltInPresets.all.first().applyTo(Project(name = "Mi Visualizer")),
    val selectedLayerId: String? = null,
    val activeTab: EditorTab = EditorTab.LAYERS,
    val analysis: AudioAnalysis = AudioAnalysis.EMPTY,
    val audioAnalyzing: Boolean = false,
    val audioProgress: Float = 0f,
    val audioError: String? = null,
    val bgBitmap: Bitmap? = null,
    val visionAnalyzing: Boolean = false,
    val smartResult: SmartAnalysisResult? = null,
    val sceneAux: SceneAux = SceneAux(),
    val isPlaying: Boolean = true,
    val playheadMs: Long = 0L,
    val drawingFreeform: Boolean = false,
    val customPresets: List<StylePreset> = emptyList(),
    val savedProjects: List<String> = emptyList(),
    val codecSupport: CodecCapabilities.CodecSupport? = null,
    val exportProgress: ExportProgress = ExportProgress(),
    val statusBanner: String? = null,
)

class StudioViewModel(app: Application) : AndroidViewModel(app) {

    private val ctx = app.applicationContext
    val playback = AudioPlaybackController(ctx)

    private val _state = MutableStateFlow(
        StudioUiState().let { initial ->
            initial.copy(selectedLayerId = initial.project.layers.firstOrNull()?.common?.id)
        }
    )
    val state: StateFlow<StudioUiState> = _state.asStateFlow()

    private var audioJob: Job? = null
    private var visionJob: Job? = null

    private val presetsDir = File(ctx.filesDir, "presets").apply { mkdirs() }
    private val projectsDir = File(ctx.filesDir, "projects").apply { mkdirs() }

    init {
        refreshSavedLists()
        refreshCodecCapabilities()

        // Calcular señal demo en segundo plano si aún no se cargó ningún audio
        viewModelScope.launch(Dispatchers.Default) {
            val demo = AudioAnalyzer.demo
            if (_state.value.project.audio.uri == null && _state.value.analysis === AudioAnalysis.EMPTY) {
                _state.value = _state.value.copy(analysis = demo)
            }
        }

        // Observar estado de exportación en ForegroundService
        viewModelScope.launch {
            ExportBus.state.collect { ep ->
                _state.value = _state.value.copy(exportProgress = ep)
            }
        }

        // Actualizar barra de tiempo en la UI suavemente (~15 Hz)
        viewModelScope.launch {
            while (isActive) {
                _state.value = _state.value.copy(playheadMs = playback.currentPositionMs())
                delay(65)
            }
        }
    }

    fun selectTab(tab: EditorTab) {
        _state.value = _state.value.copy(activeTab = tab)
        if (tab == EditorTab.EXPORT) refreshCodecCapabilities()
    }

    fun updateProject(transform: (Project) -> Project) {
        val next = transform(_state.value.project)
        val sel = _state.value.selectedLayerId
        val validSel = if (next.layer(sel) != null) sel else next.layers.firstOrNull()?.common?.id
        _state.value = _state.value.copy(project = next, selectedLayerId = validSel)
        playback.updateTrim(next.audio.trimStartMs, next.audio.trimEndMs, _state.value.analysis.durationMs)
    }

    fun selectLayer(id: String?) {
        _state.value = _state.value.copy(selectedLayerId = id, drawingFreeform = false)
    }

    fun togglePlay() {
        playback.togglePlay()
        _state.value = _state.value.copy(isPlaying = playback.isPlaying)
    }

    fun seekToMs(ms: Long) {
        playback.seekToMs(ms)
        _state.value = _state.value.copy(playheadMs = ms)
    }

    fun setDrawingFreeform(enabled: Boolean) {
        _state.value = _state.value.copy(drawingFreeform = enabled)
    }

    fun onLayerDragged(dx: Float, dy: Float) {
        val selId = _state.value.selectedLayerId ?: return
        updateProject { p ->
            p.updateLayer(selId) { l ->
                val tr = l.common.transform
                l.withCommon(
                    l.common.copy(
                        transform = tr.copy(
                            x = (tr.x + dx).coerceIn(0f, 1f),
                            y = (tr.y + dy).coerceIn(0f, 1f),
                        )
                    )
                )
            }
        }
    }

    fun onFreeformStroke(points: List<Float>) {
        val selId = _state.value.selectedLayerId ?: return
        updateProject { p ->
            p.updateLayer(selId) { l ->
                if (l is SpectrumLayer) {
                    l.copy(shape = SpectrumShape.FREEFORM, freeformPoints = points)
                } else l
            }
        }
    }

    // -------------------------------------------------------------------------
    // Carga de medios (Fondo + Audio + Logo + Imagen de partículas)
    // -------------------------------------------------------------------------

    fun setBackgroundNone(color: Int = _state.value.project.background.solidColor) {
        visionJob?.cancel()
        recycleBgBitmap(_state.value.bgBitmap)
        _state.value = _state.value.copy(
            bgBitmap = null,
            smartResult = null,
            sceneAux = SceneAux(),
        )
        updateProject { p -> p.copy(background = p.background.copy(type = BackgroundType.NONE, uri = null, solidColor = color)) }
    }

    fun loadBackgroundImage(uri: Uri) {
        persistUriPermission(uri)
        visionJob?.cancel()
        visionJob = viewModelScope.launch {
            _state.value = _state.value.copy(visionAnalyzing = true)
            val bmp = withContext(Dispatchers.IO) { decodeSampledBitmap(uri, 1920) }
            if (bmp == null) {
                _state.value = _state.value.copy(visionAnalyzing = false, statusBanner = "No se pudo abrir la imagen")
                return@launch
            }
            updateProject { p ->
                p.copy(background = p.background.copy(type = BackgroundType.IMAGE, uri = uri.toString()))
            }
            // C4: reciclar el bitmap anterior una vez decodificado el nuevo
            // (y antes de publicarlo). La vista previa descarta bitmaps
            // reciclados sin subirlos (ver VisualizerGlView), así que no hay
            // subida de un bitmap reciclado aunque un frame se cruce.
            recycleBgBitmap(_state.value.bgBitmap, keep = bmp)
            _state.value = _state.value.copy(bgBitmap = bmp)
            val res = SmartBackgroundAnalyzer.analyzeImage(ctx, bmp)
            _state.value = _state.value.copy(
                visionAnalyzing = false,
                smartResult = res,
                sceneAux = SmartBackgroundAnalyzer.toSceneAux(res),
            )
        }
    }

    fun loadBackgroundVideo(uri: Uri) {
        persistUriPermission(uri)
        visionJob?.cancel()
        // C4: el vídeo sustituye a la imagen de fondo; reciclar su bitmap.
        recycleBgBitmap(_state.value.bgBitmap)
        _state.value = _state.value.copy(bgBitmap = null, visionAnalyzing = true)
        updateProject { p ->
            p.copy(background = p.background.copy(type = BackgroundType.VIDEO, uri = uri.toString()))
        }
        visionJob = viewModelScope.launch {
            val res = SmartBackgroundAnalyzer.analyzeVideo(ctx, uri)
            _state.value = _state.value.copy(
                visionAnalyzing = false,
                smartResult = res,
                sceneAux = SmartBackgroundAnalyzer.toSceneAux(res),
            )
        }
    }

    fun reanalyzeBackground() {
        val bg = _state.value.project.background
        when (bg.type) {
            BackgroundType.IMAGE -> _state.value.bgBitmap?.let { bmp ->
                visionJob?.cancel()
                visionJob = viewModelScope.launch {
                    _state.value = _state.value.copy(visionAnalyzing = true)
                    val res = SmartBackgroundAnalyzer.analyzeImage(ctx, bmp)
                    _state.value = _state.value.copy(
                        visionAnalyzing = false,
                        smartResult = res,
                        sceneAux = SmartBackgroundAnalyzer.toSceneAux(res),
                    )
                }
            }
            BackgroundType.VIDEO -> bg.uri?.let { loadBackgroundVideo(Uri.parse(it)) }
            BackgroundType.NONE -> Unit
        }
    }

    fun applySmartSuggestion(suggestion: SceneSuggestion) {
        val newLayer = suggestion.layer.copy(
            common = suggestion.layer.common.copy(id = newId())
        )
        updateProject { p -> p.copy(layers = p.layers + newLayer) }
        _state.value = _state.value.copy(
            selectedLayerId = newLayer.common.id,
            activeTab = EditorTab.LAYERS,
            statusBanner = "Añadido: ${suggestion.title}",
        )
    }

    fun loadAudio(uri: Uri, fftSize: Int = _state.value.project.audio.fftSize) {
        persistUriPermission(uri)
        val name = queryDisplayName(uri) ?: "Audio"
        audioJob?.cancel()
        _state.value = _state.value.copy(audioAnalyzing = true, audioProgress = 0f, audioError = null)
        audioJob = viewModelScope.launch {
            try {
                val analysis = withContext(Dispatchers.IO) {
                    AudioAnalyzer.analyze(ctx, uri.toString(), fftSize, isCancelled = { false }) { prog ->
                        _state.value = _state.value.copy(audioProgress = prog)
                    }
                }
                playback.loadUri(uri.toString())
                playback.updateTrim(0L, analysis.durationMs, analysis.durationMs)
                updateProject { p ->
                    p.copy(
                        audio = p.audio.copy(
                            uri = uri.toString(),
                            displayName = name,
                            trimStartMs = 0L,
                            trimEndMs = analysis.durationMs,
                            fftSize = fftSize,
                        )
                    )
                }
                _state.value = _state.value.copy(
                    analysis = analysis,
                    audioAnalyzing = false,
                    audioProgress = 1f,
                    statusBanner = "Audio analizado (${analysis.frameCount} frames FFT)",
                )
            } catch (t: Throwable) {
                _state.value = _state.value.copy(
                    audioAnalyzing = false,
                    audioError = t.message ?: "Error decodificando el audio",
                )
            }
        }
    }

    fun changeFftSize(fftSize: Int) {
        val uri = _state.value.project.audio.uri
        if (uri != null) {
            loadAudio(Uri.parse(uri), fftSize)
        } else {
            updateProject { p -> p.copy(audio = p.audio.copy(fftSize = fftSize)) }
        }
    }

    fun loadLogoImage(uri: Uri) {
        persistUriPermission(uri)
        val sel = _state.value.project.layer(_state.value.selectedLayerId)
        if (sel is LogoLayer) {
            updateProject { p -> p.updateLayer(sel.common.id) { (it as LogoLayer).copy(uri = uri.toString()) } }
        } else {
            val layer = LogoLayer(uri = uri.toString())
            updateProject { p -> p.copy(layers = p.layers + layer) }
            selectLayer(layer.common.id)
        }
    }

    fun loadParticleImage(layerId: String, uri: Uri) {
        persistUriPermission(uri)
        // C2: comprobar el tipo como hace loadLogoImage, en vez de un cast
        // directo. El id puede estar obsoleto (la capa se eliminó o duplicó
        // mientras el selector estaba abierto y MainActivity
        // .pendingParticleLayerId quedó desfasado) y apuntar a una
        // SpectrumLayer/LogoLayer: antes eso lanzaba ClassCastException y
        // disparaba el manejador global de crashes.
        val layer = _state.value.project.layer(layerId)
        if (layer !is ParticleLayer) {
            Log.w("StudioViewModel", "loadParticleImage ignorado: la capa $layerId no es ParticleLayer (es ${layer?.javaClass?.simpleName ?: "inexistente"})")
            _state.value = _state.value.copy(
                statusBanner = "No se pudo asignar la imagen: la capa de partículas ya no existe o cambió de tipo",
            )
            return
        }
        updateProject { p ->
            p.updateLayer(layerId) { if (it is ParticleLayer) it.copy(imageUri = uri.toString()) else it }
        }
    }

    // -------------------------------------------------------------------------
    // Gestión de capas
    // -------------------------------------------------------------------------

    fun addLayer(layer: Layer) {
        val l = layer.withCommon(layer.common.copy(id = newId()))
        updateProject { p -> p.copy(layers = p.layers + l) }
        selectLayer(l.common.id)
    }

    fun duplicateLayer(id: String) {
        val src = _state.value.project.layer(id) ?: return
        val copy = src.withCommon(src.common.copy(id = newId(), name = "${src.common.name} (copia)"))
        updateProject { p -> p.copy(layers = p.layers + copy) }
        selectLayer(copy.common.id)
    }

    fun removeLayer(id: String) {
        updateProject { p -> p.copy(layers = p.layers.filterNot { it.common.id == id }) }
    }

    fun moveLayer(id: String, delta: Int) {
        val list = _state.value.project.layers.toMutableList()
        val idx = list.indexOfFirst { it.common.id == id }
        val next = (idx + delta).coerceIn(0, list.lastIndex)
        if (idx >= 0 && next != idx) {
            val item = list.removeAt(idx)
            list.add(next, item)
            updateProject { p -> p.copy(layers = list) }
        }
    }

    // -------------------------------------------------------------------------
    // Presets y Proyectos JSON
    // -------------------------------------------------------------------------

    fun applyPreset(preset: StylePreset) {
        updateProject { preset.applyTo(it) }
        _state.value = _state.value.copy(
            selectedLayerId = _state.value.project.layers.firstOrNull()?.common?.id,
            statusBanner = "Preset aplicado: ${preset.name}",
        )
    }

    fun saveCustomPreset(name: String) {
        val clean = name.trim().ifBlank { "Mi estilo" }
        val style = StylePreset.fromProject(clean, _state.value.project)
        val file = File(presetsDir, "${sanitizeName(clean)}_${System.currentTimeMillis()}.json")
        file.writeText(ProjectJson.encodeStyle(style))
        refreshSavedLists()
        _state.value = _state.value.copy(statusBanner = "Estilo guardado: $clean")
    }

    fun saveProject(name: String) {
        val clean = name.trim().ifBlank { "Proyecto" }
        updateProject { it.copy(name = clean) }
        val file = File(projectsDir, "${sanitizeName(clean)}.json")
        file.writeText(ProjectJson.encodeProject(_state.value.project))
        refreshSavedLists()
        _state.value = _state.value.copy(statusBanner = "Proyecto guardado: $clean")
    }

    fun loadProject(fileName: String) {
        val file = File(projectsDir, fileName)
        if (!file.exists()) return
        try {
            val loaded = ProjectJson.decodeProject(file.readText())
            applyLoadedProject(loaded)
        } catch (t: Throwable) {
            _state.value = _state.value.copy(statusBanner = "Error cargando proyecto: ${t.message}")
        }
    }

    fun importProjectJson(uri: Uri) {
        try {
            val text = ctx.contentResolver.openInputStream(uri)?.bufferedReader()?.readText() ?: return
            val loaded = ProjectJson.decodeProject(text)
            applyLoadedProject(loaded)
        } catch (t: Throwable) {
            _state.value = _state.value.copy(statusBanner = "JSON inválido: ${t.message}")
        }
    }

    fun exportProjectJson(uri: Uri) {
        try {
            ctx.contentResolver.openOutputStream(uri)?.bufferedWriter()?.use {
                it.write(ProjectJson.encodeProject(_state.value.project))
            }
            _state.value = _state.value.copy(statusBanner = "Proyecto JSON exportado")
        } catch (t: Throwable) {
            _state.value = _state.value.copy(statusBanner = "Error exportando JSON: ${t.message}")
        }
    }

    private fun applyLoadedProject(loaded: Project) {
        updateProject { loaded }
        _state.value = _state.value.copy(
            selectedLayerId = loaded.layers.firstOrNull()?.common?.id,
            statusBanner = "Proyecto cargado: ${loaded.name}",
        )
        when (loaded.background.type) {
            BackgroundType.IMAGE -> loaded.background.uri?.let { loadBackgroundImage(Uri.parse(it)) }
            BackgroundType.VIDEO -> loaded.background.uri?.let { loadBackgroundVideo(Uri.parse(it)) }
            BackgroundType.NONE -> setBackgroundNone(loaded.background.solidColor)
        }
        loaded.audio.uri?.let { loadAudio(Uri.parse(it), loaded.audio.fftSize) }
    }

    private fun refreshSavedLists() {
        val presets = presetsDir.listFiles { f -> f.extension == "json" }
            ?.sortedByDescending { it.lastModified() }
            ?.mapNotNull { try { ProjectJson.decodeStyle(it.readText()) } catch (_: Exception) { null } }
            ?: emptyList()
        val projs = projectsDir.listFiles { f -> f.extension == "json" }
            ?.sortedByDescending { it.lastModified() }
            ?.map { it.name }
            ?: emptyList()
        _state.value = _state.value.copy(customPresets = presets, savedProjects = projs)
    }

    // -------------------------------------------------------------------------
    // Exportación y capacidades de códec
    // -------------------------------------------------------------------------

    fun refreshCodecCapabilities() {
        val p = _state.value.project
        viewModelScope.launch(Dispatchers.Default) {
            val caps = CodecCapabilities.probe(p.format, p.export.fps, p.export.codec)
            _state.value = _state.value.copy(codecSupport = caps)
        }
    }

    fun startExport() {
        // Pausar reproducción en vivo para liberar decodificadores hardware durante la exportación
        if (playback.isPlaying) togglePlay()
        val s = _state.value
        ExportService.start(ctx, s.project, s.analysis, s.sceneAux)
    }

    fun cancelExport() {
        ExportBus.requestCancel()
    }

    fun clearBanner() {
        _state.value = _state.value.copy(statusBanner = null)
    }

    // -------------------------------------------------------------------------
    // Utilidades
    // -------------------------------------------------------------------------

    private fun persistUriPermission(uri: Uri) {
        try {
            ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: Exception) {}
    }

    private fun queryDisplayName(uri: Uri): String? {
        return try {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        } catch (_: Exception) { null }
    }

    private fun decodeSampledBitmap(uri: Uri, maxDim: Int): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / sample > maxDim * 2) sample *= 2
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
        } catch (_: Exception) { null }
    }

    private fun sanitizeName(s: String) = s.replace(Regex("[^A-Za-z0-9_-]"), "_").take(32)

    /**
     * C4: recicla un bitmap de fondo que deja de usarse. El ViewModel es el
     * único propietario de `bgBitmap`: la vista previa solo lo sube a textura
     * GL (copia los píxeles en `BackgroundRenderer.setImage`) y nunca lo
     * recicla. `keep` evita reciclar el bitmap que se acaba de publicar
     * cuando es el mismo objeto que el anterior.
     */
    private fun recycleBgBitmap(bitmap: Bitmap?, keep: Bitmap? = null) {
        if (bitmap == null || bitmap === keep || bitmap.isRecycled) return
        try {
            bitmap.recycle()
        } catch (_: Exception) {
            // Reciclar no debe tumbar nunca la UI; el GC lo recogerá igual.
        }
    }

    override fun onCleared() {
        // C4: liberar el bitmap de fondo al destruir el ViewModel.
        recycleBgBitmap(_state.value.bgBitmap)
        playback.release()
        super.onCleared()
    }
}
