plugins {
    alias(libs.plugins.android.application)
}

val servidor = providers.gradleProperty("jarvis.servidor").get()

android {
    namespace = "dev.jarvis.juke"
    compileSdk = 37

    defaultConfig {
        applicationId = "dev.jarvis.juke"
        // 33 = Android 13: a partir de ahí el reconocimiento de voz acepta el audio del coche.
        minSdk = 33
        targetSdk = 36
        versionCode = 2
        versionName = "0.2"
        buildConfigField("String", "SERVIDOR_URL", "\"$servidor\"")
    }

    buildFeatures {
        buildConfig = true
    }
}

dependencies {
    implementation(libs.androidx.car.app)
    implementation(libs.androidx.car.app.projected)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.media)
    implementation(libs.kotlinx.coroutines.android)
}
