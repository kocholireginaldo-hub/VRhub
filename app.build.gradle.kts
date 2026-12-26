plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.vrhub.proto"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.vrhub.proto"
        minSdk = 29
        targetSdk = 34
        versionCode = 20
        versionName = "2.1.1"

        // Só o 64 bits (o S24 Ultra): menos peso no APK com a biblioteca de IA
        ndk {
            abiFilters.add("arm64-v8a")
        }
    }

    // Assinatura fixa de teste: permite instalar uma versão por cima da outra
    signingConfigs {
        getByName("debug") {
            storeFile = rootProject.file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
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
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("com.google.code.gson:gson:2.11.0")

    // IA de profundidade (MiDaS small) com aceleração por GPU
    implementation("org.tensorflow:tensorflow-lite:2.16.1")
    implementation("org.tensorflow:tensorflow-lite-gpu:2.16.1")
    implementation("org.tensorflow:tensorflow-lite-gpu-api:2.16.1")
}
