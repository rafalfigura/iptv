plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "pl.szybkatv"
    compileSdk = 36
    buildToolsVersion = "36.0.0"

    defaultConfig {
        applicationId = "pl.szybkatv"
        minSdk = 23
        targetSdk = 34
        versionName = "0.1.9"
        // 0.1.4 is 10400: the numbers up to the next version are for the way back to earlier ones, see .github/release/back.py.
        versionCode = versionName!!.split('.').map(String::toInt).let { (major, minor, patch) ->
            require(minor < 100 && patch < 100) { "The last two numbers of the version must be at most 99" }
            ((major * 100 + minor) * 100 + patch) * 100
        }
    }
    // The release key comes from the environment on the build server; without it the local developer key is used.
    val releaseKey = System.getenv("RELEASE_KEYSTORE")
    if (releaseKey != null) signingConfigs.create("release") {
        storeFile = file(releaseKey)
        storePassword = System.getenv("RELEASE_STORE_PASSWORD")
        keyAlias = System.getenv("RELEASE_KEY_ALIAS")
        keyPassword = System.getenv("RELEASE_KEY_PASSWORD")
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName(if (releaseKey != null) "release" else "debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions { unitTests { isReturnDefaultValues = true; isIncludeAndroidResources = true; all { it.maxHeapSize = "1g"; it.filter.includeTestsMatching("pl.szybkatv.PauseTest"); it.testLogging { exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }; it.systemProperty("robolectric.dependency.repo.url", "https://maven-central.storage-download.googleapis.com/maven2") } } }
    lint { checkReleaseBuilds = false }
}

tasks.register("printVersion") {
    val version = "${android.defaultConfig.versionName} ${android.defaultConfig.versionCode}"
    doLast { println(version) }
}

kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

dependencies {
    val media3 = "1.11.1"
    implementation("androidx.media3:media3-exoplayer:$media3")
    implementation("androidx.media3:media3-exoplayer-hls:$media3")
    implementation("androidx.media3:media3-ui:$media3")
    implementation("androidx.media3:media3-datasource-okhttp:$media3")
    implementation("androidx.recyclerview:recyclerview:1.3.0")
    // Only draws the QR code, no networking.
    implementation("com.google.zxing:core:3.5.3")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.16")
}
