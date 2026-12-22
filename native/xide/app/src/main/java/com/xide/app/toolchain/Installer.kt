package com.xide.app.toolchain

import android.content.Context
import java.io.File

object Installer {
    private const val JDK_A64 =
        "https://github.com/AndroidIDEOfficial/androidide-tools/releases/download/jdk-11/jdk11-aarch64.tar.xz"
    private const val JDK_ARM =
        "https://github.com/AndroidIDEOfficial/androidide-tools/releases/download/jdk-11/jdk11-aarch32.tar.xz"
    private const val SDK =
        "https://github.com/AndroidIDEOfficial/androidide-tools/releases/download/sdk/android-sdk.tar.xz"
    private const val BT_A64 =
        "https://github.com/AndroidIDEOfficial/androidide-tools/releases/download/v34.0.4/build-tools-34.0.4-aarch64.tar.xz"
    private const val BT_ARM =
        "https://github.com/AndroidIDEOfficial/androidide-tools/releases/download/v34.0.4/build-tools-34.0.4-arm.tar.xz"
    private const val BT_X64 =
        "https://github.com/AndroidIDEOfficial/androidide-tools/releases/download/v34.0.4/build-tools-34.0.4-x86_64.tar.xz"
    private const val PT_A64 =
        "https://github.com/AndroidIDEOfficial/androidide-tools/releases/download/v34.0.4/platform-tools-34.0.4-aarch64.tar.xz"
    private const val PT_ARM =
        "https://github.com/AndroidIDEOfficial/androidide-tools/releases/download/v34.0.4/platform-tools-34.0.4-arm.tar.xz"
    private const val PT_X64 =
        "https://github.com/AndroidIDEOfficial/androidide-tools/releases/download/v34.0.4/platform-tools-34.0.4-x86_64.tar.xz"
    private const val PLATFORM =
        "https://dl.google.com/android/repository/platform-33_r02.zip"
    private const val GRADLE =
        "https://services.gradle.org/distributions/gradle-7.6.4-bin.zip"

    fun install(ctx: Context) {
        val abi = Toolchain.abi()
        LogBus.job("running", "Download SDK", "CPU $abi")
        val free = Toolchain.freeBytes(ctx)
        if (free in 1 until 3L * 1024 * 1024 * 1024) {
            LogBus.add("Warning: about ${free / (1024 * 1024)} MB free. Need ~3 GB.")
        }
        val root = Toolchain.root(ctx)
        val cache = File(root, "cache").also { it.mkdirs() }
        repairSdk(ctx)

        when (abi) {
            "aarch64", "arm" -> {
                fetchExtract(
                    ctx, cache, "jdk.tar.xz",
                    if (abi == "aarch64") JDK_A64 else JDK_ARM,
                    Toolchain.jdkHome(ctx), tarxz = true, skipIf = { Toolchain.findJava(it) != null },
                    "JDK 11",
                )
            }
            else -> LogBus.add("No JDK tarball for $abi — Kotlin assemble needs ARM64.")
        }

        fetchExtract(ctx, cache, "android-sdk.tar.xz", SDK, Toolchain.sdkHome(ctx), tarxz = true, skipIf = {
            it.exists() && (it.list()?.isNotEmpty() == true)
        }, "Android SDK layout")

        val btUrl = when (abi) {
            "aarch64" -> BT_A64
            "arm" -> BT_ARM
            "x86_64" -> BT_X64
            else -> null
        }
        if (btUrl != null) {
            val tmp = File(cache, "build-tools-extract")
            fetchExtract(ctx, cache, "build-tools.tar.xz", btUrl, tmp, tarxz = true, skipIf = {
                Toolchain.findAapt2(Toolchain.sdkHome(ctx)) != null
            }, "build-tools 34.0.4")
            placeNamed(tmp, File(Toolchain.sdkHome(ctx), "build-tools/34.0.4"), "aapt2")
        }

        val ptUrl = when (abi) {
            "aarch64" -> PT_A64
            "arm" -> PT_ARM
            "x86_64" -> PT_X64
            else -> null
        }
        if (ptUrl != null) {
            val ptTmp = File(cache, "platform-tools-extract")
            fetchExtract(
                ctx, cache, "platform-tools.tar.xz", ptUrl,
                ptTmp,
                tarxz = true,
                skipIf = { File(Toolchain.sdkHome(ctx), "platform-tools/adb").exists() },
                "platform-tools",
            )
            placeNamed(ptTmp, File(Toolchain.sdkHome(ctx), "platform-tools"), "adb")
        }

        fetchExtract(
            ctx, cache, "platform-33.zip", PLATFORM,
            File(cache, "platform-33"),
            tarxz = false,
            skipIf = { Toolchain.findAndroidJar(Toolchain.sdkHome(ctx)) != null },
            "android-33 platform",
        )
        placeNamed(File(cache, "platform-33"), File(Toolchain.sdkHome(ctx), "platforms/android-33"), "android.jar")

        fetchExtract(
            ctx, cache, "gradle-7.6.4-bin.zip", GRADLE,
            Toolchain.gradleHome(ctx),
            tarxz = false,
            skipIf = { Toolchain.findLauncher(it) != null },
            "Gradle 7.6.4",
        )

        Archives.chmodTree(Toolchain.jdkHome(ctx))
        Archives.chmodTree(Toolchain.sdkHome(ctx))
        Archives.chmodTree(Toolchain.gradleHome(ctx))
        repairSdk(ctx)

        val status = Toolchain.probe(ctx)
        if (status.ready) {
            LogBus.job("success", "SDK ready", "Ready · ${status.labels.joinToString(" · ")}")
        } else {
            val missing = buildList {
                if (!status.jdk) add("JDK")
                if (!status.gradle) add("Gradle")
                if (!status.aapt2) add("aapt2")
                if (!status.androidJar) add("android.jar")
            }
            LogBus.job("failed", "SDK incomplete", status.blocked ?: "Missing: ${missing.joinToString(" · ")}")
        }
    }

