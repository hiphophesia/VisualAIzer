package com.visualizerstudio.render

import android.opengl.GLES30

/** Shaders GLSL ES 3.00 compartidos por todo el motor. */
object CommonShaders {

    /** Vertex shader de pantalla completa: vUv en 0..1 con origen abajo-izquierda. */
    const val FULLSCREEN_VS = """#version 300 es
layout(location = 0) in vec2 aPos;
out vec2 vUv;
void main() {
    vUv = aPos * 0.5 + 0.5;
    gl_Position = vec4(aPos, 0.0, 1.0);
}
"""

    const val COPY_FS = """#version 300 es
precision mediump float;
in vec2 vUv;
uniform sampler2D uTex;
out vec4 fragColor;
void main() { fragColor = texture(uTex, vUv); }
"""

    /** Downsample 4-tap con umbral opcional (prefiltro de bloom). */
    const val DOWNSAMPLE_FS = """#version 300 es
precision mediump float;
in vec2 vUv;
uniform sampler2D uTex;
uniform vec2 uTexel;
uniform float uThreshold;
out vec4 fragColor;
void main() {
    vec3 c = texture(uTex, vUv + uTexel * vec2(-0.5, -0.5)).rgb
           + texture(uTex, vUv + uTexel * vec2( 0.5, -0.5)).rgb
           + texture(uTex, vUv + uTexel * vec2(-0.5,  0.5)).rgb
           + texture(uTex, vUv + uTexel * vec2( 0.5,  0.5)).rgb;
    c *= 0.25;
    if (uThreshold > 0.0) {
        float br = max(c.r, max(c.g, c.b));
        float soft = clamp(br - uThreshold + 0.1, 0.0, 0.2);
        soft = soft * soft / 0.8;
        float k = max(soft, br - uThreshold) / max(br, 1e-4);
        c *= k;
    }
    fragColor = vec4(c, 1.0);
}
"""

    /** Gaussiana separable de 9 taps optimizada con muestreo lineal (5 lecturas). */
    const val BLUR_FS = """#version 300 es
precision mediump float;
in vec2 vUv;
uniform sampler2D uTex;
uniform vec2 uDir;
out vec4 fragColor;
void main() {
    vec3 c = texture(uTex, vUv).rgb * 0.2270270270;
    c += texture(uTex, vUv + uDir * 1.3846153846).rgb * 0.3162162162;
    c += texture(uTex, vUv - uDir * 1.3846153846).rgb * 0.3162162162;
    c += texture(uTex, vUv + uDir * 3.2307692308).rgb * 0.0702702703;
    c += texture(uTex, vUv - uDir * 3.2307692308).rgb * 0.0702702703;
    fragColor = vec4(c, 1.0);
}
"""

    /** Funciones de color compartidas (espectros y partículas). */
    const val COLOR_FUNCS = """
uniform int uColorMode;
uniform vec3 uC1;
uniform vec3 uC2;
uniform vec3 uC3;
uniform float uTime;
uniform float uRainbowSpeed;
uniform int uAlongHeight;

vec3 hsv2rgb(vec3 c) {
    vec4 K = vec4(1.0, 2.0 / 3.0, 1.0 / 3.0, 3.0);
    vec3 p = abs(fract(c.xxx + K.xyz) * 6.0 - K.www);
    return c.z * mix(K.xxx, clamp(p - K.xxx, 0.0, 1.0), c.y);
}

vec3 grad3(float t) {
    t = clamp(t, 0.0, 1.0);
    return t < 0.5 ? mix(uC1, uC2, t * 2.0) : mix(uC2, uC3, t * 2.0 - 1.0);
}

// mode: 0 sólido, 1 degradado, 2 arcoíris, 3 del fondo (paleta en uC1..3), 4 por intensidad
vec3 layerColor(float idx, float ht, float val) {
    if (uColorMode == 0) return uC1;
    if (uColorMode == 2) return hsv2rgb(vec3(fract(idx + uTime * uRainbowSpeed), 0.85, 1.0));
    if (uColorMode == 4) return grad3(clamp(val, 0.0, 1.0));
    return grad3(uAlongHeight == 1 ? ht : idx);
}
"""
}

/** Copia una textura al framebuffer actualmente enlazado. */
class Blitter {
    private val prog = ShaderProgram(CommonShaders.FULLSCREEN_VS, CommonShaders.COPY_FS)

    fun blit(geom: Geometry, tex: Int) {
        Gl.noBlend()
        prog.use()
        prog.bindTexture("uTex", 0, tex)
        geom.drawFullscreen()
    }

    fun release() = prog.release()
}

/**
 * Blur a 1/4 de resolución (glow por capa y bloom). Reutiliza sus FBOs mientras
 * el tamaño de entrada no cambie.
 */
class BlurPipeline {
    private val down = ShaderProgram(CommonShaders.FULLSCREEN_VS, CommonShaders.DOWNSAMPLE_FS)
    private val blur = ShaderProgram(CommonShaders.FULLSCREEN_VS, CommonShaders.BLUR_FS)
    private var half: Fbo? = null
    private var q1: Fbo? = null
    private var q2: Fbo? = null
    private var srcW = 0
    private var srcH = 0

    private fun ensure(w: Int, h: Int) {
        if (w == srcW && h == srcH && half != null) return
        releaseFbos()
        srcW = w; srcH = h
        half = Fbo(maxOf(1, w / 2), maxOf(1, h / 2))
        q1 = Fbo(maxOf(1, w / 4), maxOf(1, h / 4))
        q2 = Fbo(maxOf(1, w / 4), maxOf(1, h / 4))
    }

    /**
     * @param threshold >0 sólo deja pasar lo brillante (bloom)
     * @param spread    radio relativo del blur
     * @return id de textura (1/4 de resolución) con el resultado
     */
    fun blur(geom: Geometry, srcTex: Int, w: Int, h: Int, threshold: Float = 0f, spread: Float = 1f): Int {
        ensure(w, h)
        val half = half!!; val q1 = q1!!; val q2 = q2!!
        Gl.noBlend()
        down.use()
        half.bind()
        down.bindTexture("uTex", 0, srcTex)
        down.set2f("uTexel", 1f / w, 1f / h)
        down.set1f("uThreshold", threshold)
        geom.drawFullscreen()
        q1.bind()
        down.bindTexture("uTex", 0, half.tex)
        down.set2f("uTexel", 1f / half.width, 1f / half.height)
        down.set1f("uThreshold", 0f)
        geom.drawFullscreen()

        blur.use()
        val tx = 1f / q1.width; val ty = 1f / q1.height
        for (pass in 0 until 2) {
            val r = spread * (1f + pass * 1.5f)
            q2.bind(); blur.bindTexture("uTex", 0, q1.tex); blur.set2f("uDir", tx * r, 0f); geom.drawFullscreen()
            q1.bind(); blur.bindTexture("uTex", 0, q2.tex); blur.set2f("uDir", 0f, ty * r); geom.drawFullscreen()
        }
        return q1.tex
    }

    private fun releaseFbos() {
        half?.release(); q1?.release(); q2?.release()
        half = null; q1 = null; q2 = null
    }

    fun release() {
        releaseFbos()
        down.release(); blur.release()
    }

    companion object {
        fun unbind() = GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
    }
}
