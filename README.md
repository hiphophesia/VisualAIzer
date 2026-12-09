# VisualAIzer — VisualizerStudio

Creador de visuales para vídeos de música.

App Android en Kotlin con Jetpack Compose. Genera visuales que reaccionan a la música, con segmentación de imagen mediante ML Kit.

## Estado — Fase 0: base limpia

Este commit inicial deja solo la base: `.gitignore` y este README.

El código fuente se sube solo en limpio, sin artefactos:

- `app/src/`
- `vision/src/`
- `build.gradle.kts`, `settings.gradle.kts`, `gradle.properties`
- `gradle/libs.versions.toml` si existe

No se suben nunca: `build/`, `.gradle/`, `.kotlin/`, `.idea/` local, ni APKs.

El APK no va como archivo del repo. Se publica como archivo de una Release en GitHub.

## Cómo compilar

1. Clona el repo.
2. Abre el proyecto en Android Studio.
3. Sincroniza Gradle.
4. Ejecuta en debug en un móvil o emulador.

## Estructura

- `app/` — app Android, UI en Compose.
- `vision/` — análisis de escena y fondo (`SceneAnalysisCore`, `SmartBackgroundAnalyzer`).

## Planning de mejora

Ver el planning completo de 8 fases en el chat con Muse: limpieza, build reproducible y CI, rendimiento, UX, visuales y audio, exportar, arquitectura y publicación.
