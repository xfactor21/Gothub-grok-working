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
        versionCode = 19
        versionName = "9.10"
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
            // Bundled tool executables (below) must not be stripped:
            // they are ET_EXEC binaries, not shared libraries.
            // AGP 8.x: keepDebugSymbols (doNotStrip does not exist here
            // and broke CI script compilation in 9.09 attempts).
            keepDebugSymbols += "**/libaapt2.so"
            keepDebugSymbols += "**/libzipalign.so"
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


// Bundle ARM64 aapt2 + zipalign as jniLibs at build time (fetched in CI;
// binaries are not committed). The SDK copies are ET_EXEC: they cannot
// exec from app data (W^X) and linker64 rejects them ("unexpected
// e_type: 2"), and this phone rejects memfd exec. From nativeLibraryDir
// the kernel execs them directly. aapt2 is the ReVanced build (AOSP
// platform-tools 35.0.2), pinned + sha256-checked; zipalign comes from
// the AndroidIDE build-tools tarball the app downloads on-device.
// Generated dir (not src/) with declared outputs + explicit dependsOn
// for every consumer task, so Gradle implicit-dependency validation
// passes. 9.09 attempts failed on invalid doNotStrip DSL.
val nativeToolsDir = layout.buildDirectory.dir("generated/nativeTools")
val bundleNativeTools = tasks.register("bundleNativeTools") {
    outputs.dir(nativeToolsDir)
    doLast {
        val dir = nativeToolsDir.get().dir("arm64-v8a").asFile
        dir.mkdirs()
        val aapt2 = File(dir, "libaapt2.so")
        if (!aapt2.exists() || aapt2.length() < 1_000_000) {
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
        if (!zipalign.exists() || zipalign.length() < 100_000) {
            val tarball = layout.buildDirectory.file("build-tools.tar.xz").get().asFile
            val conn = java.net.URI(
                "https://github.com/AndroidIDEOfficial/androidide-tools/releases/download/" +
                    "v34.0.4/build-tools-34.0.4-aarch64.tar.xz"
            ).toURL().openConnection() as java.net.HttpURLConnection
            conn.setRequestProperty("User-Agent", "xIDE-build")
            conn.instanceFollowRedirects = true
            check(conn.responseCode in 200..299) { "build-tools download HTTP ${conn.responseCode}" }
            conn.inputStream.use { input -> tarball.outputStream().use { input.copyTo(it) } }
            val extractDir = layout.buildDirectory.dir("build-tools-extract").get().asFile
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
        println("bundleNativeTools: libaapt2.so=${aapt2.length()} libzipalign.so=${zipalign.length()}")
    }
}

android {
    sourceSets {
        getByName("main") {
            jniLibs.srcDir(nativeToolsDir)
        }
    }
}

tasks.configureEach {
    if (name != "bundleNativeTools" &&
        (name.contains("JniLib") || name.contains("NativeLibs") ||
            name.startsWith("strip") || name.startsWith("package") ||
            name == "preBuild")
    ) {
        dependsOn(bundleNativeTools)
    }
}

// Fail CI if the tools did not actually land in the APK.
tasks.matching { it.name == "packageDebug" }.configureEach {
    doLast {
        val apkDir = layout.buildDirectory.dir("outputs/apk/debug").get().asFile
        val apk = apkDir.listFiles { f -> f.extension == "apk" }?.firstOrNull()
            ?: error("verifyBundledTools: no debug APK in $apkDir")
        java.util.zip.ZipFile(apk).use { zip ->
            for (entry in listOf("lib/arm64-v8a/libaapt2.so", "lib/arm64-v8a/libzipalign.so")) {
                val e = zip.getEntry(entry) ?: error("verifyBundledTools: $entry missing from APK")
                check(e.size > 100_000) { "verifyBundledTools: $entry too small (${e.size})" }
                println("verifyBundledTools: $entry ${e.size} bytes OK")
            }
        }
    }
}
