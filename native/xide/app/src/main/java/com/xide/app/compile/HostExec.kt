package com.xide.app.compile

import android.content.Context
import com.xide.app.toolchain.Archives
import com.xide.app.toolchain.LogBus
import com.xide.app.toolchain.Toolchain
import java.io.File

/** This phone rejects memfd exec and also rejects linker64 arguments that are not
 *  absolute paths. Java is started as `linker64 <jdk/bin/xide-launch>` with the
 *  real arguments stored in XIDE_ARGFILE. The launch file is libxide-java.so
 *  copied into jdk/bin so its RPATH can see libjli.so. */
object HostExec {
    fun elfClass(file: File): Int {
        return try {
            file.inputStream().use { input ->
                val b = ByteArray(5)
                if (input.read(b) < 5) return 0
                if (b[0] != 0x7f.toByte() || b[1] != 'E'.code.toByte() || b[2] != 'L'.code.toByte() || b[3] != 'F'.code.toByte()) {
                    return 0
                }
                if (b[4].toInt() == 2) 64 else 32
            }
        } catch (_: Throwable) {
            0
        }
    }

    /** ELF e_type: 2 = ET_EXEC (non-PIE, linker64 refuses it), 3 = ET_DYN/PIE. */
    fun elfType(file: File): Int {
        return try {
            file.inputStream().use { input ->
                val b = ByteArray(18)
                if (input.read(b) < 18) return 0
                if (b[0] != 0x7f.toByte() || b[1] != 'E'.code.toByte()) return 0
                (b[16].toInt() and 0xff) or ((b[17].toInt() and 0xff) shl 8)
            }
        } catch (_: Throwable) {
            0
        }
    }

    /**
     * Tool bundled in the APK as a jniLib (libaapt2.so / libzipalign.so).
     * Files in nativeLibraryDir may be exec'd directly by the kernel even
     * when they are ET_EXEC, which is how ReVanced Manager ships aapt2;
     * the same binary under app data cannot run: exec is W^X-blocked and
     * linker64 rejects ET_EXEC with "unexpected e_type: 2".
     */
    fun nativeTool(ctx: Context, name: String): File? {
        val dir = ctx.applicationInfo.nativeLibraryDir ?: return null
        val file = File(dir, name)
        return if (file.exists()) file else null
    }

    fun runner(ctx: Context): File? {
        val dir = ctx.applicationInfo.nativeLibraryDir ?: return null
        val file = File(dir, "libxide-run.so")
        return if (file.exists()) file else null
    }

    fun command(binary: File, args: List<String>, runner: File?): List<String> {
        binary.setExecutable(true, false)
        if (runner != null && runner.canExecute()) {
            return listOf(runner.absolutePath, binary.absolutePath) + args
        }
        val cls = elfClass(binary)
        if (cls == 0) return listOf("/system/bin/sh", binary.absolutePath) + args
        val linker = if (cls == 64) "/system/bin/linker64" else "/system/bin/linker"
        if (!File(linker).exists()) return listOf(binary.absolutePath) + args
        return listOf(linker, binary.absolutePath) + args
    }

    fun preload(ctx: Context): String? {
        val dir = ctx.applicationInfo.nativeLibraryDir ?: return null
        val lib = File(dir, "libxide-exec.so")
        return if (lib.exists()) lib.absolutePath else null
    }

    fun fillEnv(ctx: Context, env: MutableMap<String, String>, javaHome: File, sdk: File) {
        val tmp = File(ctx.cacheDir, "compile").also { it.mkdirs() }
        val libDir = File(javaHome, "lib")
        val serverDir = File(javaHome, "lib/server")
        val jli = File(javaHome, "lib/jli")
        val ld = listOf(serverDir, jli, libDir).filter { it.exists() }.joinToString(":")
        env["JAVA_HOME"] = javaHome.absolutePath
        env["ANDROID_HOME"] = sdk.absolutePath
        env["ANDROID_SDK_ROOT"] = sdk.absolutePath
        env["GRADLE_USER_HOME"] = Toolchain.gradleUser(ctx).also { it.mkdirs() }.absolutePath
        env["HOME"] = ctx.filesDir.absolutePath
        env["TMPDIR"] = tmp.absolutePath
        env["LANG"] = "C.UTF-8"
        if (ld.isNotBlank()) {
            val prev = env["LD_LIBRARY_PATH"]
            env["LD_LIBRARY_PATH"] = if (prev.isNullOrBlank()) ld else "$ld:$prev"
        }
        val javaBin = File(javaHome, "bin")
        val bt = File(sdk, "build-tools").listFiles()?.maxByOrNull { it.name }
        val path = env["PATH"] ?: "/system/bin:/system/xbin"
        env["PATH"] = listOfNotNull(javaBin.absolutePath, bt?.absolutePath, path).joinToString(":")
        val pre = preload(ctx)
        if (pre != null) {
            val prev = env["LD_PRELOAD"]
            env["LD_PRELOAD"] = if (prev.isNullOrBlank()) pre else "$pre:$prev"
        }
        val javaLauncher = File(ctx.applicationInfo.nativeLibraryDir ?: "", "libxide-java.so")
        if (javaLauncher.exists()) env["XIDE_JAVA_BIN"] = javaLauncher.absolutePath
        val argvDir = File(ctx.filesDir, "argv").also { it.mkdirs() }
        env["XIDE_ARGV_DIR"] = argvDir.absolutePath
        stageLaunch(ctx, javaHome)?.let { env["XIDE_LAUNCH"] = it.absolutePath }
    }

