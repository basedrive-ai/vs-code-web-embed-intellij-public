package dev.vscodeembed.server

import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.Disposable
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import java.io.IOException
import java.io.RandomAccessFile
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileAttribute
import java.nio.file.attribute.PosixFilePermissions
import java.security.SecureRandom
import java.time.Duration
import java.util.HexFormat
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteIfExists
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * Starts VS Code web (`code serve-web`) on [HOST] with a connection token, and stops it when the IDE quits. The token
 * lives in `~/.vscode-embed/token` (created on first use, readable only by you) and is passed by file, so it never
 * appears in `ps`.
 *
 * The port is the plugin's own: a free one, picked the first time and kept in `~/.vscode-embed/server` ([ServerRecord])
 * so the page's address stays the same from start to start. The token is only ever sent to a VS Code web that this
 * plugin started, here or in another IDE, never to whatever else listens on a port.
 */
@Service(Service.Level.APP)
class VsCodeServer : Disposable {

    /** A VS Code web this IDE started. */
    private class Owned(val process: Process, val port: Int)

    @Volatile
    private var owned: Owned? = null

    /** The port VS Code web was last found serving on; null before the first successful [ensureRunning]. */
    @Volatile
    private var servedPort: Int? = null

    /** The IDE is quitting: nothing waits for VS Code web any more. */
    @Volatile
    private var closing = false

    @Volatile
    private var keep = runCatching { PropertiesComponent.getInstance().getBoolean(KEEP_RUNNING_KEY) }.getOrDefault(false)

    /**
     * Leave VS Code web running when the IDE quits, so the terminals and Claude tasks in it survive an IDE restart;
     * the next start finds it again through its [ServerRecord]. Off by default: nothing keeps running unasked.
     */
    var keepRunning: Boolean
        get() = keep
        set(value) {
            keep = value
            PropertiesComponent.getInstance().setValue(KEEP_RUNNING_KEY, value)
        }

    /** One start at a time. [dispose] doesn't take it, so quitting never waits for a start (or a download) to finish. */
    private val starting = ReentrantLock()

    /** Whether VS Code web, as last started or found, still accepts connections. */
    fun isRunning(): Boolean = address() != null

    /** `http://127.0.0.1:<port>` of the running VS Code web, or null while there is none. */
    fun address(): String? = servedPort?.takeIf(::isListening)?.let { "http://$HOST:$it" }

    /**
     * Makes sure VS Code web is up and serving VS Code, and returns its address (`http://127.0.0.1:<port>`): uses the
     * one this plugin started earlier (in this IDE or another) or starts one, waits until it accepts connections, then
     * until it serves VS Code itself. The first time, `serve-web` downloads VS Code's server (a few minutes: 3 to 5
     * is common) and meanwhile answers with a bare "downloading" page; [onDownload] hears about that: first that it
     * began, then how far it is each time that changes (null as long as VS Code hasn't said). Installs the bridge before
     * the page first loads. Blocking: call off the EDT.
     *
     * @throws IOException with a message for the user if it can't be started
     */
    @Throws(IOException::class)
    fun ensureRunning(onDownload: (Download?) -> Unit = {}): String = starting.withLock {
        if (closing) throw IOException("The IDE is closing.")
        val own = owned?.takeIf { it.process.isAlive }
        val elsewhere = if (own == null) startedElsewhere() else null
        val process: Process?
        val port: Int
        when {
            own != null -> { process = own.process; port = own.port }
            elsewhere != null -> { process = null; port = elsewhere.port }
            else -> start().let { process = it.process; port = it.port }
        }
        waitUntil(process, START_TIMEOUT_MS, "start") { isListening(port) }
        waitUntilServed(process, port, onDownload)
        // the first time ever, VS Code's server (and its command line, which installs the bridge) exists only now
        VsCodeBridge.ensureInstalled()
        servedPort = port
        "http://$HOST:$port"
    }

    /** A VS Code web another IDE's VS Code Embed started (or this one, before a crash) that still runs. */
    private fun startedElsewhere(): ServerRecord? =
        ServerRecord.read(RECORD_FILE)?.takeIf { it.isAlive() && isListening(it.port) }

