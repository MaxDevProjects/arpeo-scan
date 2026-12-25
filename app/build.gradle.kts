import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
}

// Clé de version fournie par l'environnement, jamais par le dépôt (voir README, « Signature »)
val signingStore: String? = System.getenv("SIGNING_STORE_FILE")

android {
    namespace = "com.clowerstudio.arpeoscan"
    compileSdk { version = release(37) { minorApiLevel = 2 } }

    defaultConfig {
        applicationId = "com.clowerstudio.arpeoscan"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "1.0.0"
        // Les téléphones sont tous en arm64 ; -Pemulateur compile pour les émulateurs d'un PC
        ndk { abiFilters += if (providers.gradleProperty("emulateur").isPresent) "x86_64" else "arm64-v8a" }
    }

    signingConfigs {
        if (signingStore != null) {
            create("release") {
                storeFile = file(signingStore)
                storeType = "PKCS12"
                storePassword = System.getenv("SIGNING_STORE_PASSWORD")
                keyAlias = System.getenv("SIGNING_KEY_ALIAS")
                keyPassword = System.getenv("SIGNING_STORE_PASSWORD")
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".dev"
        }
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // Les réseaux sont lus directement dans l'APK, sans copie : ils doivent y rester non compressés
    androidResources { noCompress += "onnx" }
    sourceSets["main"].assets.directories.add(rootProject.layout.buildDirectory.dir("models").get().asFile.path)

    // Un tiers de moins à télécharger, contre un peu de place une fois installé
    packaging { jniLibs { useLegacyPackaging = true } }

    lint {
        warningsAsErrors = false
        abortOnError = true
        disable += listOf("GradleDependency", "NewerVersionAvailable", "AndroidGradlePluginVersion", "OldTargetApi")
    }
}

kotlin {
    compilerOptions.jvmTarget = JvmTarget.JVM_17
}

tasks.named("preBuild") { dependsOn(rootProject.tasks.named("shrinkModels")) }

// Pas de bibliothèque AndroidX : elles demandent des autorisations, et ce module doit rester sans aucune (voir le manifeste)
dependencies {
    implementation(project(":engine"))
    implementation(libs.opencv.android)
    implementation(libs.onnxruntime.android)
}
