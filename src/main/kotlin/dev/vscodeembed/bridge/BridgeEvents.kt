package dev.vscodeembed.bridge

import com.intellij.openapi.Disposable
import com.intellij.openapi.components.Service
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * IntelliJ's current editor as Claude Code should see it; [path] "" = no file. Lines are 1-based. [savedAt]: as
 * [Mention.savedAt].
 */
data class EditorContext(val version: Long, val path: String, val startLine: Int, val endLine: Int, val savedAt: Long = 0)

/**
 * A VS Code command for the bridge to run; [argsJson] is a JSON array. [oneWay]: posted without waiting for a result
 * (the panel's own buttons); [at]: when it was asked for.
 */
data class VsCodeCommand(
    val id: Int,
    val command: String,
    val argsJson: String,
    val oneWay: Boolean = false,
    val at: Long = System.currentTimeMillis(),
)

/**
 * Everything IntelliJ has for VS Code Embed Bridge in this project: mentions picked with Add to Claude Code, the current
 * editor and selection, and VS Code commands. The bridge long-polls [take] through MCP (`vscodeembed_wait_for_events`)
 * and answers commands through [completeCommand]. Also the parent disposable of this project's listeners.
 */
@Service(Service.Level.PROJECT)
class BridgeEvents : Disposable {

    private val lock = Any()
    private val mentions = ArrayDeque<Mention>()
    private val commands = ArrayDeque<VsCodeCommand>()
    private val results = ConcurrentHashMap<Int, CompletableDeferred<String>>()
    private val ids = AtomicInteger()

    /** Bumped on every change, to wake up [take]. */
    private val tick = MutableStateFlow(0L)

    @Volatile
    var editor = EditorContext(0, "", 0, 0)
        private set

    /** When the bridge last asked for news ([take]); 0 = never. */
    @Volatile
    private var lastTakeAt = 0L

    /** Whether a bridge is listening: it asked for news within its polling interval (and some slack). */
    fun bridgeConnected(now: Long = System.currentTimeMillis()): Boolean = now - lastTakeAt < CONNECTED_MS

    /**
     * Asks the bridge to run a VS Code command, without waiting for its result. A command that is still waiting to be
     * collected isn't queued twice, and of the commands in [supersedes] (e.g. Hide Editor after Show Editor) only this one stays.
     * If no bridge collects it within [COMMAND_STALE_MS] it is dropped: a click shouldn't take effect minutes later.
     */
    fun post(command: String, supersedes: Set<String> = emptySet()) {
        synchronized(lock) {
            commands.removeIf { it.oneWay && (it.command == command || it.command in supersedes) }
            commands.add(VsCodeCommand(ids.incrementAndGet(), command, "[]", oneWay = true))
        }
        changed()
    }

    fun addMentions(items: List<Mention>) {
        synchronized(lock) { mentions.addAll(items) }
        changed()
    }

    /** Whether picks made with Add to Claude Code are still waiting for the bridge to collect them. */
    fun hasWaitingMentions(): Boolean = synchronized(lock) { mentions.isNotEmpty() }

    /** [savedAt] other than 0: the file was saved for this, so the same lines are other text, and news. */
    fun setEditor(path: String, startLine: Int, endLine: Int, savedAt: Long = 0) {
        synchronized(lock) {
            val current = editor
            if (savedAt == 0L && current.path == path && current.startLine == startLine && current.endLine == endLine) return
            editor = EditorContext(current.version + 1, path, startLine, endLine, savedAt)
        }
        changed()
    }

    /** Runs a VS Code command through the bridge; returns its JSON result, or null after [timeoutMs]. */
    suspend fun runCommand(command: String, argsJson: String, timeoutMs: Long): String? {
        val id = ids.incrementAndGet()
        val result = CompletableDeferred<String>()
        results[id] = result
        synchronized(lock) { commands.add(VsCodeCommand(id, command, argsJson)) }
        changed()
        try {
            return withTimeoutOrNull(timeoutMs) { result.await() }
        } finally {
            results.remove(id)
            synchronized(lock) { commands.removeIf { it.id == id } }
        }
    }

    /** From the bridge: the result of command [id]. */
    fun completeCommand(id: Int, resultJson: String) {
        results.remove(id)?.complete(resultJson)
    }

    /**
     * Waits up to [timeoutMs] for news: mentions, commands, or an editor newer than [sinceEditor]. Returns JSON
     * `{mentions: [{path, startLine, endLine, savedAt}], commands: [{id, command, args}], editor: {...} or null}` and clears the
     * mentions and commands it returns. Mentions older than [STALE_MS] and posted commands older than
     * [COMMAND_STALE_MS] are dropped ([now] is the clock, for tests).
     */
    suspend fun take(sinceEditor: Long, timeoutMs: Long, now: () -> Long = System::currentTimeMillis): String {
        lastTakeAt = System.currentTimeMillis()
        withTimeoutOrNull(timeoutMs) {
            tick.first { hasQueued() || editor.version != sinceEditor }
        }
        lastTakeAt = System.currentTimeMillis()
        val now = now()
        val (newMentions, newCommands) = synchronized(lock) {
            val m = mentions.filter { it.at >= now - STALE_MS }.also { mentions.clear() }
            val c = commands.filter { !it.oneWay || it.at >= now - COMMAND_STALE_MS }.also { commands.clear() }
            m to c
        }
        val current = editor
        return buildString {
            append("""{"mentions":[""")
            newMentions.joinTo(this, ",") { """{"path":${jsonString(it.path)},"startLine":${it.startLine},"endLine":${it.endLine},"savedAt":${it.savedAt}}""" }
            append("""],"commands":[""")
            newCommands.joinTo(this, ",") { """{"id":${it.id},"command":${jsonString(it.command)},"args":${it.argsJson}}""" }
            append("""],"editor":""")
            if (current.version == sinceEditor) {
                append("null")
            } else {
                append("""{"version":${current.version},"path":${jsonString(current.path)},"startLine":${current.startLine},"endLine":${current.endLine},"savedAt":${current.savedAt}}""")
            }
            append("}")
        }
    }

    private fun hasQueued() = synchronized(lock) { mentions.isNotEmpty() || commands.isNotEmpty() }

    private fun changed() = tick.update { it + 1 }

    override fun dispose() = Unit

    companion object {
        /** Long enough for VS Code web to start the first time; older picks are dropped rather than arriving late. */
        const val STALE_MS = 180_000L

        /** A posted command (a button press, a relayout) no bridge collected for this long is dropped. */
        const val COMMAND_STALE_MS = 20_000L

        /** The bridge polls every 15 s (`WAIT_SECONDS` in `bridge/extension.js`); past this, it counts as gone. */
        const val CONNECTED_MS = 40_000L
    }
}
