import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// GitHub Actions sets VERSION_CODE to the run number, so every build is newer than the last.
val ciVersion = (System.getenv("VERSION_CODE") ?: "1").toInt()

android {
    namespace = "com.ranturk.foldlauncher"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.ranturk.foldlauncher"
        minSdk = 31
        targetSdk = 34
        versionCode = ciVersion
        versionName = "1.0.$ciVersion"
        buildConfigField("String", "GITHUB_REPO", "\"ranturk/Fold-launcher\"")
    }

    // A fixed signing key (from GitHub Secrets) so each new build installs over the previous one.
    val keystorePath = System.getenv("SIGNING_KEYSTORE_PATH")
    val hasKey = keystorePath != null && file(keystorePath).exists()
    signingConfigs {
        if (hasKey) {
            create("release") {
                storeFile = file(keystorePath!!)
                storePassword = System.getenv("SIGNING_PASSWORD")
                keyAlias = "fold"
                keyPassword = System.getenv("SIGNING_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName(if (hasKey) "release" else "debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        buildConfig = true
    }
    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.viewpager2:viewpager2:1.1.0")
    implementation("androidx.preference:preference-ktx:1.2.1")
    implementation("androidx.work:work-runtime-ktx:2.10.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("com.google.mlkit:genai-prompt:1.0.0-beta4")
}