    /** Copy the linker-loaded java stub next to the real java binary. */
    fun stageLaunch(ctx: Context, javaHome: File): File? {
        val src = File(ctx.applicationInfo.nativeLibraryDir ?: return null, "libxide-java.so")
        if (!src.exists()) return null
        val dest = File(javaHome, "bin/xide-launch")
        dest.parentFile?.mkdirs()
        if (!dest.exists() || dest.length() != src.length()) src.copyTo(dest, overwrite = true)
        dest.setReadable(true, false)
        return dest
    }

    /** Command line is only absolute paths. Arguments are restored by libxide-exec.so. */
    fun arm(binary: File, args: List<String>, env: MutableMap<String, String>): List<String> {
        val dir = File(env["XIDE_ARGV_DIR"] ?: error("argv dir missing"))
        dir.mkdirs()
        val file = File(dir, "args-${System.nanoTime()}")
        file.outputStream().use { out ->
            for (arg in args) {
                out.write(arg.toByteArray(Charsets.UTF_8))
                out.write(0)
            }
        }
        env["XIDE_ARGFILE"] = file.absolutePath
        env["XIDE_ARGV0"] = binary.absolutePath
        env["XIDE_EXE"] = binary.absolutePath
        val linker = if (elfClass(binary) == 32) "/system/bin/linker" else "/system/bin/linker64"
        return listOf(linker, binary.absolutePath)
    }

    /** Java stub reads XIDE_ARGFILE itself. aapt2 sets XIDE_INJECT_ARGV so the shim restores argv. */
    fun armJava(ctx: Context, javaHome: File, javaBin: File, args: List<String>, env: MutableMap<String, String>): List<String> {
        val launch = stageLaunch(ctx, javaHome) ?: error("java launcher missing from the app")
        env["JAVA_HOME"] = javaHome.absolutePath
        env["XIDE_INJECT_ARGV"] = "0"
        val delegated = arm(javaBin, args, env)
        env["XIDE_LAUNCH"] = launch.absolutePath
        return listOf(delegated[0], launch.absolutePath)
    }

    fun armTool(binary: File, args: List<String>, env: MutableMap<String, String>): List<String> {
        val cmd = arm(binary, args, env)
        env["XIDE_INJECT_ARGV"] = "1"
        return cmd
    }

    fun runCommand(cmd: List<String>, env: Map<String, String>, dir: File): String {
        LogBus.add(cmd.joinToString(" "))
        val pb = ProcessBuilder(cmd).directory(dir).redirectErrorStream(true)
        val e = pb.environment()
        env.forEach { (k, v) -> e[k] = v }
        val proc = pb.start()
        val text = proc.inputStream.bufferedReader().use { it.readText() }
        val code = proc.waitFor()
        if (code != 0) {
            val tail = text.lineSequence().map { it.trim() }.filter { it.isNotBlank() }.toList().takeLast(8)
            error(if (tail.isEmpty()) "exit $code" else tail.joinToString(" | "))
        }
        return text
    }

    /** Run a private ELF (java, aapt2) and return combined output. Throws on non-zero. */
    fun runCaptured(binary: File, args: List<String>, env: Map<String, String>, dir: File, mark: File?, runner: File?): String {
        val cmd = command(binary, args, runner)
        val pb = ProcessBuilder(cmd).directory(dir).redirectErrorStream(true)
        val e = pb.environment()
        env.forEach { (k, v) -> e[k] = v }
        if (mark != null) e["XIDE_SHIM_MARK"] = mark.absolutePath
        LogBus.add(cmd.joinToString(" "))
        val proc = pb.start()
        val text = proc.inputStream.bufferedReader().use { it.readText() }
        val code = proc.waitFor()
        if (code != 0) {
            val tail = text.lineSequence().map { it.trim() }.filter { it.isNotBlank() }.toList().takeLast(6)
            error(if (tail.isEmpty()) "exit $code" else tail.joinToString(" | "))
        }
        return text
    }

    fun prepareBins(ctx: Context) {
        Archives.chmodTree(Toolchain.jdkHome(ctx))
        Archives.chmodTree(Toolchain.sdkHome(ctx))
        Archives.chmodTree(Toolchain.gradleHome(ctx))
    }
}
