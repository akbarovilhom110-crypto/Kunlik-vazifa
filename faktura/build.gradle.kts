plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "uz.faktura.didox"
    compileSdk = 35

    defaultConfig {
        applicationId = "uz.faktura.didox"
        minSdk = 28
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"
        // Faqat zamonaviy telefonlar (S26 Ultra va boshqalar) — APK hajmini ~3 baravar kichraytiradi
        ndk { abiFilters += listOf("arm64-v8a") }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("debug")
        }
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
    // Rasmdagi matnni telefonning o'zida (internetsiz) o'qish
    implementation("com.google.mlkit:text-recognition:16.0.1")
}
