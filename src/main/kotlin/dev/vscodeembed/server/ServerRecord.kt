package dev.vscodeembed.server

import java.io.IOException
import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * The VS Code web an IDE started, as written to `~/.vscode-embed/server`: its [port], and the [pid] and start time
 * ([startedAt], epoch ms; 0 = unknown) of its process. With it the plugin starts VS Code web on the same port every
 * time (the page's saved state belongs to `http://127.0.0.1:<port>`), and a second IDE can tell a VS Code web that
 * another IDE started from a different program that happens to listen on the port.
 */
internal data class ServerRecord(val port: Int, val pid: Long, val startedAt: Long) {

    fun format(): String = "port=$port\npid=$pid\nstartedAt=$startedAt\n"

    /** Whether the process that was recorded still runs: same pid, started at the same time (pids get reused). */
    fun isAlive(): Boolean {
        val handle = ProcessHandle.of(pid).orElse(null) ?: return false
        return handle.isAlive && startOf(handle) == startedAt
    }

    fun write(file: Path) {
        file.writeText(format())
    }

    companion object {
        fun of(port: Int, process: Process) = ServerRecord(port, process.pid(), startOf(process.toHandle()))

        private fun startOf(handle: ProcessHandle): Long = handle.info().startInstant().map { it.toEpochMilli() }.orElse(0L)

        /** The record in [text], or null if it isn't one (an empty or damaged file). */
        fun parse(text: String): ServerRecord? {
            val values = text.lines().mapNotNull { line ->
                val at = line.indexOf('=')
                if (at <= 0) null else line.substring(0, at).trim() to line.substring(at + 1).trim()
            }.toMap()
            val port = values["port"]?.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
            val pid = values["pid"]?.toLongOrNull() ?: return null
            return ServerRecord(port, pid, values["startedAt"]?.toLongOrNull() ?: 0L)
        }

        fun read(file: Path): ServerRecord? = try {
            parse(file.readText())
        } catch (e: IOException) {
            null
        }
    }
}

/**
 * The port to start VS Code web on: [previous] (the one used last time) while it's free, so the page keeps its saved
 * state; otherwise whatever free port the system hands out ([anyFree]).
 */
internal fun choosePort(previous: Int?, isFree: (Int) -> Boolean, anyFree: () -> Int): Int =
    previous?.takeIf(isFree) ?: anyFree()
