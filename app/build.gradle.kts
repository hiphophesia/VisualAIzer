plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

// Firma de release (C1): NUNCA con el keystore debug (su clave es pública).
// Se lee solo de keystore.properties en la raíz del proyecto, un fichero LOCAL
// que no se commitea (ver README.md y .gitignore). Sin ese fichero, la release
// se construye SIN firmar: hay que firmarla aparte (o crear el fichero).
// No hay ninguna contraseña escrita en este fichero ni en el repo.
val keystorePropertiesFile = rootProject.file("keystore.properties")
val keystoreProperties = java.util.Properties().also { props ->
    if (keystorePropertiesFile.exists()) {
        keystorePropertiesFile.inputStream().use { props.load(it) }
    }
}
val hasReleaseKeystore = keystorePropertiesFile.exists() &&
    !keystoreProperties.getProperty("storeFile").isNullOrBlank() &&
    !keystoreProperties.getProperty("storePassword").isNullOrBlank() &&
    !keystoreProperties.getProperty("keyAlias").isNullOrBlank() &&
    !keystoreProperties.getProperty("keyPassword").isNullOrBlank() &&
    file(keystoreProperties.getProperty("storeFile")).exists()

android {
    namespace = "com.visualizerstudio.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.visualizerstudio"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "1.0.0"
    }

    if (hasReleaseKeystore) {
        signingConfigs {
            create("release") {
                storeFile = file(keystoreProperties.getProperty("storeFile"))
                storePassword = keystoreProperties.getProperty("storePassword")
                keyAlias = keystoreProperties.getProperty("keyAlias")
                keyPassword = keystoreProperties.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        debug {
            // La APK debug se firma automáticamente con el keystore debug de Android.
            isMinifyEnabled = false
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Solo se firma si existe keystore.properties local con un keystore
            // de release propio; sin él la APK sale sin firmar (ver README.md).
            if (hasReleaseKeystore) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true }
    testOptions {
        // T07: Robolectric necesita los recursos Android en los tests unitarios.
        unitTests.isIncludeAndroidResources = true
    }
    lint {
        // T11: aborta en errores; la baseline se genera en la primera
        // ejecución de lint en CI (lint-baseline.xml aún no existe).
        abortOnError = true
        checkRelease = true
        warningsAsErrors = false
        baseline = file("lint-baseline.xml")
    }
    packaging {
        resources.excludes += setOf("META-INF/AL2.0", "META-INF/LGPL2.1", "META-INF/*.kotlin_module")
    }
}

base { archivesName.set("VisualizerStudio") }

dependencies {
    implementation(project(":project-model"))
    implementation(project(":audio-analysis"))
    implementation(project(":render-engine"))
    implementation(project(":layers-effects"))
    implementation(project(":vision"))
    implementation(project(":export"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui.tooling.preview)
    debugImplementation(libs.androidx.compose.ui.tooling)
    implementation(libs.kotlinx.coroutines.android)

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.mockk)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.truth)
}
