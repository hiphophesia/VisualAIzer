package com.visualizerstudio.app.ui.preview

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaPlayer
import android.net.Uri
import android.opengl.GLSurfaceView
import android.view.MotionEvent
import com.visualizerstudio.audio.AudioAnalysis
import com.visualizerstudio.audio.AudioAnalyzer
import com.visualizerstudio.layers.VisualizerScene
import com.visualizerstudio.model.BackgroundType
import com.visualizerstudio.model.ExportSizes
import com.visualizerstudio.model.Project
import com.visualizerstudio.render.SceneAux
import com.visualizerstudio.render.SurfaceTextureHolder
import com.visualizerstudio.render.VideoBackgroundSource
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/**
 * Fuente de vídeo de fondo para la vista previa en tiempo real:
 * conecta un [MediaPlayer] silencioso en bucle a un [SurfaceTextureHolder].
 */
private class PreviewVideoSource(private val context: Context) : VideoBackgroundSource {
    private var holder: SurfaceTextureHolder? = null
    private var mp: MediaPlayer? = null
    private var currentUri: String? = null

    override val oesTexture: Int get() = holder?.tex ?: 0
    override var videoWidth: Int = 1280
        private set
    override var videoHeight: Int = 720
        private set
    override val stMatrix: FloatArray get() = holder?.matrix ?: FloatArray(16)
    override var currentTimeSec: Double = 0.0
        private set

    fun initOnGlThread() {
        holder = SurfaceTextureHolder()
        currentUri?.let { attachPlayer(it) }
    }

    fun setVideoUri(uriStr: String?) {
        if (uriStr == currentUri) return
        currentUri = uriStr
        releasePlayer()
        if (!uriStr.isNullOrBlank() && holder != null) {
            attachPlayer(uriStr)
        }
    }

    private fun attachPlayer(uriStr: String) {
        val h = holder ?: return
        try {
            val player = MediaPlayer().apply {
                setDataSource(context, Uri.parse(uriStr))
                setSurface(h.surface)
                setVolume(0f, 0f)
                isLooping = true
                setOnVideoSizeChangedListener { _, w, height ->
                    if (w > 0 && height > 0) {
                        this@PreviewVideoSource.videoWidth = w
                        this@PreviewVideoSource.videoHeight = height
                    }
                }
                setOnPreparedListener { p ->
                    if (p.videoWidth > 0) this@PreviewVideoSource.videoWidth = p.videoWidth
                    if (p.videoHeight > 0) this@PreviewVideoSource.videoHeight = p.videoHeight
                    p.start()
                }
                prepareAsync()
            }
            mp = player
        } catch (_: Exception) {
            releasePlayer()
        }
    }

    fun setPlaying(play: Boolean) {
        val p = mp ?: return
        try {
            if (play && !p.isPlaying) p.start()
            else if (!play && p.isPlaying) p.pause()
        } catch (_: Exception) {}
    }

    override fun updateTexture() {
        holder?.updateIfAvailable()
        mp?.let {
            try {
                currentTimeSec = it.currentPosition / 1000.0
            } catch (_: Exception) {}
        }
    }

    private fun releasePlayer() {
        try { mp?.stop() } catch (_: Exception) {}
        try { mp?.release() } catch (_: Exception) {}
        mp = null
    }

    fun releaseOnGlThread() {
        releasePlayer()
        holder?.release()
        holder = null
    }
}

/**
 * Vista previa OpenGL ES 3.0 en tiempo real.
 *
 * Optimización de rendimiento: fija el buffer interno a un máximo de 640px
 * en el lado corto (vía `SurfaceHolder.setFixedSize`) manteniendo el aspect
 * ratio del proyecto, logrando 30-60 fps fluidos en gama media.
 */
