package com.xide.app.compile

import android.content.Context
import com.xide.app.toolchain.Installer
import com.xide.app.toolchain.LogBus
import com.xide.app.toolchain.Toolchain
import java.io.File
import java.io.InputStream
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

object Assemble {
    fun run(ctx: Context, projectId: String) {
        val repo = (ctx.applicationContext as com.xide.app.XideApp).projects
        val project = repo.get(projectId) ?: error("Project not found")
        val dir = repo.dir(projectId)
        val tc = Toolchain.probe(ctx)
        if (!tc.ready) {
            val why = tc.blocked ?: "SDK not ready. Open Settings and tap Download SDK."
            LogBus.job("failed", "Assemble blocked", why)
            return
        }
        // No !! on toolchain paths: if the SDK was deleted mid-run, fail clean
        // with a readable message instead of crashing the service.
        val jdkHomePath = tc.jdkHome
        val sdkHomePath = tc.sdkHome
        val launcherPath = tc.gradleLauncher
        if (jdkHomePath == null || sdkHomePath == null || launcherPath == null) {
            LogBus.job(
                "failed",
                "Assemble blocked",
                "Toolchain incomplete (JDK, SDK, or Gradle launcher missing). " +
                    "Open Settings and tap Download SDK to repair it.",
            )
            return
        }
        val javaHome = File(jdkHomePath)
        val javaBin = File(javaHome, "bin/java")
        if (!javaBin.exists()) {
            LogBus.job("failed", "Assemble blocked", "java missing at ${javaBin.path}")
            return
        }
        HostExec.prepareBins(ctx)
        // Flatten nested SDK dirs + write accepted licenses on existing
        // installs, and pin this project to the installed build-tools.
        // AGP 7.4.2 otherwise demands its default 30.0.3, tries to
        // auto-install it, and dies on unaccepted licenses.
        Installer.repairSdk(ctx)
        repairProjectBuildTools(dir)
        val sdk = File(sdkHomePath)
        installZipalignWrapper(ctx, sdk)
        File(dir, "local.properties").writeText("sdk.dir=${sdk.absolutePath.replace("\\", "\\\\")}\n")

        val launcher = File(launcherPath)
        val env = mutableMapOf<String, String>()
        HostExec.fillEnv(ctx, env, javaHome, sdk)
        val mark = File(ctx.cacheDir, "shim-mark.txt")
        mark.delete()
        env["XIDE_SHIM_MARK"] = mark.absolutePath

        LogBus.job("running", "Assemble ${project.name}", "Checking java — heap tags off")
        try {
            val verCmd = HostExec.armJava(ctx, javaHome, javaBin, listOf("-version"), env)
            val ver = HostExec.runCommand(verCmd, env, dir)
            ver.lineSequence().map { it.trim() }.firstOrNull { it.isNotBlank() }?.let { LogBus.add(it.take(2000)) }
            if (mark.exists()) LogBus.add("exec shim loaded — child tools can start")
            else LogBus.add("exec shim did not load — aapt2 may still be blocked")
        } catch (t: Throwable) {
            LogBus.job(
                "failed",
                "Assemble failed",
                "Cannot start java (${t.message ?: "error"}). Files are installed; Android refused to run them.",
            )
            return
        }

        val nativeAapt2 = HostExec.nativeTool(ctx, "libaapt2.so")
        if (nativeAapt2 == null) {
            // SDK aapt2 is ET_EXEC: W^X blocks exec from app data,
            // linker64 rejects it ("unexpected e_type: 2"), and this
            // phone rejects memfd exec. Without the bundled copy the
            // build cannot pass processDebugResources, so fail fast
            // instead of burning minutes in Gradle.
            LogBus.job(
                "failed",
                "Assemble blocked",
                "Bundled ARM64 aapt2 (libaapt2.so) missing from this xIDE build. " +
                    "Install xIDE 9.10 or newer, which bundles it.",
            )
            return
        }
        // AGP rejects the override unless the file is named exactly
        // "aapt2" ("Custom AAPT2 location does not point to an AAPT2
        // executable: .../libaapt2.so", seen on-device in 9.10), but
        // jniLibs entries must be named lib*.so. Bridge the two with
        // a symlink named "aapt2" in app data pointing at the bundled
        // binary: AGP sees the right name, the kernel execs the target
        // in nativeLibraryDir (exec of a plain file in app data is
        // W^X-blocked, following a symlink to the APK lib dir is not).
        val aapt = installAapt2Link(ctx, nativeAapt2)
        if (aapt == null) {
            LogBus.job(
                "failed",
                "Assemble blocked",
                "Could not create the aapt2 link AGP requires. " +
                    "Bundled aapt2 is at ${nativeAapt2.absolutePath}.",
            )
            return
        }
        try {
            // Exercise the exact path AGP will exec, so a broken link
            // shows up here instead of minutes into Gradle.
            HostExec.runCommand(listOf(aapt.absolutePath, "version"), env, dir)
                .lineSequence().map { it.trim() }.firstOrNull { it.isNotBlank() }
                ?.let { LogBus.add("aapt2 $it".take(2000)) }
        } catch (t: Throwable) {
            LogBus.add("aapt2 check failed: ${t.message?.take(500)}")
        }

        // Localhost Maven proxy: the on-device JDK 11 cannot TLS-handshake
        // with Maven Central, but Android can. Gradle talks HTTP to
        // 127.0.0.1 (ephemeral port, this assemble only); xIDE fetches the
        // real artifacts over verified HTTPS and caches them on disk.
        var proxy: MavenProxy? = null
        var initScript: File? = null
        try {
            val started = MavenProxy(File(ctx.filesDir, "maven-cache")) { LogBus.add(it) }
            started.start()
            proxy = started
            LogBus.add("Maven proxy on ${started.baseUrl} (loopback only, this build only)")
            if (started.preflight()) {
                LogBus.add("Maven proxy ok — kotlin-gradle-plugin POM fetched through Android TLS")
            } else {
                LogBus.add(
                    "Maven proxy preflight did not return 200 — check Wi-Fi; " +
                        "Gradle will still try through the proxy and cached artifacts may carry it",
                )
            }
            initScript = File(ctx.cacheDir, "xide-maven-proxy.init.gradle").apply {
                writeText(MavenProxy.initScript(started.baseUrl))
            }
        } catch (t: Throwable) {
            LogBus.add(
                "Maven proxy failed to start (${t.message ?: t.javaClass.simpleName}) — " +
                    "falling back to direct downloads, which the on-device JDK usually cannot do",
            )
            proxy?.stop()
            proxy = null
            initScript = null
        }

        val tlsFailureSeen = AtomicBoolean(false)
        try {
            LogBus.add("Gradle assembleDebug — first run needs Wi-Fi")
            val gradleArgs = mutableListOf(
                "-Xmx768m",
                "-Dfile.encoding=UTF-8",
                "-Djava.io.tmpdir=${env["TMPDIR"]}",
                "-Dorg.gradle.appname=gradle",
                "-Dkotlin.compiler.execution.strategy=in-process",
                "-classpath",
                launcher.absolutePath,
                "org.gradle.launcher.GradleMain",
                "--no-daemon",
                "--warning-mode", "none",
            )
            if (initScript != null) {
                gradleArgs += listOf("-I", initScript.absolutePath)
            }
            // AGP downloads an x86_64 aapt2 from Maven unless overridden;
            // point it at the "aapt2" link to the ARM64 binary bundled
            // in this APK (the libaapt2.so name itself is rejected).
            gradleArgs += "-Pandroid.aapt2FromMavenOverride=${aapt.absolutePath}"
            gradleArgs += ":app:assembleDebug"
            val cmd = HostExec.armJava(ctx, javaHome, javaBin, gradleArgs, env)

            val pb = ProcessBuilder(cmd)
                .directory(dir)
                .redirectErrorStream(true)
            val penv = pb.environment()
            env.forEach { (k, v) -> penv[k] = v }

            val proc = pb.start()
            val gobble = Thread { drain(proc.inputStream, tlsFailureSeen) }
            gobble.isDaemon = true
            gobble.start()
            val finished = proc.waitFor(25, TimeUnit.MINUTES)
            if (!finished) {
                proc.destroyForcibly()
                LogBus.job("failed", "Assemble timed out", "Stopped after 25 minutes")
                return
            }
            gobble.join(2000)
            val code = proc.exitValue()
            val apk = findApk(dir)
            if (code == 0 && apk != null) {
                val dest = File(ctx.getExternalFilesDir("apk") ?: ctx.filesDir, apk.name)
                dest.parentFile?.mkdirs()
                apk.copyTo(dest, overwrite = true)
                LogBus.job("success", "APK ready", "assembleDebug ok · ${dest.name}", dest.absolutePath)
            } else {
                if (tlsFailureSeen.get()) {
                    LogBus.add(
                        "Hint: a TLS handshake failed during dependency download. That is the " +
                            "on-device JDK 11 TLS stack being rejected upstream — the Maven proxy " +
                            "should route around it, so check the proxy lines above and your Wi-Fi, " +
                            "then assemble again. Copy the full log (Copy all) if it persists.",
                    )
                }
                LogBus.job(
                    "failed",
                    "Assemble failed",
                    if (apk == null) "Gradle exit $code — no APK" else "Gradle exit $code",
                )
            }
        } finally {
            proxy?.let {
                LogBus.add(
                    "Maven proxy stopped — ${it.requests.get()} requests, " +
                        "${it.cacheHits.get()} served from cache",
                )
                it.stop()
            }
            initScript?.delete()
        }
    }

