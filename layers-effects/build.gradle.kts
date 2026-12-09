plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)

}

android {
    namespace = "com.visualizerstudio.layers"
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
    api(project(":audio-analysis"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidsvg)
    testImplementation(libs.junit)
    testImplementation(libs.truth)
    testImplementation(libs.mockk)
}
