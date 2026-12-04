package dev.vscodeembed.bridge

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Test
import java.nio.file.Path

/** The file through which the bridge finds this IDE: `bridge/lib/ide-link.js` reads what [IdeLink] writes. */
class IdeLinkTest {

    @Test
    fun `the link file name is the same one the bridge computes`() {
        // the same two cases are in bridge/test/ide-link.test.js: both sides must agree, or the bridge never finds the IDE
        assertEquals("61f362c3458034a6.json", IdeLink.fileName("/Users/me/dev/my project"))
        assertEquals("e9d04f32c461a6ef.json", IdeLink.fileName("C:/Users/me/dev/app"))
    }

    @Test
    fun `each project has its own file, under ide`() {
        val dir = Path.of("/home/me/.vscode-embed")
        assertEquals(dir.resolve("ide").resolve("61f362c3458034a6.json"), IdeLink.fileFor(dir, "/Users/me/dev/my project"))
        assertNotEquals(IdeLink.fileName("/p/a"), IdeLink.fileName("/p/b"))
    }

    @Test
    fun `the file is JSON the bridge can parse, whatever the path contains`() {
        assertEquals(
            """{"mcpUrl":"http://127.0.0.1:64342/stream","key":"k1","ide":"IntelliJ IDEA","project":"C:/Users/me/a \"b\"\\c"}""",
            IdeLink.json("http://127.0.0.1:64342/stream", "k1", "IntelliJ IDEA", "C:/Users/me/a \"b\"\\c"),
        )
    }
}
