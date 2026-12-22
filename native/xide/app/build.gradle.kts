plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.xide.app"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.xide.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 18
        versionName = "9.09"
        ndk {
            abiFilters += listOf("arm64-v8a")
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = false
        }
        debug {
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
    // BuildConfig.VERSION_NAME is the single source for the version string
    // shown in the UI; bump versionName/versionCode above only.
    buildFeatures { compose = true; buildConfig = true }
    packaging {
        jniLibs {
            useLegacyPackaging = true
            // Bundled tools are ET_EXEC executables, not shared libraries:
            // never let AGP strip them.
            doNotStrip += listOf("**/libaapt2.so", "**/libzipalign.so")
        }
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-text")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.compose.foundation:foundation")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("org.apache.commons:commons-compress:1.27.1")
    implementation("org.tukaani:xz:1.10")
}

// Bundle ARM64 aapt2 + zipalign as jniLibs at build time (CI fetches them;
// they are not committed). The SDK copies are ET_EXEC: they cannot exec
// from app data (W^X) and linker64 rejects them ("unexpected e_type: 2").
// From nativeLibraryDir the kernel execs them directly. aapt2 is the
// ReVanced build (AOSP platform-tools 35.0.2), pinned + sha256-checked;
// zipalign comes from the AndroidIDE build-tools tarball the app itself
// downloads on-device.
val appBuildDir = buildDir
val generatedJniLibsDir = File(appBuildDir, "generated/xide-jniLibs")
android {
    sourceSets {
        getByName("main") {
            jniLibs.srcDir(generatedJniLibsDir)
        }
    }
}

tasks.register("bundleNativeTools") {
    outputs.dir(generatedJniLibsDir)
    onlyIf { System.getProperty("xide.bundleTools", "false") == "true" }
    doLast {
        val dir = File(generatedJniLibsDir, "arm64-v8a")
        dir.mkdirs()
        val aapt2 = File(dir, "libaapt2.so")
        if (!aapt2.exists()) {
            val conn = java.net.URI(
                "https://github.com/ReVanced/aapt2/releases/download/v1.1.0/aapt2-arm64-v8a"
            ).toURL().openConnection() as java.net.HttpURLConnection
            conn.setRequestProperty("User-Agent", "xIDE-build")
            conn.instanceFollowRedirects = true
            check(conn.responseCode in 200..299) { "aapt2 download HTTP ${conn.responseCode}" }
            conn.inputStream.use { input -> aapt2.outputStream().use { input.copyTo(it) } }
            val digest = java.security.MessageDigest.getInstance("SHA-256")
                .digest(aapt2.readBytes())
                .joinToString("") { "%02x".format(it) }
            check(digest == "7e5ae2e1f62fc24cab14072555ffd0a1a7e1ce27e82cc1008967b835b6d8df5b") {
                "libaapt2.so sha256 mismatch: $digest"
            }
            aapt2.setExecutable(true)
        }
        val zipalign = File(dir, "libzipalign.so")
        if (!zipalign.exists()) {
            val tarball = File(appBuildDir, "build-tools.tar.xz")
            val conn = java.net.URI(
                "https://github.com/AndroidIDEOfficial/androidide-tools/releases/download/" +
                    "v34.0.4/build-tools-34.0.4-aarch64.tar.xz"
            ).toURL().openConnection() as java.net.HttpURLConnection
            conn.setRequestProperty("User-Agent", "xIDE-build")
            conn.instanceFollowRedirects = true
            check(conn.responseCode in 200..299) { "build-tools download HTTP ${conn.responseCode}" }
            conn.inputStream.use { input -> tarball.outputStream().use { input.copyTo(it) } }
            val extractDir = File(appBuildDir, "build-tools-extract")
            extractDir.mkdirs()
            val proc = ProcessBuilder(
                "tar", "-xJf", tarball.absolutePath, "-C", extractDir.absolutePath,
                "build-tools/34.0.4/zipalign",
            ).redirectErrorStream(true).start()
            val out = proc.inputStream.bufferedReader().readText()
            check(proc.waitFor() == 0) { "extract zipalign failed: $out" }
            File(extractDir, "build-tools/34.0.4/zipalign").copyTo(zipalign, overwrite = true)
            zipalign.setExecutable(true)
        }
    }
}
tasks.named("preBuild") { dependsOn("bundleNativeTools") }
tasks.matching {
    (it.name.contains("NativeLibs") && it.name != "bundleNativeTools") || it.name.startsWith("package")
}.configureEach { dependsOn("bundleNativeTools") }
