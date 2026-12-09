# VisualAIzer — VisualizerStudio

Creador de visuales para vídeos de música.

App Android en Kotlin con Jetpack Compose. Genera visuales que reaccionan a la música, con segmentación de imagen mediante ML Kit.

## Estado

- Fase 0: base limpia, código fuente en el repo sin artefactos.
- Arreglos críticos (9 de 9): firma de release, cast de partículas, manejador de crashes, bitmaps de fondo, validación de `StreamingAnalyzer` y exportación (muxer, buffer, drenaje EOS y una sola exportación a la vez).
- Pendiente: crear el keystore de release, compilar y pasar los tests, y probar en 2–3 móviles.

El código fuente se sube solo en limpio, sin artefactos:

- `app/src/`, `audio-analysis/src/`, `export/src/`, `layers-effects/src/`, `project-model/src/`, `render-engine/src/`, `vision/src/`
- `build.gradle.kts`, `settings.gradle.kts`, `gradle.properties`
- `gradle/libs.versions.toml`

No se suben nunca: `build/`, `.gradle/`, `.kotlin/`, `.idea/` local, ni APKs.

El APK no va como archivo del repo. Se publica como archivo de una Release en GitHub.

## Cómo compilar

1. Clona el repo.
2. Abre el proyecto en Android Studio.
3. Sincroniza Gradle.
4. Ejecuta en debug en un móvil o emulador.

Requiere el `gradle-wrapper.jar` (no incluido en el repo) o Gradle instalado.

## Estructura

- `app/` — app Android, UI en Compose.
- `audio-analysis/` — decodificación y análisis de audio, DSP/FFT.
- `export/` — exportación de vídeo (MediaCodec, muxer).
- `layers-effects/` — escenas, espectros y partículas.
- `project-model/` — modelo de proyecto y presets.
- `render-engine/` — render OpenGL/EGL.
- `vision/` — análisis de escena y fondo (`SceneAnalysisCore`, `SmartBackgroundAnalyzer`).

## Firma de la release

La release **ya no se firma con el keystore de depuración** (su clave es pública y conocida: cualquiera podría firmar una APK con el mismo certificado, y Play puede rechazarla). La release se firma solo con un keystore propio, creado en local, que **nunca entra en el repo**.

### 1. Crear el keystore de release en local (una sola vez)

Con el JDK instalado, desde cualquier carpeta fuera del repo (por ejemplo `~/.keystores/`):

```bash
keytool -genkeypair \
  -v \
  -keystore ~/.keystores/visualizerstudio-release.keystore \
  -alias visualizerstudio \
  -keyalg RSA \
  -keysize 2048 \
  -validity 10000
```

`keytool` pedirá una contraseña para el keystore y otra para la clave, y los datos del certificado. Anota las dos contraseñas en un gestor de contraseñas: **si se pierden, no se puede volver a firmar actualizaciones de la misma app en Play**.

> No generes el keystore dentro del repo ni lo subas a GitHub, Drive o correo. Haz una copia de seguridad cifrada fuera del equipo.

### 2. Rellenar `keystore.properties` (local, no se commitea)

Crea el fichero `keystore.properties` en la **raíz del proyecto** (junto a `settings.gradle.kts`):

```properties
storeFile=/home/tu-usuario/.keystores/visualizerstudio-release.keystore
storePassword=LA_CONTRASEÑA_DEL_KEYSTORE
keyAlias=visualizerstudio
keyPassword=LA_CONTRASEÑA_DE_LA_CLAVE
```

Este fichero está excluido en `.gitignore` (`keystore.properties`, `*.keystore`, `*.jks`): **verifica con `git status` que nunca aparece como cambio pendiente** antes de cada commit.

### 3. Construir la release firmada

```bash
./gradlew assembleRelease
```

Si existe `keystore.properties` completo y el fichero del keystore existe, la APK sale firmada con tu clave de release. Si falta el fichero o está incompleto, la release se construye **sin firmar** (esa APK no se puede publicar ni instalar como actualización).

### 4. Verificar la firma

```bash
keytool -list -v -keystore ~/.keystores/visualizerstudio-release.keystore -alias visualizerstudio
apksigner verify --print-certs app/build/outputs/apk/release/app-release.apk
```

## Release: minify y recursos

La build `release` tiene `minifyEnabled = true` y `shrinkResources = true` (R8 + reglas de `app/proguard-rules.pro`). Antes de publicar, hay que validar en 2–3 móviles que no se ha eliminado código usado por reflexión o por GL/ML Kit: si algo falla, añadir la regla `-keep` correspondiente en `proguard-rules.pro`, nunca desactivar minify.

## Planning de mejora

Planning de 8 fases: limpieza, build reproducible y CI, rendimiento, UX, visuales y audio, exportar, arquitectura y publicación.