    /**
     * Repair an existing SDK install in place, no re-download:
     *  - flatten nested layouts the archives produce (android-sdk/android-sdk,
     *    platform-tools/platform-tools, platforms/android-33/android-33), which
     *    made AGP report "inconsistent location" for patcher/platforms/tools;
     *  - write accepted SDK license hashes. Without them AGP tries to
     *    auto-install its default build-tools (30.0.3 for AGP 7.4.2) and
     *    fails on "licences have not been accepted" even though 34.0.4 is
     *    already installed. Templates also pin buildToolsVersion=34.0.4.
     */
    fun repairSdk(ctx: Context) {
        val sdk = Toolchain.sdkHome(ctx)
        if (!sdk.exists()) return
        flatten(File(sdk, "android-sdk"), sdk)
        flatten(File(sdk, "platform-tools/platform-tools"), File(sdk, "platform-tools"))
        flatten(File(sdk, "platforms/android-33/android-33"), File(sdk, "platforms/android-33"))
        writeLicenses(sdk)
    }

    private fun flatten(nested: File, parent: File) {
        if (!nested.isDirectory) return
        nested.listFiles()?.forEach { child ->
            val dest = File(parent, child.name)
            when {
                !dest.exists() -> {
                    if (!child.renameTo(dest)) {
                        child.copyRecursively(dest, overwrite = false)
                        child.deleteRecursively()
                    }
                }
                child.isDirectory && dest.isDirectory -> {
                    flatten(child, dest)
                    child.delete()
                }
                else -> child.deleteRecursively()
            }
        }
        nested.delete()
    }

    private fun writeLicenses(sdk: File) {
        val dir = File(sdk, "licenses").also { it.mkdirs() }
        // Standard accepted-license hashes sdkmanager writes after --licenses.
        val licenses = mapOf(
            "android-sdk-license" to listOf(
                "8933bad161af4178b1185d1a37fbf41ea5269c55",
                "d56f5187479451eabf01fb78af6dfcb131a6481e",
                "24333f8a63b6825ea9c5514f83c2829b004d1fee",
            ),
            "android-sdk-preview-license" to listOf(
                "84831b9409646a918e30573bab4c9c91346d8abd",
            ),
            "android-googletv-license" to listOf(
                "d975f751698a77b662f1254ddbeed3901e976f5a",
            ),
            "android-googlexr-license" to listOf(
                "84831b9409646a918e30573bab4c9c91346d8abd",
            ),
            "google-gdk-license" to listOf(
                "33b6a2b64607f11b759f320ef9dff4ae5c47d97a",
            ),
            "intel-android-extra-license" to listOf(
                "d975f751698a77b662f1254ddbeed3901e976f5a",
            ),
            "mips-android-sysimage-license" to listOf(
                "e9acab5b5fbb5a73c68c515a9b2d450c2d8a5c9a",
            ),
        )
        for ((name, hashes) in licenses) {
            val f = File(dir, name)
            val existing = if (f.exists()) f.readLines().map { it.trim() }.toSet() else emptySet()
            val merged = (existing + hashes).filter { it.isNotBlank() }
            f.writeText("\n" + merged.joinToString("\n") + "\n")
        }
    }

    private fun fetchExtract(
        ctx: Context,
        cache: File,
        fileName: String,
        url: String,
        dest: File,
        tarxz: Boolean,
        skipIf: (File) -> Boolean,
        label: String,
    ) {
        if (skipIf(dest)) {
            LogBus.add("$label already present")
            return
        }
        LogBus.add("Downloading $label")
        val archive = File(cache, fileName)
        if (!archive.exists() || archive.length() < 1024) {
            Downloads.get(url, archive) { LogBus.add(it) }
        } else {
            LogBus.add("Using cached $fileName")
        }
        dest.mkdirs()
        LogBus.add("Extracting $label")
        if (tarxz) Archives.extractTarXz(archive, dest) else Archives.extractZip(archive, dest)
        Archives.chmodTree(dest)
        LogBus.add("Installed $label")
    }

    private fun placeNamed(from: File, to: File, marker: String) {
        if (File(to, marker).exists()) return
        if (!from.exists()) return
        val found = from.walkTopDown().firstOrNull { it.isFile && it.name == marker } ?: return
        val parent = found.parentFile ?: return
        to.parentFile?.mkdirs()
        if (to.exists()) return
        if (!parent.renameTo(to)) {
            parent.copyRecursively(to, overwrite = true)
        }
    }
}
