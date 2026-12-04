package dev.vscodeembed.editor

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class FileLinkTest {

    @Test
    fun `a path without a line opens at the top`() {
        assertEquals(FileLink("src/Foo.java", 1, 0), FileLink.parse("src/Foo.java"))
    }

    @Test
    fun `a line`() {
        assertEquals(FileLink("src/Foo.java", 12, 0), FileLink.parse("src/Foo.java#L12"))
    }

    @Test
    fun `a range, with or without the second L`() {
        assertEquals(FileLink("src/Foo.java", 12, 20), FileLink.parse("src/Foo.java#L12-20"))
        assertEquals(FileLink("src/Foo.java", 12, 20), FileLink.parse("src/Foo.java#L12-L20"))
    }

    @Test
    fun `other fragments are ignored`() {
        assertEquals(FileLink("README.md", 1, 0), FileLink.parse("README.md#installation"))
        assertEquals(FileLink("README.md", 1, 0), FileLink.parse("README.md#L12x"))
    }

    @Test
    fun `file URLs and percent-encoding are decoded, a plus stays a plus`() {
        assertEquals(FileLink("/Users/me/My File.kt", 3, 0), FileLink.parse("file:///Users/me/My%20File.kt#L3"))
        assertEquals(FileLink("src/a+b.txt", 1, 0), FileLink.parse("src/a+b.txt"))
    }

    @Test
    fun `no path, no link`() {
        assertNull(FileLink.parse(""))
        assertNull(FileLink.parse("#L12"))
        assertNull(FileLink.parse("%zz")) // not decodable
    }
}
