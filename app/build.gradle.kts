plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "app.fuckclip"
    compileSdk = 36

    val defaultVersionName = (project.findProperty("appVersionName") as? String) ?: "1.0.1-fork1"
    val defaultVersionCode = 10002

    val updateCheckToken = (System.getenv("UPDATE_CHECK_TOKEN")
        ?: project.findProperty("updateCheckToken") as? String
        ?: "").trim()

    defaultConfig {
        applicationId = "io.github.cail_gainey.fuckclip"
        minSdk = 29
        targetSdk = 35
        versionCode = (project.findProperty("appVersionCode") as? String)?.toIntOrNull() ?: defaultVersionCode
        versionName = defaultVersionName

        buildConfigField("String", "GITHUB_UPDATE_TOKEN", "\"$updateCheckToken\"")

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        create("release") {
            val envKeystore = System.getenv("KEYSTORE_FILE") ?: project.findProperty("KEYSTORE_FILE") as? String
            val repoKeystore = rootProject.file("keystore/release.jks")

            if (!envKeystore.isNullOrBlank() && file(envKeystore).exists()) {
                storeFile = file(envKeystore)
                storePassword = System.getenv("KEYSTORE_PASSWORD") ?: project.findProperty("KEYSTORE_PASSWORD") as? String
                keyAlias = System.getenv("KEY_ALIAS") ?: project.findProperty("KEY_ALIAS") as? String
                keyPassword = System.getenv("KEY_PASSWORD") ?: project.findProperty("KEY_PASSWORD") as? String
            } else if (repoKeystore.exists()) {
                storeFile = repoKeystore
                storePassword = "fuckclip"
                keyAlias = "fuckclip"
                keyPassword = "fuckclip"
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            val releaseSigning = signingConfigs.getByName("release")
            if (releaseSigning.storeFile?.exists() == true) {
                signingConfig = releaseSigning
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        debug {
            // Debug builds are not shrunk by default, which leaves the whole dependency graph in the
            // dex (about 66 MB against 3.9 MB for release) and inflates resident memory well beyond
            // what users see. Pass -PminifyDebug=true to build a debuggable APK at release-like size
            // when profiling memory: ./gradlew :app:assembleDebug -PminifyDebug=true
            val minifyDebug = (project.findProperty("minifyDebug") as? String)?.toBoolean() ?: false
            isMinifyEnabled = minifyDebug
            isShrinkResources = minifyDebug
            if (minifyDebug) {
                proguardFiles(
                    getDefaultProguardFile("proguard-android-optimize.txt"),
                    "proguard-rules.pro"
                )
            }
        }
    }

    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a", "x86_64")
            isUniversalApk = true
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlin {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

tasks.matching { it.name.startsWith("check") && it.name.endsWith("AarMetadata") }.configureEach {
    enabled = false
}

dependencies {
    implementation(project(":core"))
    implementation(project(":hook"))

    // LibXposed
    compileOnly(libs.libxposed.api)
    implementation(libs.libxposed.service)

    // AndroidX & Lifecycle
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.google.material)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)

    // Compose
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.material.kolor)
    debugImplementation(libs.androidx.compose.ui.tooling)

    // DI
    implementation(libs.koin.android)
    implementation(libs.koin.androidx.compose)

    // Serialization & Coroutines
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)

    // Testing
    testImplementation(libs.junit)
    testImplementation(libs.turbine)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation("org.json:json:20240303")
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(platform(libs.androidx.compose.bom))
}
