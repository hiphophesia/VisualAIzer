pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "VisualizerStudio"

// Módulos (ver README.md para el diagrama de dependencias)
include(
    ":app",            // UI (Jetpack Compose) + ensamblado de la APK
    ":project-model",  // Modelo de proyecto serializable (JVM puro)
    ":audio-analysis", // Decodificación, FFT, bandas log, beats
    ":render-engine",  // Núcleo OpenGL ES 3.0 (shaders, FBOs, EGL)
    ":layers-effects", // Capas (espectros, logo, partículas) y post-efectos
    ":vision",         // Análisis inteligente del fondo + segmentación ML Kit
    ":export",         // Render offline → MediaCodec + MediaMuxer, servicio foreground
)