    /**
     * Asks for VS Code's page as a browser does: with the token, which answers with a redirect and cookies, then for
     * the page the redirect names, with those cookies. Java's own redirect and cookie handling can't do it: its
     * cookie handler sends the token cookie back quoted, with `$Version`, and VS Code web answers 403 to that.
     */
    private fun askForPage(client: HttpClient, port: Int): HttpResponse<String> {
        val start = URI("http://$HOST:$port/?tkn=${URLEncoder.encode(token(), Charsets.UTF_8)}")
        fun get(uri: URI, cookies: String?): HttpResponse<String> {
            val request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(30)).GET()
            if (!cookies.isNullOrEmpty()) request.header("Cookie", cookies)
            return client.send(request.build(), HttpResponse.BodyHandlers.ofString())
        }
        val first = get(start, null)
        val location = first.headers().firstValue("Location").orElse(null)
        if (first.statusCode() !in 300..399 || location == null) return first
        return get(start.resolve(location), cookieHeader(first.headers().allValues("Set-Cookie")))
    }

    /** Asks for VS Code's page (which also starts the first-time download) until it comes, rather than "downloading". */
    private fun waitUntilServed(running: Process?, port: Int, onDownload: (Download?) -> Unit) {
        // HTTP/1.1: Java's default asks to upgrade to HTTP/2, and serve-web takes any Upgrade header for a WebSocket
        // (and answers 503)
        val client = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build()
        var downloading = false
        var reported: Download? = null
        var otherAnswerSince = 0L
        waitUntil(running, DOWNLOAD_TIMEOUT_MS, "download VS Code's server") {
            val response = try {
                askForPage(client, port)
            } catch (e: IOException) {
                return@waitUntil false // still starting up
            }
            when (answerOf(response.statusCode(), response.body())) {
                Answer.VS_CODE -> true
                Answer.WRONG_TOKEN -> throw IOException(
                    "VS Code web on port $port didn't accept VS Code Embed's token. Press Restart VS Code Web in the " +
                        "panel's title bar.",
                )
                Answer.DOWNLOAD_FAILED -> throw IOException(
                    "VS Code web couldn't download its server. Check your internet connection, then press Reload. Details: $LOG_FILE",
                )
                Answer.DOWNLOADING -> {
                    val now = downloadIn(tailOf(LOG_FILE)) ?: reported
                    if (!downloading || now != reported) onDownload(now)
                    downloading = true
                    reported = now
                    otherAnswerSince = 0
                    false
                }
                Answer.NOT_YET -> {
                    // HTTP 503 for a moment while VS Code's server starts behind serve-web; anything that lasts is an error
                    val now = System.currentTimeMillis()
                    if (otherAnswerSince == 0L) otherAnswerSince = now
                    if (now - otherAnswerSince > START_TIMEOUT_MS) {
                        throw IOException(
                            "VS Code web on port $port answers with HTTP ${response.statusCode()} instead of VS Code. " +
                                "Press Restart VS Code Web in the panel's title bar. Details: $LOG_FILE",
                        )
                    }
                    false
                }
            }
        }
    }

    /**
     * Polls [ready] until it says yes, the server process (if this IDE started it) exits, the IDE starts quitting, or
     * [timeoutMs] pass.
     */
    private fun waitUntil(running: Process?, timeoutMs: Long, what: String, ready: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!ready()) {
            if (closing) throw IOException("The IDE is closing.")
            if (running != null && !running.isAlive) {
                throw IOException("VS Code web exited with code ${running.exitValue()}. See $LOG_FILE")
            }
            if (System.currentTimeMillis() > deadline) {
                throw IOException("VS Code web did not $what within ${timeoutMs / 1000} s. See $LOG_FILE")
            }
            try {
                Thread.sleep(POLL_MS)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw IOException("Interrupted while starting VS Code web", e)
            }
        }
    }

    private fun start(): Owned {
        token() // make sure the file exists before the server reads it
        val cli = VsCodeCli.find() ?: throw IOException(VsCodeCli.notFoundMessage)
        VsCodeBridge.ensureInstalled() // before the server starts, so its extension host loads the bridge
        val port = choosePort(ServerRecord.read(RECORD_FILE)?.port, ::isFree, ::anyFreePort)
        // --log trace: the only level at which VS Code's CLI says how far its first-time download is ([downloadIn])
        val builder = commandLine(
            cli, "serve-web", "--host", HOST, "--port", port.toString(), "--connection-token-file", TOKEN_FILE.toString(),
            "--log", "trace",
        )
            .redirectErrorStream(true)
            .redirectOutput(ProcessBuilder.Redirect.to(LOG_FILE.toFile()))
        LOG.info("Starting VS Code web: ${builder.command().joinToString(" ")}")
        val process = builder.start().also { it.outputStream.close() } // no input
        val started = Owned(process, port).also { owned = it }
        try {
            ServerRecord.of(port, process).write(RECORD_FILE)
        } catch (e: IOException) {
            LOG.warn("Couldn't write $RECORD_FILE: ${e.message}") // the next start picks a new port, nothing worse
        }
        return started
    }

    /**
     * The IDE is quitting: stops the server we started (and its child processes), unless [keepRunning]. One started
     * elsewhere stays.
     */
    override fun dispose() {
        closing = true
        if (keep) return
        owned?.let { destroy(it.process.toHandle(), "Stopping VS Code web") }
    }

    /**
     * For Restart: stops VS Code web, whether this IDE started it or another IDE's VS Code Embed did, and waits (up to
     * 10 s) until its port is free. Blocking.
     */
    fun stop() {
        val own = owned
        val other = ServerRecord.read(RECORD_FILE)?.takeIf { it.isAlive() && it.pid != own?.process?.pid() }
        // first, without the lock: a start that is waiting for this process then gives up at once
        own?.let { destroy(it.process.toHandle(), "Stopping VS Code web") }
        other?.let { record -> ProcessHandle.of(record.pid).ifPresent { destroy(it, "Stopping VS Code web started by another IDE") } }
        starting.withLock {
            val handles = listOfNotNull(own?.process?.toHandle(), other?.let { ProcessHandle.of(it.pid).orElse(null) })
            for (handle in handles) {
                try {
                    handle.onExit().get(5, TimeUnit.SECONDS)
                } catch (e: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return
                } catch (e: Exception) { // still running after 5 s
                    handle.descendants().forEach(ProcessHandle::destroyForcibly)
                    handle.destroyForcibly()
                }
            }
            val port = own?.port ?: other?.port ?: servedPort
            for (attempt in 1..50) {
                if (port == null || !isListening(port)) break
                try {
                    Thread.sleep(200)
                } catch (e: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return
                }
            }
            owned = null
            servedPort = null
        }
    }

    private fun destroy(handle: ProcessHandle, why: String) {
        if (!handle.isAlive) return
        LOG.info(why)
        handle.descendants().forEach(ProcessHandle::destroy)
        handle.destroy()
    }

    companion object {
        const val HOST = "127.0.0.1"

        /** The plugin's own folder: token, logs, the bridge's .vsix. */
        val DIR: Path = Path.of(System.getProperty("user.home"), ".vscode-embed")
        private val TOKEN_FILE: Path = DIR.resolve("token")
        private val RECORD_FILE: Path = DIR.resolve("server")
        internal val LOG_FILE: Path = DIR.resolve("serve-web.log")

        private val LOG = logger<VsCodeServer>()
        private const val START_TIMEOUT_MS = 60_000L
        private const val DOWNLOAD_TIMEOUT_MS = 10 * 60_000L
        private const val POLL_MS = 500L
        private const val KEEP_RUNNING_KEY = "dev.vscodeembed.keepRunning"

        /**
         * What VS Code's CLI writes as its download goes on, with `--log trace`: `Downloading server:
         * 2105344/252625618 (1%)`, bytes so far and in all (0 if the server didn't say), some hundred times.
         */
        private val DOWNLOAD_LINE = Regex("""Downloading server: (\d+)/(\d+)""")

        /** How far the download is by the newest such line in [log] (the end of `serve-web`'s output); null: none. */
        internal fun downloadIn(log: String): Download? {
            val (done, total) = DOWNLOAD_LINE.findAll(log).lastOrNull()?.destructured ?: return null
            return Download(done.toLongOrNull() ?: return null, total.toLongOrNull() ?: return null)
        }

        /** The last [bytes] of [file], which `serve-web` is writing; empty if it can't be read. */
        internal fun tailOf(file: Path, bytes: Int = 4096): String = try {
            RandomAccessFile(file.toFile(), "r").use { log ->
                val from = (log.length() - bytes).coerceAtLeast(0)
                log.seek(from)
                ByteArray((log.length() - from).toInt()).also(log::readFully).toString(Charsets.UTF_8)
            }
        } catch (e: IOException) {
            ""
        }

        /** What `serve-web` answers while it downloads VS Code's server, the first time; and if that fails. */
        private const val DOWNLOADING = "Visual Studio Code Server is downloading"
        private const val DOWNLOAD_FAILED = "error was encountered downloading the server"

        /** What VS Code web's answer to a request for its page (with the token) means. */
        internal enum class Answer { VS_CODE, DOWNLOADING, DOWNLOAD_FAILED, WRONG_TOKEN, NOT_YET }

        /**
         * Only HTTP 200 without a download notice is VS Code's page. `serve-web` also answers 503 for a moment, while
         * the server it starts on the first request isn't up yet: [Answer.NOT_YET], like any other status.
         */
        /**
         * The `Cookie` header a browser would send after these `Set-Cookie` headers: `name=value` of each, without its
         * attributes, the last one of a name winning.
         */
        internal fun cookieHeader(setCookies: List<String>): String =
            setCookies.map { it.substringBefore(';').trim() }
                .filter { '=' in it }
                .associateBy { it.substringBefore('=') }
                .values.joinToString("; ")

        internal fun answerOf(status: Int, body: String): Answer = when {
            status == 403 -> Answer.WRONG_TOKEN
            DOWNLOAD_FAILED in body -> Answer.DOWNLOAD_FAILED
            DOWNLOADING in body -> Answer.DOWNLOADING
            status == 200 -> Answer.VS_CODE
            else -> Answer.NOT_YET
        }

        fun getInstance(): VsCodeServer = service()

        /** The token to send on the first page load, creating it (owner-only where the file system allows) if needed. */
        @Throws(IOException::class)
        fun token(): String {
            if (!DIR.isDirectory()) DIR.createDirectories(*ownerOnly("rwx------"))
            if (!TOKEN_FILE.isRegularFile() || TOKEN_FILE.readText().isBlank()) {
                val bytes = ByteArray(32).also(SecureRandom()::nextBytes)
                TOKEN_FILE.deleteIfExists()
                Files.createFile(TOKEN_FILE, *ownerOnly("rw-------"))
                TOKEN_FILE.writeText(HexFormat.of().formatHex(bytes) + "\n")
            }
            return TOKEN_FILE.readText().trim()
        }

        /**
         * POSIX permissions (macOS, Linux). Windows has none: there the file inherits the ACL of the user's profile
         * folder, which only that user (and administrators) can read.
         */
        internal fun ownerOnly(permissions: String): Array<FileAttribute<*>> =
            if ("posix" in FileSystems.getDefault().supportedFileAttributeViews()) {
                arrayOf(PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString(permissions)))
            } else {
                emptyArray()
            }

        /**
         * A process for [command] with [args]. Through the platform's [GeneralCommandLine], which quotes arguments right
         * for Windows `.cmd` files (VS Code's commands there); with the IDE's own environment, as a plain process would get.
         */
        internal fun commandLine(command: Path, vararg args: String): ProcessBuilder =
            GeneralCommandLine(command.toString(), *args)
                .withParentEnvironmentType(GeneralCommandLine.ParentEnvironmentType.SYSTEM)
                .toProcessBuilder()
                .also { builder -> builder.environment().keys.removeAll { isVsCodeSessionVariable(it) } }

        /**
         * Whether an environment variable is one a running VS Code sets for its own child processes. An IDE started
         * from a VS Code terminal inherits them, and with them `code serve-web` goes to that VS Code's remote command
         * line (`VSCODE_IPC_HOOK_CLI`), which doesn't know `serve-web`, or loses its first argument (`VSCODE_DEV`).
         * Variables a user sets to configure VS Code (`VSCODE_PORTABLE`, `VSCODE_SERVER_CUSTOM_GLIBC_PATH` …) stay.
         */
        internal fun isVsCodeSessionVariable(name: String): Boolean = name.uppercase() in SESSION_VARIABLES

        private val SESSION_VARIABLES = setOf(
            "VSCODE_IPC_HOOK", "VSCODE_IPC_HOOK_CLI", "VSCODE_IPC_HOOK_EXTHOST", "VSCODE_CLI", "VSCODE_DEV",
            "VSCODE_PID", "VSCODE_PARENT_PID", "VSCODE_CWD", "VSCODE_NLS_CONFIG", "VSCODE_L10N_BUNDLE_LOCATION",
            "VSCODE_ESM_ENTRYPOINT", "VSCODE_AMD_ENTRYPOINT", "VSCODE_HANDLES_SIGPIPE", "VSCODE_HANDLES_UNCAUGHT_ERRORS",
            "VSCODE_CODE_CACHE_PATH", "VSCODE_CRASH_REPORTER_PROCESS_TYPE", "VSCODE_RECONNECTION_GRACE_TIME",
            "VSCODE_NODE_OPTIONS", "VSCODE_NODE_REPL_EXTERNAL_MODULE", "VSCODE_INJECTION", "ELECTRON_RUN_AS_NODE",
        )

        /** Whether something accepts connections on [HOST]:[port]. */
        fun isListening(port: Int): Boolean = try {
            Socket().use { it.connect(InetSocketAddress(HOST, port), 300) }
            true
        } catch (e: IOException) {
            false
        }

        /** Whether VS Code web could listen on [HOST]:[port]: nothing answers there, and it can be bound. */
        internal fun isFree(port: Int): Boolean = !isListening(port) && try {
            ServerSocket().use { it.bind(InetSocketAddress(HOST, port)) }
            true
        } catch (e: IOException) {
            false
        }

        /** A port nothing uses now, from the system. */
        internal fun anyFreePort(): Int = ServerSocket(0, 1, InetAddress.getByName(HOST)).use { it.localPort }
    }
}

/** How far VS Code web's first-time download is: [done] of [total] bytes; [total] is 0 if VS Code doesn't know it. */
data class Download(val done: Long, val total: Long) {
    /** 0 to 100, or null without a total. */
    val percent: Int? get() = if (total > 0) (done * 100 / total).toInt().coerceIn(0, 100) else null

    /** Everything has come: VS Code unpacks it now, then starts. */
    val complete: Boolean get() = total > 0 && done >= total
}