    /** Pin existing projects to the build-tools xIDE actually installs. */
    private fun repairProjectBuildTools(dir: File) {
        val candidates = listOf(
            File(dir, "app/build.gradle.kts"),
            File(dir, "app/build.gradle"),
        )
        for (f in candidates) {
            if (!f.exists()) continue
            val text = f.readText()
            val pinned = when {
                text.contains("34.0.4") -> text
                Regex("""buildToolsVersion\s*=?\s*["'][^"']+["']""").containsMatchIn(text) ->
                    Regex("""buildToolsVersion\s*=?\s*["'][^"']+["']""")
                        .replace(text, "buildToolsVersion = \"34.0.4\"")
                text.contains("compileSdk") ->
                    Regex("""(compileSdk(?:Version)?\s*=?\s*\d+)""")
                        .replace(text, "$1\n                buildToolsVersion = \"34.0.4\"")
                else -> text
            }
            if (pinned != text) {
                f.writeText(pinned)
                LogBus.add("Pinned buildToolsVersion 34.0.4 in ${f.name} (AGP default 30.0.3 is not installed)")
            }
        }
    }

    /**
     * Create (or refresh) filesDir/native-tools/aapt2 as a symlink to
     * the bundled libaapt2.so, so AGP's aapt2FromMavenOverride name
     * check passes while exec still lands in nativeLibraryDir. The
     * native path changes on every reinstall, so recreate the link on
     * every Assemble. Falls back to a shell wrapper named "aapt2" if
     * symlink creation is refused. Returns null only if both fail.
     */
    private fun installAapt2Link(ctx: Context, native: File): File? {
        val dir = File(ctx.filesDir, "native-tools")
        val link = File(dir, "aapt2")
        return try {
            dir.mkdirs()
            // delete() removes the link itself, never the target.
            if (link.exists() || java.nio.file.Files.isSymbolicLink(link.toPath())) {
                link.delete()
            }
            java.nio.file.Files.createSymbolicLink(link.toPath(), native.toPath())
            // 9.12: the exec shim now resolves this link and lets the
            // kernel exec the ET_EXEC target directly; in 9.11 it
            // judged the /data link path, wrapped it, and linker64
            // rejected the daemon with "unexpected e_type: 2".
            LogBus.add("aapt2 link -> ${native.absolutePath}")
            link
        } catch (t: Throwable) {
            try {
                val script = "#!/system/bin/sh\nexec \"${native.absolutePath}\" \"\$@\"\n"
                link.writeText(script)
                link.setExecutable(true, false)
                LogBus.add("aapt2 wrapper -> bundled ARM64 aapt2 (symlink refused: ${t.message?.take(200)})")
                link
            } catch (t2: Throwable) {
                LogBus.add("aapt2 link/wrapper failed: ${t2.message?.take(300)}")
                null
            }
        }
    }

