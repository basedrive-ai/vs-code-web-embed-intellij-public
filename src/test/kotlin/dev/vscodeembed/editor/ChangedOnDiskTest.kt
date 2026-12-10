package dev.vscodeembed.editor

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

class ChangedOnDiskTest {

    @Test
    fun `the bridge's report is one absolute path per line, each read once`(@TempDir dir: Path) {
        val a = dir.resolve("A.kt")
        val b = dir.resolve("src").resolve("B.kt")
        assertEquals(listOf(a, b), ChangedOnDisk.pathsOf("$a\n$b\r\n$a\n"))
    }

    @Test
    fun `what isn't an absolute path is left out`(@TempDir dir: Path) {
        val a = dir.resolve("A.kt")
        assertEquals(listOf(a), ChangedOnDisk.pathsOf("relative/B.kt\n\n   \n$a\n\u0000bad"))
        assertEquals(emptyList<Path>(), ChangedOnDisk.pathsOf(""))
    }

    @Test
    fun `a path is taken as the file it names`(@TempDir dir: Path) {
        assertEquals(listOf(dir.resolve("A.kt")), ChangedOnDisk.pathsOf("${dir.resolve("src")}/../A.kt"))
    }

    @Test
    fun `a report longer than the bridge sends is cut`(@TempDir dir: Path) {
        val lines = (1..ChangedOnDisk.MAX_PATHS + 50).joinToString("\n") { dir.resolve("F$it.kt").toString() }
        assertEquals(ChangedOnDisk.MAX_PATHS, ChangedOnDisk.pathsOf(lines).size)
    }
}
