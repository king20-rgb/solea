plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.ethan.iptv"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.ethan.iptv"
        minSdk = 22          // Fire TV Stick (Fire OS 5) et la plupart des box Android
        targetSdk = 34
        // Numéro de compilation GitHub (= numéro de la release « build-N ») : sert à la mise à jour depuis l'app
        val run = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1
        versionCode = run
        versionName = "1.0.$run"
    }

    val ks = System.getenv("SOLEA_KEYSTORE")
    signingConfigs {
        if (ks != null) {
            create("solea") {
                storeFile = file(ks)
                storePassword = System.getenv("SOLEA_KEY_PASSWORD")
                keyAlias = "solea"
                keyPassword = System.getenv("SOLEA_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            // Code compacté et optimisé (R8) : démarrage et défilement plus rapides sur les petites box
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Clé permanente (secrets GitHub) : les mises à jour s'installent par-dessus sans rien perdre.
            // Sans elle (compilation locale), clé de debug.
            signingConfig = if (ks != null) signingConfigs.getByName("solea") else signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    lint { abortOnError = false; checkReleaseBuilds = false }
}

dependencies {
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.media3:media3-exoplayer:1.7.1")
    implementation("androidx.media3:media3-exoplayer-hls:1.7.1")
    implementation("androidx.media3:media3-ui:1.7.1")
    implementation("io.coil-kt:coil:2.7.0")
    implementation("io.github.anilbeesetti:nextlib-media3ext:1.7.1-0.9.0")   // décodeurs FFmpeg : AC3, E-AC3, DTS, TrueHD, HEVC…
}
