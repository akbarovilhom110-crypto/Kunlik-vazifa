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
        versionCode = 3
        versionName = "3.0"
        // Faqat zamonaviy telefonlar (S26 Ultra va boshqalar) — APK hajmini ~3 baravar kichraytiradi
        ndk { abiFilters += listOf("arm64-v8a") }
    }

    signingConfigs {
        create("fixed") {
            storeFile = rootProject.file("release.keystore")
            storePassword = "kunlik2026"
            keyAlias = "app"
            keyPassword = "kunlik2026"
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("fixed")
        }
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("fixed")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    androidResources {
        noCompress += "traineddata"
    }
    packaging {
        resources {
            excludes += setOf(
                "META-INF/versions/9/OSGI-INF/MANIFEST.MF",
                "META-INF/DEPENDENCIES", "META-INF/LICENSE*", "META-INF/NOTICE*"
            )
        }
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    // Rasmdagi matnni telefonning o'zida (internetsiz) o'qish
    implementation("com.google.mlkit:text-recognition:16.0.1")
    // Kirill (rus) matnni o'qish — mahsulot nomlari, "Покупатель", "ИНН"
    implementation("cz.adaptech.tesseract4android:tesseract4android:4.9.0")
    // PFX (E-IMZO) kalitidan sertifikat ma'lumotini o'qish
    implementation("org.bouncycastle:bcprov-jdk18on:1.78.1")
    implementation("org.bouncycastle:bcpkix-jdk18on:1.78.1")
    // Telefondagi E-IMZO ilovasi bilan WebSocket aloqasi
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    // Ichki brauzerda sahifa yuklanishidan oldin E-IMZO ko'prigini ulash
    implementation("androidx.webkit:webkit:1.12.1")
}
