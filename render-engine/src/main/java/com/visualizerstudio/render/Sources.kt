package com.visualizerstudio.render

import android.graphics.SurfaceTexture
import android.opengl.Matrix
import android.view.Surface
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Fuente de fondo basada en textura externa (vídeo). En la vista previa la
 * alimenta un MediaPlayer; en la exportación un decodificador MediaCodec frame a frame.
 * El renderer sólo ve la textura OES + su matriz de transformación.
 */
interface VideoBackgroundSource {
    val oesTexture: Int
    val videoWidth: Int
    val videoHeight: Int
    /** Matriz 4×4 de SurfaceTexture (mapea uv con y hacia arriba a coords de textura). */
    val stMatrix: FloatArray
    /** Tiempo del vídeo (s) del frame actualmente en la textura. */
    val currentTimeSec: Double
    /** Llamado en el hilo GL antes de dibujar: actualiza la textura si llegó un frame nuevo. */
    fun updateTexture()
}

/**
 * Envoltorio de SurfaceTexture creado en el hilo GL. Expone un [Surface] donde
 * escribe el productor (MediaPlayer / MediaCodec).
 */
class SurfaceTextureHolder(listener: ((SurfaceTextureHolder) -> Unit)? = null,
                           handler: android.os.Handler? = null) {
    val tex: Int = Gl.createOesTexture()
    val surfaceTexture = SurfaceTexture(tex)
    val surface = Surface(surfaceTexture)
    val matrix = FloatArray(16).also { Matrix.setIdentityM(it, 0) }
    private val frameAvailable = AtomicBoolean(false)
    private val lock = Object()

    init {
        val l = SurfaceTexture.OnFrameAvailableListener {
            synchronized(lock) {
                frameAvailable.set(true)
                lock.notifyAll()
            }
            listener?.invoke(this)
        }
        if (handler != null) surfaceTexture.setOnFrameAvailableListener(l, handler)
        else surfaceTexture.setOnFrameAvailableListener(l)
    }

    /** Hilo GL: aplica el último frame si lo hay. @return true si se actualizó. */
    fun updateIfAvailable(): Boolean {
        if (!frameAvailable.getAndSet(false)) return false
        surfaceTexture.updateTexImage()
        surfaceTexture.getTransformMatrix(matrix)
        return true
    }

    /** Bloquea hasta que llegue un frame (export). */
    fun awaitFrame(timeoutMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        synchronized(lock) {
            while (!frameAvailable.get()) {
                val left = deadline - System.currentTimeMillis()
                if (left <= 0) return false
                lock.wait(left)
            }
        }
        return true
    }

    fun release() {
        surface.release()
        surfaceTexture.release()
        Gl.deleteTexture(tex)
    }
}

/** Máscara de sujeto (0..255, fila 0 = arriba) en coordenadas de la imagen de fondo. */
class MaskFrame(val timeSec: Double, val width: Int, val height: Int, val data: ByteArray)

/**
 * Datos auxiliares de la escena calculados por el módulo de visión:
 * máscaras de segmentación (una para imagen, varias muestreadas para vídeo)
 * y paleta dominante del fondo.
 */
class SceneAux(
    val masks: List<MaskFrame> = emptyList(),
    /** Colores ARGB dominantes del fondo (de más a menos representativo). */
    val palette: IntArray = intArrayOf(),
) {
    fun maskAt(timeSec: Double): MaskFrame? {
        if (masks.isEmpty()) return null
        if (masks.size == 1) return masks[0]
        var best = masks[0]
        for (m in masks) if (kotlin.math.abs(m.timeSec - timeSec) < kotlin.math.abs(best.timeSec - timeSec)) best = m
        return best
    }
}