class VisualizerGlView(
    context: Context,
    private val getTimeSec: () -> Double,
    private val onDragLayer: (dxNorm: Float, dyNorm: Float) -> Unit,
    private val onFreeformStroke: (pointsNorm: List<Float>) -> Unit,
) : GLSurfaceView(context) {

    @Volatile var project: Project = Project()
    @Volatile var analysis: AudioAnalysis = AudioAnalysis.EMPTY
    @Volatile var aux: SceneAux = SceneAux()
    @Volatile var drawFreeformMode: Boolean = false

    // C4: la vista NO es propietaria de este bitmap (lo es StudioViewModel,
    // que lo recicla al sustituirlo). Aquí solo se guarda la referencia hasta
    // que el hilo GL la sube a textura; nunca se recicla desde esta clase,
    // porque el ViewModel puede seguir usándolo (p. ej. reanalyzeBackground)
    // y un doble recycle / uso tras recycle tumbaría el hilo GL.
    @Volatile private var pendingBgBitmap: Bitmap? = null
    @Volatile private var bgBitmapDirty = false
    private var renderW = 540
    private var renderH = 960
    private var lastRatio = -1f

    private val videoSource = PreviewVideoSource(context)
    private var scene: VisualizerScene? = null

    private val strokePoints = ArrayList<Float>()
    private var lastTouchX = 0f
    private var lastTouchY = 0f

    init {
        setEGLContextClientVersion(3)
        preserveEGLContextOnPause = true
        setRenderer(object : Renderer {
            override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
                scene = VisualizerScene(context)
                videoSource.initOnGlThread()
                bgBitmapDirty = true
            }

            override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
                renderW = width.coerceAtLeast(64)
                renderH = height.coerceAtLeast(64)
            }

            override fun onDrawFrame(gl: GL10?) {
                val sc = scene ?: return
                val proj = project
                if (bgBitmapDirty) {
                    bgBitmapDirty = false
                    // Consumir en el hilo GL y soltar la referencia: la subida
                    // a textura copia los píxeles, no hace falta retenerla.
                    val pending = pendingBgBitmap
                    pendingBgBitmap = null
                    if (pending == null || !pending.isRecycled) {
                        sc.setBackgroundImage(pending)
                    }
                    // Si el ViewModel ya recicló este bitmap (C4) antes de
                    // que el hilo GL lo consumiera, se descarta sin subirlo:
                    // la textura anterior se conserva hasta que llegue el
                    // bitmap nuevo; subir un bitmap reciclado lanzaría.
                }
                val vSrc = if (proj.background.type == BackgroundType.VIDEO) {
                    videoSource.setVideoUri(proj.background.uri)
                    videoSource
                } else {
                    videoSource.setVideoUri(null)
                    null
                }
                sc.renderFrame(
                    project = proj,
                    analysis = analysis,
                    aux = aux,
                    videoBg = vSrc,
                    outW = renderW,
                    outH = renderH,
                    timeSec = getTimeSec(),
                    targetFboId = 0,
                )
            }
        })
        renderMode = RENDERMODE_CONTINUOUSLY
    }

    fun updateSceneState(
        project: Project,
        analysis: AudioAnalysis,
        aux: SceneAux,
        bgBitmap: Bitmap?,
        isPlaying: Boolean,
        drawMode: Boolean,
    ) {
        this.project = project
        this.analysis = analysis
        this.aux = aux
        this.drawFreeformMode = drawMode
        videoSource.setPlaying(isPlaying)

        // Un bitmap reciclado nunca se entrega al hilo GL: el ViewModel lo
        // recicla al sustituirlo (C4) y la subida a textura lo rechazaría.
        val bitmap = if (bgBitmap?.isRecycled == true) null else bgBitmap
        if (bitmap !== pendingBgBitmap) {
            pendingBgBitmap = bitmap
            bgBitmapDirty = true
        }

        val ratio = project.format.ratio()
        if (kotlin.math.abs(ratio - lastRatio) > 0.005f) {
            lastRatio = ratio
            val (pw, ph) = ExportSizes.previewSize(ratio, maxShort = 600)
            post {
                holder.setFixedSize(pw, ph)
                requestLayout()
            }
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val w = width.coerceAtLeast(1).toFloat()
        val h = height.coerceAtLeast(1).toFloat()
        val nx = (event.x / w).coerceIn(0f, 1f)
        val ny = (event.y / h).coerceIn(0f, 1f)

        if (drawFreeformMode) {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    strokePoints.clear()
                    strokePoints.add(nx); strokePoints.add(ny)
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
                MotionEvent.ACTION_MOVE -> {
                    val lx = strokePoints[strokePoints.size - 2]
                    val ly = strokePoints[strokePoints.size - 1]
                    if (kotlin.math.hypot(nx - lx, ny - ly) > 0.015f) {
                        strokePoints.add(nx); strokePoints.add(ny)
                        onFreeformStroke(strokePoints.toList())
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (strokePoints.size >= 4) onFreeformStroke(strokePoints.toList())
                    parent?.requestDisallowInterceptTouchEvent(false)
                }
            }
            return true
        }

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastTouchX = nx
                lastTouchY = ny
                parent?.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = nx - lastTouchX
                val dy = ny - lastTouchY
                lastTouchX = nx
                lastTouchY = ny
                onDragLayer(dx, dy)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
            }
        }
        return true
    }

    fun releaseGl() {
        queueEvent {
            // C4: soltar en el hilo GL la referencia pendiente, sin reciclar:
            // el bitmap sigue siendo propiedad del ViewModel.
            pendingBgBitmap = null
            bgBitmapDirty = false
            videoSource.releaseOnGlThread()
            scene?.release()
            scene = null
        }
    }
}
