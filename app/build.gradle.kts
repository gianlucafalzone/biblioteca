plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// numero di versione: il numero del giro di GitHub (sempre crescente: Android installa sopra solo versioni più nuove)
val build = (System.getenv("VERSION_CODE") ?: "1").toInt()
// chiave di firma della sola Biblioteca (segreti ANDROID_KEYSTORE e ANDROID_KEYSTORE_PASSWORD su GitHub): separata da
// quelle delle app personali. Senza: firma di prova, solo per provare
val keystore = System.getenv("KEYSTORE_FILE")

android {
    namespace = "app.biblioteca"
    compileSdk = 35

    defaultConfig {
        applicationId = "app.biblioteca"
        minSdk = 26
        targetSdk = 35
        versionCode = build
        versionName = "1.$build"
        // la chiave di Google Books (segreto GOOGLE_BOOKS_KEY su GitHub): non è nel codice, che è pubblico
        buildConfigField("String", "BOOKS_KEY", "\"${System.getenv("GOOGLE_BOOKS_KEY") ?: ""}\"")
        // solo i processori dei telefoni (arm64 e i vecchi a 32 bit): le librerie di ML Kit per x86 (emulatori,
        // Chromebook) pesavano 35 MB su 68
        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }
    }

    signingConfigs {
        create("release") {
            if (keystore != null) {
                storeFile = file(keystore)
                storeType = "pkcs12"
                storePassword = System.getenv("KEYSTORE_PASSWORD")
                keyAlias = "biblioteca"
                keyPassword = System.getenv("KEYSTORE_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName(if (keystore != null) "release" else "debug")
        }
    }

    buildFeatures {
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    lint {
        // l'app si installa a mano, non dal Play Store
        checkReleaseBuilds = false
    }
}

dependencies {
    // FileProvider (l'aggiornamento da passare all'installatore) e il thread principale per la fotocamera
    implementation("androidx.core:core:1.13.1")
    // ComponentActivity: la fotocamera di CameraX segue la vita della schermata
    implementation("androidx.activity:activity:1.9.3")
    // la fotocamera
    implementation("androidx.camera:camera-camera2:1.4.1")
    implementation("androidx.camera:camera-lifecycle:1.4.1")
    implementation("androidx.camera:camera-view:1.4.1")
    // il codice a barre letto sul telefono, senza rete (modello incluso nell'app)
    implementation("com.google.mlkit:barcode-scanning:17.3.0")
    // il testo del frontespizio letto dalla foto, per i libri senza ISBN (anche questo sul telefono, senza rete)
    implementation("com.google.mlkit:text-recognition:16.0.1")

    testImplementation("junit:junit:4.13.2")
    // nei test android.jar ha solo gli stub (org.json lancia «Stub!»): la libreria vera, per leggere le risposte
    testImplementation("org.json:json:20240303")
}
