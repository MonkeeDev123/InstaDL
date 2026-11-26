import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
}

android {
    namespace = "com.instadl.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.instadl.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "1.0.0"

        // Build for 64-bit ARM processors (reduces APK size by nearly 3x).
        // If needed, add "armeabi-v7a" or "x86_64" for emulator support.
        ndk {
            abiFilters += listOf("arm64-v8a")
        }
    }

    signingConfigs {
        val keystoreProps = Properties().apply {
            val propsFile = rootProject.file("keystore.properties")
            if (propsFile.isFile) {
                propsFile.inputStream().use { load(it) }
            }
        }
        val keystorePath = System.getenv("KEYSTORE_FILE")
            ?.takeIf { it.isNotBlank() }
            ?: keystoreProps.getProperty("storeFile")?.takeIf { it.isNotBlank() }

        if (keystorePath != null) {
            val keystoreFile = rootProject.file(keystorePath)
            if (keystoreFile.isFile) {
                create("release") {
                    storeFile = keystoreFile
                    storePassword = System.getenv("KEYSTORE_PASSWORD")
                        ?: keystoreProps.getProperty("storePassword")
                    keyAlias = System.getenv("KEY_ALIAS")
                        ?: keystoreProps.getProperty("keyAlias")
                    keyPassword = System.getenv("KEY_PASSWORD")
                        ?: keystoreProps.getProperty("keyPassword")
                }
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release")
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

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
    }

    androidResources {
        generateLocaleConfig = true
        localeFilters += listOf("en", "ru", "es", "de", "fr", "pt", "zh-rCN")
    }

    // Required to extract embedded Python and FFmpeg from youtubedl-android
    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.activity:activity-compose:1.10.0")

    // Jetpack Compose + Material 3
    implementation(platform("androidx.compose:compose-bom:2025.02.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")

    // yt-dlp + FFmpeg (Maven Central)
    val ytdlpVersion = "0.18.1"
    implementation("io.github.junkfood02.youtubedl-android:library:$ytdlpVersion")
    implementation("io.github.junkfood02.youtubedl-android:ffmpeg:$ytdlpVersion")

    // WorkManager for background downloads and notifications
    implementation("androidx.work:work-runtime-ktx:2.10.0")

    // Networking (Instagram photo fallback) and thumbnails (Coil)
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("io.coil-kt:coil-compose:2.7.0")

    // Room for download history
    val roomVersion = "2.8.5"
    implementation("androidx.room:room-runtime:$roomVersion")
    implementation("androidx.room:room-ktx:$roomVersion")
    ksp("androidx.room:room-compiler:$roomVersion")

    debugImplementation("androidx.compose.ui:ui-tooling")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
