import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

// Robolectric's own downloader ignores the build's repositories; let Gradle fetch the SDK jar instead.
val robolectricSdk: Configuration by configurations.creating { isTransitive = false }
val robolectricJars = layout.buildDirectory.dir("robolectric-jars")
val copyRobolectricJars = tasks.register<Copy>("copyRobolectricJars") { from(robolectricSdk); into(robolectricJars) }

/** A build setting from -P flags, gradle.properties or the environment. */
fun setting(name: String, fallback: String = ""): String =
    providers.gradleProperty(name).orNull ?: System.getenv(name)?.ifEmpty { null } ?: fallback

android {
    namespace = "com.ludosovereign.app"
    compileSdk = 36

    defaultConfig {
        // The Play Store build uses its own ID: -PLUDO_APPLICATION_ID=com.ultraludo.game
        applicationId = setting("LUDO_APPLICATION_ID", "com.ludoultra")
        minSdk = 26
        targetSdk = 36
        versionCode = 9
        versionName = "1.7.0"
        // Ship only the languages we translate (also trims library strings and the generated locale list).
        resourceConfigurations += listOf("en", "hi", "ta", "te", "kn", "mr", "gu", "bn", "ml", "es", "ar", "fr")
    }

    // Online-room endpoints: gradle.properties, -P flags or environment variables. See README "Online rooms".
    defaultConfig {
        fun quoted(name: String, fallback: String = "") = "\"" + setting(name, fallback).replace("\\", "\\\\").replace("\"", "\\\"") + "\""
        buildConfigField("String", "ROOM_SERVER_URL", quoted("LUDO_ROOM_SERVER_URL", "wss://mrludopromax.onrender.com"))
        buildConfigField("String", "STUN_URLS", quoted("LUDO_STUN_URLS", "stun:stun.l.google.com:19302"))
        buildConfigField("String", "TURN_URLS", quoted("LUDO_TURN_URLS"))
        buildConfigField("String", "TURN_USERNAME", quoted("LUDO_TURN_USERNAME"))
        buildConfigField("String", "TURN_PASSWORD", quoted("LUDO_TURN_PASSWORD"))
        // WebRTC is native code; phones are ARM. Leaving out the x86 emulator builds halves the APK.
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
    }

    // Your Play Store upload key, kept outside the repository. Without one, builds are debug-signed for testing.
    val uploadKeystore = setting("LUDO_KEYSTORE")
    if (uploadKeystore.isNotEmpty()) signingConfigs.create("upload") {
        storeFile = file(uploadKeystore)
        storePassword = setting("LUDO_KEYSTORE_PASSWORD")
        keyAlias = setting("LUDO_KEY_ALIAS", "upload")
        keyPassword = setting("LUDO_KEY_PASSWORD", setting("LUDO_KEYSTORE_PASSWORD"))
    }
    // The app has its own language picker, so every phone needs all the languages, not just its own.
    bundle { language { enableSplit = false } }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("upload") ?: signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { compose = true; buildConfig = true }
    packaging { jniLibs.useLegacyPackaging = true; resources.excludes += setOf("/META-INF/{AL2.0,LGPL2.1}", "DebugProbesKt.bin", "kotlin-tooling-metadata.json") }
    androidResources { generateLocaleConfig = true }
    testOptions { unitTests { isIncludeAndroidResources = true; all { it.maxHeapSize = "2g"; it.systemProperty("robolectric.pixelCopyRenderMode", "hardware"); it.systemProperty("robolectric.offline", "true"); it.systemProperty("robolectric.dependency.dir", robolectricJars.get().asFile.absolutePath); it.dependsOn(copyRobolectricJars) } } }
}

kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }

dependencies {
    implementation(project(":core:designsystem"))
    implementation(project(":core:data"))
    implementation(project(":core:sound"))
    implementation(project(":core:session"))
    implementation(project(":core:room"))
    implementation(project(":core:voice"))
    implementation(project(":feature:room"))
    implementation(project(":feature:home"))
    implementation(project(":feature:setup"))
    implementation(project(":feature:board"))
    implementation(project(":feature:audiostudio"))
    implementation(project(":feature:stats"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.androidx.profileinstaller)
    implementation(libs.kotlinx.coroutines.android)

    testImplementation(libs.junit4)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
    debugImplementation(libs.compose.ui.test.manifest)
    robolectricSdk("org.robolectric:android-all-instrumented:15-robolectric-12650502-i7")
}
