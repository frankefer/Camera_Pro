plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.efer.camerapro"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.efer.camerapro"
        minSdk = 29
        targetSdk = 34
        versionCode = 2
        versionName = "2.0"
    }

    signingConfigs {
        create("fixed") {
            storeFile = rootProject.file("keystore/debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        getByName("release") {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("fixed")
        }
        getByName("debug") {
            signingConfig = signingConfigs.getByName("fixed")
        }
    }

    buildFeatures { buildConfig = true }

    // attack, release, hold (ticks), tau suavizado (s, 0 = sin suavizar), analizar cada N cuadros, lead máx (EV)
    fun com.android.build.api.dsl.ApplicationProductFlavor.perfil(
        nombre: String, attack: Double, release: Double, hold: Int, tau: Double, every: Int, lead: Double
    ) {
        dimension = "modo"
        resValue("string", "app_name", nombre)
        buildConfigField("double", "ATTACK", attack.toString())
        buildConfigField("double", "RELEASE", release.toString())
        buildConfigField("int", "HOLD", hold.toString())
        buildConfigField("double", "TAU", tau.toString())
        buildConfigField("int", "EVERY", every.toString())
        buildConfigField("double", "LEAD", lead.toString())
    }
    flavorDimensions += "modo"
    productFlavors {
        create("normal") { perfil("Camera_Pro", 1.0, 1.0, 2, 0.0, 2, 99.0) }
        create("rapida") { applicationIdSuffix = ".rapida"; perfil("CP Rápida", 3.0, 2.5, 2, 0.0, 1, 99.0) }
        create("suave") { applicationIdSuffix = ".suave"; perfil("CP Suave", 1.0, 1.0, 0, 0.35, 1, 0.6) }
        create("rapidasuave") { applicationIdSuffix = ".rapidasuave"; perfil("CP Rápida Suave", 2.5, 2.0, 0, 0.12, 1, 1.2) }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