    /**
     * AGP execs zipalign from build-tools; that copy is ET_EXEC and cannot
     * run from app data. Replace it with a tiny shell wrapper that execs
     * the zipalign bundled in this APK's nativeLibraryDir.
     */
    private fun installZipalignWrapper(ctx: Context, sdk: File) {
        val native = HostExec.nativeTool(ctx, "libzipalign.so") ?: return
        val bt = File(sdk, "build-tools/34.0.4")
        if (!bt.isDirectory) return
        val zipalign = File(bt, "zipalign")
        val backup = File(bt, "zipalign.elf-orig")
        try {
            if (zipalign.exists() && HostExec.elfType(zipalign) != 0 && !backup.exists()) {
                zipalign.copyTo(backup, overwrite = false)
            }
            val script = "#!/system/bin/sh\nexec \"${native.absolutePath}\" \"\$@\"\n"
            if (!zipalign.exists() || zipalign.readText() != script) {
                zipalign.writeText(script)
                zipalign.setExecutable(true, false)
                LogBus.add("zipalign wrapper -> bundled ARM64 zipalign")
            }
        } catch (t: Throwable) {
            LogBus.add("zipalign wrapper failed: ${t.message?.take(300)}")
        }
    }

    private fun drain(stream: InputStream, tlsFailureSeen: AtomicBoolean) {
        stream.bufferedReader().use { r ->
            while (true) {
                val line = r.readLine() ?: break
                val t = line.trimEnd()
                if (t.isNotBlank()) {
                    if (t.contains("handshake_failure") ||
                        t.contains("SSLHandshakeException") ||
                        t.contains("PKIX path building failed")
                    ) {
                        tlsFailureSeen.set(true)
                    }
                    // 2000 chars, not 400: truncated lines hid the TLS root
                    // cause, and the transcript is copyable now.
                    LogBus.add(t.take(2000))
                }
            }
        }
    }

    private fun findApk(projectDir: File): File? {
        val out = File(projectDir, "app/build/outputs/apk")
        if (!out.exists()) return null
        return out.walkTopDown().filter { it.isFile && it.name.endsWith(".apk") }.maxByOrNull { it.lastModified() }
    }
}
