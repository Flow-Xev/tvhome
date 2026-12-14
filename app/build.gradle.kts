import java.util.Properties

val localProps = Properties().apply {
    rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
}

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.hamad.tvhome"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.hamad.tvhome"
        minSdk = 26
        targetSdk = 34
        versionCode = (System.getenv("VERSION_CODE") ?: "1").toInt()
        versionName = System.getenv("VERSION_NAME") ?: "1.1.0"
        resourceConfigurations += setOf("en")
        buildConfigField("String", "INSTAGRAM_HANDLE", "\"${localProps.getProperty("INSTAGRAM_HANDLE", "")}\"")
        buildConfigField("String", "TMDB_READ_TOKEN", "\"${localProps.getProperty("TMDB_READ_TOKEN", "")}\"")
        // Lets parallel worktrees install side by side on one emulator: -PidSuffix=.cc
        providers.gradleProperty("idSuffix").orNull?.let { applicationIdSuffix = it }
    }

    signingConfigs {
        // CI release key (env), so every update installs over the last one.
        create("ci") {
            System.getenv("KEYSTORE_FILE")?.let { ks ->
                storeFile = File(ks)
                storePassword = System.getenv("KEYSTORE_PASSWORD")
                keyAlias = System.getenv("KEY_ALIAS")
                keyPassword = System.getenv("KEY_PASSWORD")
                storeType = System.getenv("KEYSTORE_TYPE") ?: "pkcs12"
            }
        }
    }

    buildTypes {
        // The box is a 2 GB low-end TV box: a debuggable Compose build is visibly
        // slower there, so the installed build is release (R8) signed with the debug key.
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = if (System.getenv("KEYSTORE_FILE") != null) signingConfigs.getByName("ci")
                else signingConfigs.getByName("debug")
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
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
    lint { abortOnError = false }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation(platform("androidx.compose:compose-bom:2026.05.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    // Real Liquid Glass: refraction (lens), blur and vibrancy of what is behind (Android 12+/13+).
    implementation("io.github.kyant0:backdrop:2.0.2")
    implementation("androidx.media3:media3-exoplayer:1.8.0")
    implementation("androidx.media3:media3-ui:1.8.0")
    implementation("io.coil-kt.coil3:coil-compose:3.3.0")
    implementation("io.coil-kt.coil3:coil-network-okhttp:3.3.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    testImplementation("junit:junit:4.13.2")
}
