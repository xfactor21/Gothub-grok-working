package com.xide.app.compile

import com.xide.app.BuildConfig
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.security.MessageDigest
import java.util.Properties
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Localhost Maven proxy (xIDE 9.08).
 *
 * The on-device JDK 11 TLS stack is rejected by Maven Central
 * ("Received fatal alert: handshake_failure"), so Gradle on the phone cannot
 * download dependencies over HTTPS. Android's own TLS stack works fine.
 *
 * This proxy bridges the two: Gradle talks plain HTTP to 127.0.0.1 on an
 * ephemeral port (only while an assemble runs), and xIDE fetches the real
 * artifact over verified HTTPS and streams it back. Responses are disk-cached
 * under filesDir/maven-cache so rebuilds are fast and can work offline.
 *
 * URL mapping (see [initScript] for the Gradle side):
 *   /maven-central/<path>  -> https://repo.maven.apache.org/maven2/<path>
 *   /google/<path>         -> https://dl.google.com/dl/android/maven2/<path>
 *   /plugins/<path>        -> https://plugins.gradle.org/m2/<path>
 *   /gradle-plugins/<path> -> https://repo.gradle.org/gradle/libs-releases/<path>
 *   /repo/<host>/<path>    -> https://<host>/<path>   (any other https repo)
 *
 * Security: binds loopback only, ephemeral port, lives only for one assemble.
 * Upstream TLS is fully verified by Android. An Authorization header sent by
 * Gradle (private repos) is forwarded upstream and such responses are never
 * cached.
 */
