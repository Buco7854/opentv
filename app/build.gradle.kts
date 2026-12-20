plugins {
    // Kotlin support is built into AGP 9, so the kotlin.android plugin is no
    // longer applied here.
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.buco7854.opentv"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.buco7854.opentv"
        minSdk = 26
        targetSdk = 37
        versionCode = 13
        versionName = "0.1.14"
    }

    // A stable signing key, supplied via env vars or gradle properties (e.g.
    // decoded from a CI secret), lets every build sign identically so a new APK
    // installs over the previous one without uninstalling. Without it, builds
    // fall back to the default debug key (fine for local/PR verification).
    val keystorePath = System.getenv("KEYSTORE_FILE")
        ?: (project.findProperty("KEYSTORE_FILE") as String?)
    val hasKeystore = keystorePath != null && file(keystorePath).exists()

    signingConfigs {
        if (hasKeystore) {
            create("stable") {
                storeFile = file(keystorePath!!)
                storePassword = System.getenv("KEYSTORE_PASSWORD")
                    ?: project.findProperty("KEYSTORE_PASSWORD") as String?
                keyAlias = System.getenv("KEY_ALIAS")
                    ?: project.findProperty("KEY_ALIAS") as String?
                keyPassword = System.getenv("KEY_PASSWORD")
                    ?: project.findProperty("KEY_PASSWORD") as String?
            }
        }
    }

    buildTypes {
        debug {
            // Sign debug APKs with the stable key when one is provided, so the
            // builds CI hands you update in place instead of forcing a reinstall.
            if (hasKeystore) signingConfig = signingConfigs.getByName("stable")
        }
        release {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            isShrinkResources = true
            // Stable key when available; debug key otherwise so the release
            // variant still assembles in CI / locally.
            signingConfig = if (hasKeystore) {
                signingConfigs.getByName("stable")
            } else {
                signingConfigs.getByName("debug")
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
    }
    testOptions {
        unitTests.isIncludeAndroidResources = true
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    constraints {
        implementation(libs.guava) {
            because("Media3 requests a Guava version affected by GHSA-xxph-c9ww-hj94")
        }
        testImplementation(libs.bouncycastle) {
            because("Robolectric requests an older Bouncy Castle release with known vulnerabilities")
        }
    }

    implementation(project(":core"))
    implementation(project(":data"))
    implementation(project(":hub-client"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.browser)
    implementation(libs.zxing.core)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.exoplayer.hls)
    implementation(libs.media3.ui)
    implementation(libs.media3.datasource.okhttp)
    implementation(libs.okhttp)
    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)
    implementation(libs.work.runtime.ktx)
    implementation(libs.datastore.preferences)
    implementation(libs.documentfile)
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.work.testing)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.robolectric)
}
