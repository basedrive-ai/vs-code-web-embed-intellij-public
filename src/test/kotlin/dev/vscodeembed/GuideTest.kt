package dev.vscodeembed

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/** The guide the plugin shows in the IDE ([Guide]): SETUP.md, packed into the plugin by the build. */
class GuideTest {

    @Test
    fun `the plugin carries the repository's SETUP_md`() {
        val guide = Guide.text()
        assertNotNull(guide, "${Guide.RESOURCE} is not in the plugin")
        guide!!
        assertTrue(guide.startsWith("# Setting up Claude Code GUI: VS Code Embed"), guide.take(80))
        assertEquals(File("SETUP.md").readText(), guide) // tests run in the project's folder
    }

    @Test
    fun `every link in the guide works outside GitHub - a web address or a heading of the guide itself`() {
        val guide = Guide.text().orEmpty()
        val headings = guide.lines().filter { it.startsWith("#") }.map { heading ->
            // as Markdown names a heading: lower case, spaces to dashes, punctuation dropped
            "#" + heading.trimStart('#').trim().lowercase().filter { it.isLetterOrDigit() || it == ' ' || it == '-' }.replace(' ', '-')
        }
        val targets = Regex("""\]\(([^)\s]+)\)""").findAll(guide).map { it.groupValues[1] }.toList()
        val broken = targets.filterNot { it.startsWith("https://") || it in headings }
        assertEquals(emptyList<String>(), broken, "links to files of the repository don't work in the IDE")
    }

    @Test
    fun `the guide leads to the plugin's repository only for its Releases page, where the plugin's zip is`() {
        val guide = Guide.text().orEmpty()
        val releases = "(https://github.com/basedrive-ai/vs-code-web-embed-intellij-public/releases)"
        val toRepository = Regex("""\S*(github\.com|github\.io|vs-code-web-embed-intellij)\S*""", RegexOption.IGNORE_CASE)
            .findAll(guide).map { it.value }.toList()
        assertTrue(toRepository.any { releases in it }, "the guide says where the plugin's zip is")
        assertEquals(emptyList<String>(), toRepository.filterNot { releases in it })
    }

    @Test
    fun `the guide doesn't send the reader to other files of the repository`() {
        val guide = Guide.text().orEmpty()
        val elsewhere = Regex("""\b(README|CHANGELOG|HOW-IT-WORKS|PRIVACY)(\.md)?\b""").findAll(guide).map { it.value }.toList()
        assertEquals(emptyList<String>(), elsewhere)
    }
}
