plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// 正式签名从环境变量读取，GitHub Actions 里对应 Secrets（见 README）。
// 本地未设置时 Release 仍可构建为未签名包，CI 会自动改回 debug 包，保证始终有可安装 APK。
val releaseKeystoreFile = System.getenv("RELEASE_KEYSTORE_FILE")
    ?.takeIf { it.isNotBlank() }
    ?.let { rootProject.file(it) }
val releaseStorePassword = System.getenv("RELEASE_KEYSTORE_PASSWORD")
val releaseKeyAlias = System.getenv("RELEASE_KEY_ALIAS")
val releaseKeyPassword = System.getenv("RELEASE_KEY_PASSWORD")
val releaseSigningReady = releaseKeystoreFile?.exists() == true &&
    !releaseStorePassword.isNullOrBlank() &&
    !releaseKeyAlias.isNullOrBlank() &&
    !releaseKeyPassword.isNullOrBlank()

android {
    namespace = "com.example.omnicam"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.example.omnicam"
        minSdk = 29
        targetSdk = 34
        versionCode = 3
        versionName = "1.2"
    }

    signingConfigs {
        val keystore = releaseKeystoreFile
        if (releaseSigningReady && keystore != null) {
            create("release") {
                storeFile = keystore
                storePassword = releaseStorePassword ?: ""
                keyAlias = releaseKeyAlias ?: ""
                keyPassword = releaseKeyPassword ?: ""
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            if (releaseSigningReady) {
                signingConfig = signingConfigs.getByName("release")
            }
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
        viewBinding = true
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.activity:activity-ktx:1.9.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.4")

    // CameraX
    implementation("androidx.camera:camera-core:1.3.4")
    implementation("androidx.camera:camera-camera2:1.3.4")
    implementation("androidx.camera:camera-lifecycle:1.3.4")
    implementation("androidx.camera:camera-view:1.3.4")
    implementation("androidx.camera:camera-video:1.3.4")

    // Image orientation and async work
    implementation("androidx.exifinterface:exifinterface:1.3.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")

    // ML Kit: bundled barcode model, works without downloading a model at runtime.
    implementation("com.google.mlkit:barcode-scanning:17.2.0")

    // ML Kit document scanner (uses Google Play services on the device).
    // Official sample still uses beta1 with compileSdk 34; avoids newer AAR minCompileSdk constraints.
    implementation("com.google.android.gms:play-services-mlkit-document-scanner:16.0.0-beta1")
}
