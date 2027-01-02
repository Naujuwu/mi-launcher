plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.mio.launcher"
    compileSdk = 34

    signingConfigs {
        getByName("debug") {
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    defaultConfig {
        applicationId = "com.mio.launcher"
        minSdk = 26
        targetSdk = 34
        // Cada compilación de GitHub Actions sube el número de versión: Android
        // la trata como una actualización normal y conserva Mi Launcher como
        // launcher predeterminado (con el mismo número algunos instaladores
        // desinstalan y vuelven a instalar, y se pierde esa selección)
        val build = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1

        versionCode = build
        versionName = "0.1.$build"
    }

    // Las fuentes van sin comprimir en el APK: Android las usa directamente
    // desde el archivo en vez de copiar cada una entera a la RAM
    androidResources {
        noCompress += listOf("ttf", "otf")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
}
