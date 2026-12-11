import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("com.chaquo.python")
}

android {
    namespace = "it.fexed.newsfeed"
    compileSdk = 37

    defaultConfig {
        applicationId = "it.fexed.newsfeed"
        minSdk = 24
        targetSdk = 37
        versionCode = 1
        versionName = "1.0"
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
    }

    flavorDimensions += "edition"
    productFlavors {
        create("fexed") {
            dimension = "edition"
            isDefault = true
            manifestPlaceholders["appName"] = "Fexed's News Reel"
            manifestPlaceholders["appIcon"] = "@mipmap/ic_launcher"
            buildConfigField("String", "NEWS_PROFILE", "\"fexed\"")
            buildConfigField("String", "APP_NAME", "\"Fexed's News Reel\"")
            buildConfigField("int", "ACCENT_COLOR", "0xFF81D4FA")
            buildConfigField("int", "ACCENT_CONTAINER_COLOR", "0xFF16435B")
        }
        create("chiara") {
            dimension = "edition"
            applicationIdSuffix = ".chiara"
            manifestPlaceholders["appName"] = "Chiara's News Reel"
            manifestPlaceholders["appIcon"] = "@mipmap/ic_launcher_chiara"
            buildConfigField("String", "NEWS_PROFILE", "\"chiara\"")
            buildConfigField("String", "APP_NAME", "\"Chiara's News Reel\"")
            buildConfigField("int", "ACCENT_COLOR", "0xFF81C784")
            buildConfigField("int", "ACCENT_CONTAINER_COLOR", "0xFF244A33")
        }
    }

    buildTypes {
        getByName("debug") {
            isDefault = true
        }
        release {
            isMinifyEnabled = false
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    testOptions {
        unitTests.isIncludeAndroidResources = true
    }
    packaging {
        jniLibs {
            useLegacyPackaging = true
            pickFirsts.add("**/libLiteRt.so")
            pickFirsts.add("**/libLiteRtDispatch_GoogleTensor.so")
            pickFirsts.add("**/libLiteRtClGlAccelerator.so")
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
        javaParameters.set(true)
    }
}

chaquopy {
    defaultConfig {
        version = "3.13"
    }
    sourceSets {
        // newscore.py (one level above this project) stays the single source of truth; it is copied in at build time
        getByName("main") { srcDir(layout.buildDirectory.dir("generated/newscore")) }
    }
}

val syncNewscore by tasks.registering(Copy::class) {
    from(rootProject.file("../newscore.py"))
    into(layout.buildDirectory.dir("generated/newscore"))
}
tasks.matching { it.name.startsWith("merge") && it.name.endsWith("PythonSources") }
    .configureEach { dependsOn(syncNewscore) }

dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.09.00"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.0")
    implementation("androidx.work:work-runtime-ktx:2.10.1")
    implementation("androidx.browser:browser:1.10.0")
    implementation("com.google.ai.edge.litert:litert:2.4.0")
    implementation("com.google.ai.edge.litertlm:litertlm-android:0.19.1")
    implementation("com.google.mlkit:genai-summarization:1.0.0-beta1")
    implementation("org.jsoup:jsoup:1.24.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-guava:1.10.2")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.12.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.15.1")
}
