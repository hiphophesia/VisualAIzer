plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)

}

android {
    namespace = "com.visualizerstudio.vision"
    compileSdk = 35
    defaultConfig {
        minSdk = 26
        consumerProguardFiles("consumer-rules.pro")
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    testOptions {
        // T07: Robolectric necesita los recursos Android en los tests unitarios.
        // T08: isReturnDefaultValues eliminado (enmascaraba errores en tests).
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
}

dependencies {
    api(project(":render-engine"))
    api(project(":project-model"))
    implementation(libs.mlkit.segmentation.selfie)
    implementation(libs.kotlinx.coroutines.android)
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.mockk)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.truth)
}
