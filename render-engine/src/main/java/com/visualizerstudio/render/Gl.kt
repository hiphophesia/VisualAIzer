package com.visualizerstudio.render

import android.graphics.Bitmap
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.opengl.GLUtils
import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/** Utilidades OpenGL ES 3.0. Todas las funciones deben llamarse en el hilo GL. */
object Gl {
    private const val TAG = "VS-GL"

    fun check(op: String) {
        var err = GLES30.glGetError()
        while (err != GLES30.GL_NO_ERROR) {
            Log.e(TAG, "$op: glError 0x${Integer.toHexString(err)}")
            err = GLES30.glGetError()
        }
    }

    fun compile(type: Int, src: String): Int {
        val s = GLES30.glCreateShader(type)
        GLES30.glShaderSource(s, src)
        GLES30.glCompileShader(s)
        val ok = IntArray(1)
        GLES30.glGetShaderiv(s, GLES30.GL_COMPILE_STATUS, ok, 0)
        if (ok[0] == 0) {
            val log = GLES30.glGetShaderInfoLog(s)
            GLES30.glDeleteShader(s)
            throw RuntimeException("Error compilando shader: $log\n${numbered(src)}")
        }
        return s
    }

    fun link(vs: String, fs: String): Int {
        val v = compile(GLES30.GL_VERTEX_SHADER, vs)
        val f = compile(GLES30.GL_FRAGMENT_SHADER, fs)
        val p = GLES30.glCreateProgram()
        GLES30.glAttachShader(p, v)
        GLES30.glAttachShader(p, f)
        GLES30.glLinkProgram(p)
        val ok = IntArray(1)
        GLES30.glGetProgramiv(p, GLES30.GL_LINK_STATUS, ok, 0)
        GLES30.glDeleteShader(v)
        GLES30.glDeleteShader(f)
        if (ok[0] == 0) {
            val log = GLES30.glGetProgramInfoLog(p)
            GLES30.glDeleteProgram(p)
            throw RuntimeException("Error enlazando programa: $log")
        }
        return p
    }

    private fun numbered(src: String) = src.lines().mapIndexed { i, l -> "${i + 1}: $l" }.joinToString("\n")

    fun genTexture(): Int = IntArray(1).also { GLES30.glGenTextures(1, it, 0) }[0]

    fun deleteTexture(id: Int) { if (id != 0) GLES30.glDeleteTextures(1, intArrayOf(id), 0) }

    /** Textura 2D vacía. */
    fun createTexture(w: Int, h: Int, internal: Int = GLES30.GL_RGBA8, format: Int = GLES30.GL_RGBA,
                      type: Int = GLES30.GL_UNSIGNED_BYTE, filter: Int = GLES30.GL_LINEAR,
                      wrap: Int = GLES30.GL_CLAMP_TO_EDGE): Int {
        val t = genTexture()
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, t)
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, internal, w, h, 0, format, type, null)
        setParams(GLES30.GL_TEXTURE_2D, filter, wrap)
        return t
    }

    fun setParams(target: Int, filter: Int, wrap: Int) {
        GLES30.glTexParameteri(target, GLES30.GL_TEXTURE_MIN_FILTER, filter)
        GLES30.glTexParameteri(target, GLES30.GL_TEXTURE_MAG_FILTER, if (filter == GLES30.GL_LINEAR_MIPMAP_LINEAR) GLES30.GL_LINEAR else filter)
        GLES30.glTexParameteri(target, GLES30.GL_TEXTURE_WRAP_S, wrap)
        GLES30.glTexParameteri(target, GLES30.GL_TEXTURE_WRAP_T, wrap)
    }

    /** Sube un Bitmap (premultiplicado, fila 0 = arriba) a una textura con mipmaps. */
    fun uploadBitmap(bmp: Bitmap, wrap: Int = GLES30.GL_CLAMP_TO_EDGE, mipmaps: Boolean = true): Int {
        val t = genTexture()
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, t)
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bmp, 0)
        if (mipmaps) GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
        setParams(GLES30.GL_TEXTURE_2D, if (mipmaps) GLES30.GL_LINEAR_MIPMAP_LINEAR else GLES30.GL_LINEAR, wrap)
        check("uploadBitmap")
        return t
    }

    fun createOesTexture(): Int {
        val t = genTexture()
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, t)
        setParams(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_LINEAR, GLES30.GL_CLAMP_TO_EDGE)
        return t
    }

    fun floatBuffer(data: FloatArray): FloatBuffer =
        ByteBuffer.allocateDirect(data.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(data); position(0) }

    fun byteBuffer(size: Int): ByteBuffer = ByteBuffer.allocateDirect(size).order(ByteOrder.nativeOrder())

    fun maxTextureSize(): Int = IntArray(1).also { GLES30.glGetIntegerv(GLES30.GL_MAX_TEXTURE_SIZE, it, 0) }[0]

    /** Blending premultiplicado (src ya multiplicado por alpha). */
    fun blendPremultiplied() {
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendEquation(GLES30.GL_FUNC_ADD)
        GLES30.glBlendFuncSeparate(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA, GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
    }

    fun noBlend() = GLES30.glDisable(GLES30.GL_BLEND)
}

