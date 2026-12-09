package com.visualizerstudio.layers

import android.content.Context
import android.graphics.Bitmap
import android.opengl.GLES30
import com.visualizerstudio.audio.AudioAnalysis
import com.visualizerstudio.model.LogoLayer
import com.visualizerstudio.model.MaskType
import com.visualizerstudio.model.ParticleLayer
import com.visualizerstudio.model.Project
import com.visualizerstudio.model.SpectrumLayer
import com.visualizerstudio.render.BlurPipeline
import com.visualizerstudio.render.Fbo
import com.visualizerstudio.render.Geometry
import com.visualizerstudio.render.SceneAux
import com.visualizerstudio.render.VideoBackgroundSource

/**
 * Escena completa OpenGL ES 3.0 compartida entre la vista previa en tiempo real
 * y el exportador offline frame a frame.
 *
 * Debe crearse y usarse únicamente desde un único hilo con contexto GL activo.
 */
class VisualizerScene(context: Context) {

    private val geom = Geometry()
    private val blur = BlurPipeline()
    private val bgRenderer = BackgroundRenderer()
    private val spectrumRenderer = SpectrumRenderer()
    private val particleRenderer = ParticleRenderer(context)
    private val logoRenderer = LogoRenderer(context)
    private val compositor = CompositorAndEffects()
    private val reactor = AudioReactor()

    private var ping: Fbo? = null
    private var pong: Fbo? = null
    private var layerFbo: Fbo? = null
    private var fboW = 0
    private var fboH = 0

    private var lastTimeSec = -1.0

    fun setBackgroundImage(bitmap: Bitmap?) {
        bgRenderer.setImage(bitmap)
    }

    private fun ensureFbos(w: Int, h: Int) {
        if (w == fboW && h == fboH && ping != null) return
        releaseFbos()
        fboW = w
        fboH = h
        ping = Fbo(w, h)
        pong = Fbo(w, h)
        layerFbo = Fbo(w, h)
    }

    /**
     * Renderiza un fotograma completo en [targetFboId] (0 = pantalla / encoder Surface).
     *
     * @param timeSec tiempo de audio dentro de la pista analizada (incluye trimStart).
     */
    fun renderFrame(
        project: Project,
        analysis: AudioAnalysis,
        aux: SceneAux,
        videoBg: VideoBackgroundSource?,
        outW: Int,
        outH: Int,
        timeSec: Double,
        targetFboId: Int = 0,
    ) {
        if (outW <= 0 || outH <= 0) return
        ensureFbos(outW, outH)

        val dtSec = reactor.dt(lastTimeSec, timeSec)
        lastTimeSec = timeSec
        reactor.beginFrame(timeSec)

        val pingFbo = ping!!
        val pongFbo = pong!!
        val lFbo = layerFbo!!

        // 1. Fondo → ping
        val bgBeat = reactor.beatAt(analysis, timeSec, project.background.pulseBand, 0.2f)
        pingFbo.bind()
        val bgTransform = bgRenderer.render(
            geom = geom,
            bg = project.background,
            video = videoBg,
            outW = outW,
            outH = outH,
            timeSec = timeSec,
            beatStrength = bgBeat,
        )

        var currentIsPing = true

        // Subir máscara de sujeto si alguna capa la utiliza
        val needsSubjectMask = project.layers.any { it.common.enabled && it.common.mask.type == MaskType.BEHIND_SUBJECT }
        if (needsSubjectMask) {
            val bgTime = videoBg?.currentTimeSec ?: 0.0
            compositor.uploadMaskIfNeeded(aux.maskAt(bgTime))
        }

        // 2. Capas apilables sobre el fondo
        for (layer in project.layers) {
            if (!layer.common.enabled) continue

            lFbo.bind()
            lFbo.clear(0f, 0f, 0f, 0f)

            var glowAmount = 0f
            when (layer) {
                is SpectrumLayer -> {
                    spectrumRenderer.render(layer, analysis, reactor, aux, outW, outH, timeSec, dtSec)
                    glowAmount = layer.glow.coerceIn(0f, 2f)
                }
                is ParticleLayer -> {
                    particleRenderer.render(layer, analysis, reactor, aux, outW, outH, timeSec, dtSec)
                    glowAmount = layer.glow.coerceIn(0f, 2f)
                }
                is LogoLayer -> {
                    logoRenderer.render(geom, layer, analysis, reactor, outW, outH, timeSec, dtSec)
                    glowAmount = 0f // LogoRenderer ya incluye halo propio con uGlowColor
                }
            }

            val glowTex = if (glowAmount > 0.05f) {
                blur.blur(geom, lFbo.tex, outW, outH, threshold = 0f, spread = 1.0f)
            } else 0

            val srcFbo = if (currentIsPing) pingFbo else pongFbo
            val dstFbo = if (currentIsPing) pongFbo else pingFbo

            compositor.compositeLayer(
                geom = geom,
                baseTex = srcFbo.tex,
                layerTex = lFbo.tex,
                glowTex = glowTex,
                glowAmount = glowAmount,
                dstFbo = dstFbo,
                blend = layer.common.blend,
                mask = layer.common.mask,
                bgTransform = bgTransform,
                outW = outW,
                outH = outH,
            )
            currentIsPing = !currentIsPing
        }

        // 3. Efectos globales post-proceso → targetFboId
        compositor.applyGlobalEffects(
            geom = geom,
            blur = blur,
            ping = pingFbo,
            pong = pongFbo,
            srcIsPing = currentIsPing,
            targetFboId = targetFboId,
            outW = outW,
            outH = outH,
            fx = project.effects,
            analysis = analysis,
            reactor = reactor,
            timeSec = timeSec,
            dtSec = dtSec,
        )

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
    }

    private fun releaseFbos() {
        ping?.release(); pong?.release(); layerFbo?.release()
        ping = null; pong = null; layerFbo = null
    }

    fun release() {
        releaseFbos()
        compositor.release()
        logoRenderer.release()
        particleRenderer.release()
        spectrumRenderer.release()
        bgRenderer.release()
        blur.release()
        geom.release()
    }
}