class MavenProxy(
    private val cacheDir: File,
    private val log: (String) -> Unit,
) {
    private val running = AtomicBoolean(false)
    private var server: ServerSocket? = null
    private var acceptThread: Thread? = null
    private val pool = Executors.newCachedThreadPool { r ->
        Thread(r, "xide-maven-proxy").apply { isDaemon = true }
    }

    val requests = AtomicInteger(0)
    val cacheHits = AtomicInteger(0)

    var port: Int = -1
        private set

    val baseUrl: String get() = "http://127.0.0.1:$port"

    /** Binds 127.0.0.1 on an ephemeral port and starts accepting. Returns the port. */
    fun start(): Int {
        cacheDir.mkdirs()
        val socket = ServerSocket(0, 64, InetAddress.getByName("127.0.0.1"))
        server = socket
        port = socket.localPort
        running.set(true)
        acceptThread = Thread({
            while (running.get()) {
                try {
                    val client = socket.accept()
                    pool.execute { handle(client) }
                } catch (_: IOException) {
                    if (running.get()) {
                        // Transient accept failure; keep serving.
                        try { Thread.sleep(50) } catch (_: InterruptedException) { }
                    }
                }
            }
        }, "xide-maven-proxy-accept").apply { isDaemon = true; start() }
        return port
    }

    fun stop() {
        running.set(false)
        try { server?.close() } catch (_: IOException) { }
        server = null
        pool.shutdownNow()
    }

    /**
     * Self-test through the real proxy path (loopback socket -> proxy ->
     * upstream HTTPS -> cache): fetch the Kotlin Gradle plugin POM, the exact
     * artifact whose TLS handshake failed before 9.08. Returns true on HTTP 200.
     */
    fun preflight(): Boolean {
        return try {
            Socket(InetAddress.getByName("127.0.0.1"), port).use { socket ->
                socket.soTimeout = 45_000
                val out = socket.getOutputStream()
                out.write(
                    (
                        "GET /maven-central/org/jetbrains/kotlin/kotlin-gradle-plugin/" +
                            "1.8.22/kotlin-gradle-plugin-1.8.22.pom HTTP/1.1\r\n" +
                            "Host: 127.0.0.1:$port\r\nConnection: close\r\n\r\n"
                        ).toByteArray(Charsets.US_ASCII),
                )
                out.flush()
                val statusLine = socket.getInputStream().bufferedReader()
                    .readLine().orEmpty()
                statusLine.contains(" 200")
            }
        } catch (t: Throwable) {
            log("Maven proxy preflight error: ${t.message ?: t.javaClass.simpleName}")
            false
        }
    }

    private fun handle(client: Socket) {
        try {
            client.soTimeout = 120_000
            val input = BufferedInputStream(client.getInputStream())
            val requestLine = readLine(input) ?: return
            val parts = requestLine.split(' ')
            if (parts.size < 2) return
            val method = parts[0].uppercase()
            val rawPath = parts[1]

            var authorization: String? = null
            while (true) {
                val header = readLine(input) ?: break
                if (header.isEmpty()) break
                val colon = header.indexOf(':')
                if (colon > 0 && header.substring(0, colon).trim()
                        .equals("Authorization", ignoreCase = true)
                ) {
                    authorization = header.substring(colon + 1).trim()
                }
            }

            val out = BufferedOutputStream(client.getOutputStream())
            if (method != "GET" && method != "HEAD") {
                writeStatus(out, 405, "Method Not Allowed", "text/plain", null)
                out.write("xIDE Maven proxy: only GET/HEAD\n".toByteArray())
                out.flush()
                return
            }

            val upstream = upstreamUrl(rawPath)
            if (upstream == null) {
                writeStatus(out, 404, "Not Found", "text/plain", null)
                out.write("xIDE Maven proxy: unknown repo prefix in $rawPath\n".toByteArray())
                out.flush()
                return
            }

            requests.incrementAndGet()
            serve(out, method, upstream, authorization)
            out.flush()
        } catch (_: Throwable) {
            // Client went away or upstream failed mid-stream; Gradle will retry
            // or report the missing artifact. Nothing useful to log per-request.
        } finally {
            try { client.close() } catch (_: IOException) { }
        }
    }

    private fun serve(out: OutputStream, method: String, upstream: String, authorization: String?) {
        val cacheable = authorization == null
        val cacheFile = if (cacheable) cacheFileFor(upstream) else null
        val metaFile = cacheFile?.let { File(it.parentFile, it.name + ".meta") }

        if (cacheFile != null && metaFile != null && cacheFile.isFile && metaFile.isFile &&
            isFresh(upstream, metaFile)
        ) {
            val meta = Properties().apply {
                metaFile.inputStream().use { load(it) }
            }
            cacheHits.incrementAndGet()
            writeStatus(
                out, 200, "OK",
                meta.getProperty("contentType"),
                cacheFile.length(),
            )
            if (method == "GET") {
                cacheFile.inputStream().use { it.copyTo(out, 64 * 1024) }
            }
            return
        }

        fetchUpstream(out, method, upstream, authorization, cacheFile, metaFile)
    }

    private fun fetchUpstream(
        out: OutputStream,
        method: String,
        upstream: String,
        authorization: String?,
        cacheFile: File?,
        metaFile: File?,
    ) {
        var current = upstream
        repeat(8) {
            val conn = (URL(current).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                requestMethod = method
                setRequestProperty("User-Agent", "xIDE/${BuildConfig.VERSION_NAME} (Maven proxy)")
                setRequestProperty("Accept", "*/*")
                if (authorization != null) {
                    setRequestProperty("Authorization", authorization)
                }
                connectTimeout = 30_000
                readTimeout = 60_000
            }
            val code = conn.responseCode
            if (code in 300..399) {
                val next = conn.getHeaderField("Location")
                conn.disconnect()
                if (next.isNullOrBlank()) {
                    writeStatus(out, 502, "Bad Gateway", "text/plain", null)
                    if (method == "GET") {
                        out.write("xIDE Maven proxy: redirect without Location for $upstream\n".toByteArray())
                    }
                    return
                }
                current = if (next.startsWith("http")) next else URL(URL(current), next).toString()
                return@repeat
            }

            // 404 (and any other status) passes through untouched so Gradle
            // falls through to the next repository exactly as it would direct.
            val contentType = conn.contentType
            val length = conn.contentLengthLong.takeIf { it >= 0 }
            writeStatus(out, code, reasonPhrase(code), contentType, length)

            if (method == "HEAD" || code !in 200..299) {
                if (method == "GET" && code !in 200..299) {
                    // Forward the upstream error body if there is one.
                    try {
                        conn.errorStream?.use { it.copyTo(out, 16 * 1024) }
                    } catch (_: IOException) { }
                }
                conn.disconnect()
                return
            }

            // Stream to Gradle and tee into the disk cache (temp file first, so
            // an interrupted download never leaves a truncated "cached" file).
            // Unique temp name per thread: concurrent fetches of the same
            // artifact must not interleave writes into one .part file.
            val tmp = cacheFile?.let {
                File(it.parentFile, it.name + "." + Thread.currentThread().id + ".part")
            }
            var tmpOut: FileOutputStream? = null
            try {
                if (tmp != null) {
                    tmp.parentFile?.mkdirs()
                    tmpOut = FileOutputStream(tmp)
                }
                conn.inputStream.use { body ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = body.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        tmpOut?.write(buf, 0, n)
                    }
                }
                out.flush()
                tmpOut?.close()
                tmpOut = null
                if (tmp != null && cacheFile != null && metaFile != null) {
                    if (cacheFile.exists()) cacheFile.delete()
                    if (!tmp.renameTo(cacheFile)) {
                        tmp.copyTo(cacheFile, overwrite = true)
                        tmp.delete()
                    }
                    val meta = Properties().apply {
                        setProperty("url", upstream)
                        setProperty("fetchedAt", System.currentTimeMillis().toString())
                        if (contentType != null) setProperty("contentType", contentType)
                    }
                    metaFile.outputStream().use { meta.store(it, "xIDE Maven cache") }
                }
            } catch (t: Throwable) {
                tmp?.delete()
                throw t
            } finally {
                try { tmpOut?.close() } catch (_: IOException) { }
                conn.disconnect()
            }
            return
        }
        writeStatus(out, 502, "Bad Gateway", "text/plain", null)
        if (method == "GET") {
            out.write("xIDE Maven proxy: too many redirects for $upstream\n".toByteArray())
        }
    }

    private fun isFresh(upstream: String, metaFile: File): Boolean {
        val fetchedAt = try {
            val meta = Properties().apply { metaFile.inputStream().use { load(it) } }
            meta.getProperty("fetchedAt")?.toLongOrNull() ?: 0L
        } catch (_: Throwable) {
            0L
        }
        val age = System.currentTimeMillis() - fetchedAt
        val path = upstream.substringBefore('?').lowercase()
        return when {
            // Snapshot metadata moves; keep it short.
            path.contains("-snapshot") -> age < 5 * 60_000L
            // Version listings: an hour is plenty for on-device builds.
            path.endsWith("maven-metadata.xml") -> age < 60 * 60_000L
            // Released artifacts (.jar/.aar/.pom/.module/...) are immutable.
            else -> true
        }
    }

    private fun cacheFileFor(upstream: String): File {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(upstream.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        // Two-level fan-out keeps any single directory small.
        return File(File(cacheDir, digest.substring(0, 2)), digest)
    }

    private fun upstreamUrl(rawPath: String): String? {
        // Accept both origin-form (/maven-central/...) and absolute-form
        // (http://127.0.0.1:port/maven-central/...) request targets.
        val target = if (rawPath.startsWith("http://") || rawPath.startsWith("https://")) {
            val afterScheme = rawPath.substringAfter("://")
            val slash = afterScheme.indexOf('/')
            if (slash < 0) "/" else afterScheme.substring(slash)
        } else {
            rawPath
        }
        val path = target.substringBefore('?')
        val query = target.substringAfter('?', "")
        val suffix = if (query.isEmpty()) "" else "?$query"
        for ((prefix, base) in PREFIXES) {
            if (path == prefix || path.startsWith("$prefix/")) {
                val rest = path.removePrefix(prefix).trimStart('/')
                return base + rest + suffix
            }
        }
        // Generic mapping: /repo/<host>/<path...> -> https://<host>/<path...>
        // Host may carry a port as <host>_<port> (a literal ':' is awkward in
        // some Gradle URL handling).
        if (path.startsWith("/repo/")) {
            val rest = path.removePrefix("/repo/")
            val slash = rest.indexOf('/')
            if (slash <= 0) return null
            var host = rest.substring(0, slash)
            val tail = rest.substring(slash + 1)
            val underscore = host.lastIndexOf('_')
            if (underscore > 0 && host.substring(underscore + 1).all { it.isDigit() }) {
                host = host.substring(0, underscore) + ":" + host.substring(underscore + 1)
            }
            if (host.isBlank() || host.contains('@')) return null
            return "https://$host/$tail$suffix"
        }
        return null
    }

    private fun writeStatus(
        out: OutputStream,
        code: Int,
        reason: String,
        contentType: String?,
        length: Long?,
    ) {
        val head = buildString {
            append("HTTP/1.1 ").append(code).append(' ').append(reason).append("\r\n")
            if (!contentType.isNullOrBlank()) {
                append("Content-Type: ").append(contentType).append("\r\n")
            }
            if (length != null) {
                append("Content-Length: ").append(length).append("\r\n")
            }
            append("Connection: close\r\n\r\n")
        }
        out.write(head.toByteArray(Charsets.US_ASCII))
    }

    private fun reasonPhrase(code: Int): String = when (code) {
        200 -> "OK"
        201 -> "Created"
        204 -> "No Content"
        301 -> "Moved Permanently"
        302 -> "Found"
        304 -> "Not Modified"
        400 -> "Bad Request"
        401 -> "Unauthorized"
        403 -> "Forbidden"
        404 -> "Not Found"
        405 -> "Method Not Allowed"
        500 -> "Internal Server Error"
        502 -> "Bad Gateway"
        503 -> "Service Unavailable"
        else -> "Status"
    }

    private fun readLine(input: BufferedInputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val b = input.read()
            if (b < 0) return if (sb.isEmpty()) null else sb.toString()
            if (b == '\n'.code) {
                if (sb.isNotEmpty() && sb[sb.length - 1] == '\r') {
                    sb.deleteCharAt(sb.length - 1)
                }
                return sb.toString()
            }
            sb.append(b.toChar())
            if (sb.length > 16_384) return sb.toString()
        }
    }

    companion object {
        private val PREFIXES = listOf(
            "/maven-central" to "https://repo.maven.apache.org/maven2/",
            "/google" to "https://dl.google.com/dl/android/maven2/",
            "/plugins" to "https://plugins.gradle.org/m2/",
            "/gradle-plugins" to "https://repo.gradle.org/gradle/libs-releases/",
        )

        /**
         * Gradle init script (Groovy, works on Gradle 7.6.4) that rewrites
         * every declared Maven/Ivy repository URL to this proxy. Known repos
         * map to the pretty prefixes above; any other https repo maps through
         * the generic /repo/<host>/... route, so user-added dependencies work
         * too, not just the template ones.
         *
         * allowInsecureProtocol is set only on repositories rewritten to the
         * loopback proxy. FAIL_ON_PROJECT_REPOS is left untouched: this script
         * rewrites URLs, it does not add project repositories.
         */
        fun initScript(baseUrl: String): String = """
            // Generated by xIDE ${BuildConfig.VERSION_NAME} for one assemble run.
            // Routes Gradle dependency downloads through xIDE's localhost Maven
            // proxy because the on-device JDK 11 TLS stack is rejected by
            // Maven Central. Safe to delete; regenerated every build.
            def xideProxyBase = '$baseUrl'

            def xideRewriteRepo = { repo ->
                try {
                    if (!repo.hasProperty('url') || repo.url == null) return
                    def original = repo.url.toString()
                    if (original.startsWith(xideProxyBase)) return
                    def uri = new URI(original)
                    if (uri.scheme != 'https' && uri.scheme != 'http') return
                    def path = uri.path ?: ''
                    def mapped = null
                    if (uri.host == 'repo.maven.apache.org' || uri.host == 'repo1.maven.org' ||
                            uri.host == 'repo.maven-central.storage-download.googleapis.com') {
                        def rest = path.startsWith('/maven2') ? path.substring('/maven2'.length()) : path
                        mapped = xideProxyBase + '/maven-central' + rest
                    } else if (uri.host == 'dl.google.com' && path.startsWith('/dl/android/maven2')) {
                        mapped = xideProxyBase + '/google' + path.substring('/dl/android/maven2'.length())
                    } else if (uri.host == 'maven.google.com') {
                        mapped = xideProxyBase + '/google' + path
                    } else if (uri.host == 'plugins.gradle.org' && path.startsWith('/m2')) {
                        mapped = xideProxyBase + '/plugins' + path.substring('/m2'.length())
                    } else if (uri.host == 'repo.gradle.org' && path.startsWith('/gradle/libs-releases')) {
                        mapped = xideProxyBase + '/gradle-plugins' + path.substring('/gradle/libs-releases'.length())
                    } else {
                        def host = uri.host
                        if (uri.port > 0) host = host + '_' + uri.port
                        mapped = xideProxyBase + '/repo/' + host + path
                    }
                    if (!mapped.endsWith('/')) mapped = mapped + '/'
                    repo.url = mapped
                    if (repo.hasProperty('allowInsecureProtocol')) {
                        repo.allowInsecureProtocol = true
                    }
                    println "[xIDE] repo " + original + " -> " + mapped
                } catch (Exception e) {
                    println "[xIDE] could not rewrite repo " + repo + ": " + e.message
                }
            }

            def xideRewriteAll = { repos ->
                repos.all { repo -> xideRewriteRepo(repo) }
            }

            gradle.settingsEvaluated { settings ->
                try {
                    def pluginRepos = settings.pluginManagement.repositories
                    if (pluginRepos.isEmpty()) {
                        // No repos declared: Gradle would fall back to the
                        // plugin portal over direct HTTPS, which the on-device
                        // JDK cannot do. Point it at the proxy instead.
                        pluginRepos.maven { repo ->
                            repo.url = xideProxyBase + '/plugins/'
                            repo.allowInsecureProtocol = true
                        }
                    }
                    xideRewriteAll(pluginRepos)
                } catch (Exception e) {
                    println "[xIDE] pluginManagement rewrite failed: " + e.message
                }
                try {
                    def drm = settings.dependencyResolutionManagement
                    if (drm.repositories.isEmpty()) {
                        drm.repositories.maven { repo ->
                            repo.url = xideProxyBase + '/google/'
                            repo.allowInsecureProtocol = true
                        }
                        drm.repositories.maven { repo ->
                            repo.url = xideProxyBase + '/maven-central/'
                            repo.allowInsecureProtocol = true
                        }
                    }
                    xideRewriteAll(drm.repositories)
                } catch (Exception e) {
                    println "[xIDE] dependencyResolutionManagement rewrite failed: " + e.message
                }
            }

            gradle.allprojects { project ->
                // Live collection hooks: also catch repositories added later by
                // other scripts. With FAIL_ON_PROJECT_REPOS these stay empty;
                // rewriting never adds a project repository.
                xideRewriteAll(project.repositories)
                xideRewriteAll(project.buildscript.repositories)
            }
        """.trimIndent() + "\n"
    }
}
