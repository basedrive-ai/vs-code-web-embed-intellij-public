package dev.vscodeembed.bridge

import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** The JSON the bridge long-polls through `vscodeembed_bridge` (op `events`): `bridge/extension.js` depends on its shape. */
class BridgeEventsTest {

    @Test
    fun `json strings escape quotes, backslashes and control characters`() {
        assertEquals("\"plain\"", jsonString("plain"))
        assertEquals("\"a \\\"b\\\" c\\\\d\"", jsonString("a \"b\" c\\d"))
        assertEquals("\"line\\u000anext\\u0009tab\"", jsonString("line\nnext\ttab"))
        assertEquals("\"ünï €\"", jsonString("ünï €"))
    }

    @Test
    fun `nothing new times out with an empty answer`() = runBlocking {
        assertEquals("""{"mentions":[],"commands":[],"editor":null}""", BridgeEvents().take(sinceEditor = 0, timeoutMs = 10))
    }

    @Test
    fun `mentions, commands and the editor, each delivered once`() = runBlocking {
        val events = BridgeEvents()
        events.addMentions(listOf(Mention("/p/A.kt", 3, 5)))
        events.post("vscodeEmbed.relayout")
        events.setEditor("/p/B.kt", 7, 7)
        assertEquals(
            """{"mentions":[{"path":"/p/A.kt","startLine":3,"endLine":5,"savedAt":0}],""" +
                """"commands":[{"id":1,"command":"vscodeEmbed.relayout","args":[]}],""" +
                """"editor":{"version":1,"path":"/p/B.kt","startLine":7,"endLine":7,"savedAt":0}}""",
            events.take(sinceEditor = 0, timeoutMs = 10),
        )
        // the bridge now has editor version 1: nothing is repeated
        assertEquals("""{"mentions":[],"commands":[],"editor":null}""", events.take(sinceEditor = 1, timeoutMs = 10))
    }

    @Test
    fun `the same editor state doesn't bump the version`() {
        val events = BridgeEvents()
        events.setEditor("/p/A.kt", 1, 2)
        events.setEditor("/p/A.kt", 1, 2)
        assertEquals(1, events.editor.version)
        events.setEditor("/p/A.kt", 1, 3)
        assertEquals(2, events.editor.version)
    }

    @Test
    fun `the same lines of a file saved for it are news, and say when it was saved`() = runBlocking {
        val events = BridgeEvents()
        events.setEditor("/p/A.kt", 11, 15)
        events.setEditor("/p/A.kt", 11, 15, savedAt = 1_700_000_000_123)
        assertEquals(2, events.editor.version)
        assertEquals(
            """{"mentions":[],"commands":[],"editor":{"version":2,"path":"/p/A.kt","startLine":11,"endLine":15,"savedAt":1700000000123}}""",
            events.take(sinceEditor = 1, timeoutMs = 10),
        )
        events.addMentions(listOf(Mention("/p/A.kt", 3, 5, savedAt = 42)))
        assertEquals(
            """{"mentions":[{"path":"/p/A.kt","startLine":3,"endLine":5,"savedAt":42}],"commands":[],"editor":null}""",
            events.take(sinceEditor = 2, timeoutMs = 10),
        )
    }

    @Test
    fun `stale mentions are dropped`() = runBlocking {
        val events = BridgeEvents()
        events.addMentions(listOf(Mention("/p/Old.kt", at = System.currentTimeMillis() - BridgeEvents.STALE_MS - 1000)))
        assertEquals("""{"mentions":[],"commands":[],"editor":null}""", events.take(sinceEditor = 0, timeoutMs = 10))
    }

    @Test
    fun `a waiting take wakes up for a mention`() = runBlocking {
        val events = BridgeEvents()
        val answer = async { events.take(sinceEditor = 0, timeoutMs = 5_000) }
        yield()
        events.addMentions(listOf(Mention("/p/A.kt")))
        assertEquals("""{"mentions":[{"path":"/p/A.kt","startLine":0,"endLine":0,"savedAt":0}],"commands":[],"editor":null}""", answer.await())
    }

    @Test
    fun `a command gets its result, or null after the timeout`() = runBlocking {
        val events = BridgeEvents()
        val result = async { events.runCommand("vscodeEmbed.dev.state", "[]", timeoutMs = 5_000) }
        yield()
        val id = Regex(""""id":(\d+)""").find(events.take(sinceEditor = 0, timeoutMs = 10))!!.groupValues[1].toInt()
        events.completeCommand(id, """{"ok":true}""")
        assertEquals("""{"ok":true}""", result.await())

        assertNull(events.runCommand("vscodeEmbed.dev.state", "[]", timeoutMs = 10))
    }

    @Test
    fun `a button pressed several times before the bridge listens is queued once`() = runBlocking {
        val events = BridgeEvents()
        repeat(5) { events.post("vscodeEmbed.newClaudeTab") }
        val answer = events.take(sinceEditor = 0, timeoutMs = 10)
        assertEquals(1, Regex("vscodeEmbed.newClaudeTab").findAll(answer).count(), answer)
    }

    @Test
    fun `Show Editor pressed on and off before the bridge listens, only the last counts`() = runBlocking {
        val events = BridgeEvents()
        val both = setOf("vscodeEmbed.showEditor", "vscodeEmbed.hideEditor")
        events.post("vscodeEmbed.showEditor", both)
        events.post("vscodeEmbed.newClaudeTab")
        events.post("vscodeEmbed.hideEditor", both)
        val answer = events.take(sinceEditor = 0, timeoutMs = 10)
        assertFalse("showEditor" in answer, answer)
        assertTrue("hideEditor" in answer && "newClaudeTab" in answer, answer)
    }

    @Test
    fun `a posted command nobody collected in time is dropped`() = runBlocking {
        val events = BridgeEvents()
        events.post("vscodeEmbed.showEditor")
        // the bridge connects much later (VS Code web was down): the old click must not take effect now
        val later = System.currentTimeMillis() + BridgeEvents.COMMAND_STALE_MS + 1000
        assertEquals("""{"mentions":[],"commands":[],"editor":null}""", events.take(sinceEditor = 0, timeoutMs = 10, now = { later }))
    }

    @Test
    fun `a command that waits for its result is not dropped as stale`() = runBlocking {
        val events = BridgeEvents()
        val result = async { events.runCommand("vscodeEmbed.dev.state", "[]", timeoutMs = 5_000) }
        yield()
        val later = System.currentTimeMillis() + BridgeEvents.COMMAND_STALE_MS + 1000
        val answer = events.take(sinceEditor = 0, timeoutMs = 10, now = { later })
        assertTrue("vscodeEmbed.dev.state" in answer, answer)
        events.completeCommand(Regex(""""id":(\d+)""").find(answer)!!.groupValues[1].toInt(), "{}")
        assertEquals("{}", result.await())
    }

    @Test
    fun `the bridge counts as connected while it keeps asking`() = runBlocking {
        val events = BridgeEvents()
        assertFalse(events.bridgeConnected())
        events.take(sinceEditor = 0, timeoutMs = 10)
        assertTrue(events.bridgeConnected())
        assertFalse(events.bridgeConnected(now = System.currentTimeMillis() + BridgeEvents.CONNECTED_MS + 1000))
    }
}
