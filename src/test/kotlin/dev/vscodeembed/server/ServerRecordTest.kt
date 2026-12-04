package dev.vscodeembed.server

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.file.Path

/** Which VS Code web the plugin trusts with its token, and which port it starts one on. */
class ServerRecordTest {

    @Test
    fun `a record survives writing and reading`(@TempDir dir: Path) {
        val file = dir.resolve("server")
        ServerRecord(49231, 4711, 1_700_000_000_000).write(file)
        assertEquals(ServerRecord(49231, 4711, 1_700_000_000_000), ServerRecord.read(file))
    }

    @Test
    fun `a missing, empty or damaged file is no record`(@TempDir dir: Path) {
        assertNull(ServerRecord.read(dir.resolve("none")))
        assertNull(ServerRecord.parse(""))
        assertNull(ServerRecord.parse("port=abc\npid=1\n"))
        assertNull(ServerRecord.parse("port=70000\npid=1\n")) // not a port
        assertNull(ServerRecord.parse("port=8000\n")) // no process to check
        assertEquals(ServerRecord(8000, 12, 0), ServerRecord.parse("pid = 12\r\nport = 8000\r\n")) // start time unknown
    }

    @Test
    fun `this process is alive under its own start time only`() {
        val me = ProcessHandle.current()
        val started = me.info().startInstant().map { it.toEpochMilli() }.orElse(0L)
        assertTrue(ServerRecord(1, me.pid(), started).isAlive())
        // same pid, another start time: the pid was reused by a different program
        assertFalse(ServerRecord(1, me.pid(), started + 5_000).isAlive())
    }

    @Test
    fun `a process that has exited is not alive`() {
        val process = ProcessBuilder(ProcessHandle.current().info().command().get(), "-version")
            .redirectErrorStream(true).start()
        val record = ServerRecord.of(1, process)
        process.inputStream.readAllBytes()
        process.waitFor()
        assertFalse(record.isAlive())
    }

    @Test
    fun `the port used last time is kept while it is free`() {
        assertEquals(5000, choosePort(5000, isFree = { true }, anyFree = { 6000 }))
        assertEquals(6000, choosePort(5000, isFree = { false }, anyFree = { 6000 }))
        assertEquals(6000, choosePort(null, isFree = { true }, anyFree = { 6000 }))
    }

    @Test
    fun `a port something listens on is not free, and the system's free port is`() {
        ServerSocket(0, 1, InetAddress.getByName(VsCodeServer.HOST)).use { taken ->
            assertTrue(VsCodeServer.isListening(taken.localPort))
            assertFalse(VsCodeServer.isFree(taken.localPort))
        }
        val free = VsCodeServer.anyFreePort()
        assertFalse(VsCodeServer.isListening(free))
        assertTrue(VsCodeServer.isFree(free))
    }
}