/** Programa GLSL con caché de uniforms por nombre. */
class ShaderProgram(vs: String, fs: String) {
    val id: Int = Gl.link(vs, fs)
    private val locs = HashMap<String, Int>()

    fun use() = GLES30.glUseProgram(id)
    fun loc(name: String): Int = locs.getOrPut(name) { GLES30.glGetUniformLocation(id, name) }

    fun set1f(n: String, v: Float) = GLES30.glUniform1f(loc(n), v)
    fun set2f(n: String, a: Float, b: Float) = GLES30.glUniform2f(loc(n), a, b)
    fun set3f(n: String, a: Float, b: Float, c: Float) = GLES30.glUniform3f(loc(n), a, b, c)
    fun set4f(n: String, a: Float, b: Float, c: Float, d: Float) = GLES30.glUniform4f(loc(n), a, b, c, d)
    fun set1i(n: String, v: Int) = GLES30.glUniform1i(loc(n), v)
    fun setMat3(n: String, m: FloatArray) = GLES30.glUniformMatrix3fv(loc(n), 1, false, m, 0)
    fun setMat4(n: String, m: FloatArray) = GLES30.glUniformMatrix4fv(loc(n), 1, false, m, 0)
    fun set1fv(n: String, v: FloatArray, count: Int = v.size) = GLES30.glUniform1fv(loc(n), count, v, 0)

    /** Color ARGB → vec3 lineal (sin gamma, suficiente para UI). */
    fun setColor(n: String, argb: Int) = set3f(
        n, ((argb shr 16) and 0xFF) / 255f, ((argb shr 8) and 0xFF) / 255f, (argb and 0xFF) / 255f,
    )

    fun bindTexture(n: String, unit: Int, tex: Int, target: Int = GLES30.GL_TEXTURE_2D) {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit)
        GLES30.glBindTexture(target, tex)
        set1i(n, unit)
    }

    fun release() = GLES30.glDeleteProgram(id)
}

/** Framebuffer con textura de color. */
class Fbo(val width: Int, val height: Int, internal: Int = GLES30.GL_RGBA8) {
    val tex: Int = Gl.createTexture(width, height, internal)
    val fbo: Int = IntArray(1).also { GLES30.glGenFramebuffers(1, it, 0) }[0]

    init {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo)
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, tex, 0)
        val st = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        if (st != GLES30.GL_FRAMEBUFFER_COMPLETE) throw RuntimeException("FBO incompleto ${width}x$height: 0x${Integer.toHexString(st)}")
    }

    fun bind() {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo)
        GLES30.glViewport(0, 0, width, height)
    }

    fun clear(r: Float = 0f, g: Float = 0f, b: Float = 0f, a: Float = 0f) {
        GLES30.glClearColor(r, g, b, a)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
    }

    fun release() {
        GLES30.glDeleteFramebuffers(1, intArrayOf(fbo), 0)
        Gl.deleteTexture(tex)
    }
}

/**
 * Geometría compartida:
 *  - [drawFullscreen]: quad −1..1 en el atributo 0 (para pases a pantalla completa).
 *  - [drawUnitInstanced]: quad 0..1 en el atributo 0, instanciado (barras, partículas…).
 */
class Geometry {
    private val vaoFull: Int
    private val vaoUnit: Int
    private val vbos = IntArray(2)

    init {
        val vaos = IntArray(2)
        GLES30.glGenVertexArrays(2, vaos, 0)
        GLES30.glGenBuffers(2, vbos, 0)
        vaoFull = vaos[0]; vaoUnit = vaos[1]
        setup(vaoFull, vbos[0], floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f))
        setup(vaoUnit, vbos[1], floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f))
    }

    private fun setup(vao: Int, vbo: Int, data: FloatArray) {
        GLES30.glBindVertexArray(vao)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, data.size * 4, Gl.floatBuffer(data), GLES30.GL_STATIC_DRAW)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 8, 0)
        GLES30.glBindVertexArray(0)
    }

    fun drawFullscreen() {
        GLES30.glBindVertexArray(vaoFull)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        GLES30.glBindVertexArray(0)
    }

    fun drawUnitInstanced(instances: Int) {
        if (instances <= 0) return
        GLES30.glBindVertexArray(vaoUnit)
        GLES30.glDrawArraysInstanced(GLES30.GL_TRIANGLE_STRIP, 0, 4, instances)
        GLES30.glBindVertexArray(0)
    }

    fun release() {
        GLES30.glDeleteVertexArrays(2, intArrayOf(vaoFull, vaoUnit), 0)
        GLES30.glDeleteBuffers(2, vbos, 0)
    }
}
