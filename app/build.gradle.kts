import java.io.FileInputStream
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    // AGP 9 sudah menyediakan dukungan Kotlin bawaan (built-in Kotlin);
    // plugin org.jetbrains.kotlin.android tidak lagi boleh diterapkan.
    alias(libs.plugins.kotlin.ksp)
    alias(libs.plugins.kotlin.compose)
}

val keystorePropertiesFile = rootProject.file("keystore.properties")
val keystoreProperties = Properties()
val releaseStoreFile = if (keystorePropertiesFile.exists()) {
    keystoreProperties.load(FileInputStream(keystorePropertiesFile))
    val storeFilePath = keystoreProperties.getProperty("storeFile")?.trim().orEmpty()
    if (storeFilePath.isNotBlank()) rootProject.file(storeFilePath) else null
} else {
    null
}
val hasReleaseKeystore = keystorePropertiesFile.exists() &&
    listOf("storeFile", "storePassword", "keyAlias", "keyPassword").all {
        !keystoreProperties.getProperty(it).isNullOrBlank()
    } &&
    (releaseStoreFile?.exists() == true)

android {
    namespace = "com.nunatv.app"
    compileSdk = 37
    compileSdkMinor = 1
    buildToolsVersion = "36.0.0"

    defaultConfig {
        applicationId = "com.nunatv.app"
        minSdk = 24
        targetSdk = 35
        versionCode = 15
        versionName = "1.3.11"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // Pisahkan APK per arsitektur CPU agar ukuran jauh lebih kecil:
    // - armeabi-v7a untuk Android TV 32-bit
    // - arm64-v8a untuk HP Android modern 64-bit
    splits {
        abi {
            isEnable = true
            reset()
            include("armeabi-v7a", "arm64-v8a")
            isUniversalApk = false
        }
    }

    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }

    signingConfigs {
        if (hasReleaseKeystore) {
            create("release") {
                storeFile = rootProject.file(keystoreProperties.getProperty("storeFile"))
                storePassword = keystoreProperties.getProperty("storePassword")
                keyAlias = keystoreProperties.getProperty("keyAlias")
                keyPassword = keystoreProperties.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        debug {
            // Pastikan debug stabil untuk pengembangan lokal
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            // PENTING: rilis publik v1.3.4 dan sebelumnya memakai debug signing.
            // Gunakan debug signing dulu agar user bisa update/install tanpa uninstall.
            // Jika nanti migrasi ke release keystore baru, naikkan strategi migrasi signing (butuh uninstall manual).
            signingConfig = signingConfigs.getByName("debug")

            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    androidResources {
        localeFilters += listOf("en", "in", "id")
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
        jniLibs {
            // WAJIB true: youtubedl-android membaca libpython/libffmpeg langsung dari
            // ApplicationInfo.nativeLibraryDir. Dengan useLegacyPackaging = false,
            // file .so tidak diekstrak ke direktori tersebut sehingga inisialisasi
            // yt-dlp (jalur fallback pemutaran & download) gagal total.
            useLegacyPackaging = true
        }
    }
}

// Penamaan output APK (pengganti applicationVariants yang dihapus di AGP 9):
// nama file default AGP untuk split ABI sudah memuat ABI-nya, jadi ABI diambil
// dari nama default tersebut lalu disusun ulang ke format rilis yang lama.
val appVersionName = android.defaultConfig.versionName ?: "1.0.0"
androidComponents {
    onVariants { variant ->
        val buildTypeName = variant.buildType
        val verName = appVersionName
        variant.outputs.forEach { output ->
            val defaultName = output.outputFileName.get()
            val abi = listOf("arm64-v8a", "armeabi-v7a").firstOrNull { defaultName.contains(it) }
            val abiPart = if (abi != null) "-$abi" else ""
            output.outputFileName.set(
                if (buildTypeName == "release") {
                    "nuna-tv-v$verName$abiPart.apk"
                } else {
                    "nuna-tv-v$verName$abiPart-$buildTypeName.apk"
                }
            )
        }
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)

    // Compose Multi-surface (Mobile + Android TV)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.androidx.material3)
    implementation(libs.androidx.material.icons.extended)
    implementation(libs.androidx.tv.foundation)
    implementation(libs.androidx.tv.material)
    debugImplementation(libs.androidx.ui.tooling)

    // Navigation Compose
    implementation(libs.androidx.navigation.compose)

    // Room Database & KSP
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    // WorkManager (Background execution)
    implementation(libs.androidx.work.runtime.ktx)

    // Media3 ExoPlayer (Video Player + HLS/DASH Live Stream) & Media Compat (MediaSession + Notifikasi)
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.hls)
    implementation(libs.androidx.media3.dash)
    implementation(libs.androidx.media3.ui)
    implementation(libs.androidx.media.compat)

    // DataStore (Settings / Preferences)
    implementation(libs.androidx.datastore.preferences)

    // Coroutines
    implementation(libs.kotlinx.coroutines.android)

    // Coil (Image loading untuk thumbnail YouTube)
    implementation(libs.coil.compose)

    // youtubedl-android (yt-dlp wrapper & FFmpeg)
    implementation(libs.youtubedl.library)
    implementation(libs.youtubedl.ffmpeg)
}
