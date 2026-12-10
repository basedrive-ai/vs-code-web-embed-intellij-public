package dev.vscodeembed

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.ResourceBundle

/**
 * The tool window is titled as the plugin is named, while its id stays what it was (the IDE keeps each user's docking
 * of it by id). The IDE finds the title in the plugin's resource bundle, by a key it builds from the id.
 */
class ToolWindowTitleTest {

    private val pluginXml = javaClass.getResource("/META-INF/plugin.xml")!!.readText()

    private fun tag(name: String) = Regex("<$name>(.*?)</$name>").find(pluginXml)?.groupValues?.get(1)

    @Test
    fun `the tool window keeps its id`() {
        assertEquals("VS Code Embed", VsCodeEmbed.TOOL_WINDOW_ID)
        assertTrue("""<toolWindow id="${VsCodeEmbed.TOOL_WINDOW_ID}"""" in pluginXml, "plugin.xml registers another id")
    }

    @Test
    fun `its title is the plugin's name, under the key the IDE looks up for that id`() {
        val bundleName = tag("resource-bundle")
        assertNotNull(bundleName, "plugin.xml names no resource bundle: the IDE would title the tool window by its id")
        val key = "toolwindow.stripe.${VsCodeEmbed.TOOL_WINDOW_ID}".replace(" ", "_") // as the IDE builds it
        val title = ResourceBundle.getBundle(bundleName!!).getString(key)
        assertEquals(tag("name"), title)
        assertEquals("Claude Code GUI: VS Code Embed", title)
    }

    @Test
    fun `the notification groups keep their ids too, and are named after the plugin`() {
        val bundle = ResourceBundle.getBundle(tag("resource-bundle")!!)
        val groups = Regex("""<notificationGroup id="([^"]+)"[^>]*?key="([^"]+)"""").findAll(pluginXml)
            .associate { it.groupValues[1] to bundle.getString(it.groupValues[2]) }
        assertEquals(
            mapOf(
                VsCodeEmbed.NOTIFICATION_GROUP to "Claude Code GUI: VS Code Embed",
                VsCodeEmbed.TIPS_NOTIFICATION_GROUP to "Claude Code GUI: VS Code Embed Tips",
            ),
            groups,
        )
    }

    @Test
    fun `every action is found under the plugin's new name`() {
        val texts = Regex("""<action [^>]*?text="([^"]+)"""", RegexOption.DOT_MATCHES_ALL).findAll(pluginXml).map { it.groupValues[1] }.toList()
        assertTrue(texts.size >= 10, "plugin.xml's actions weren't found: $texts")
        assertEquals(emptyList<String>(), texts.filter { "VS Code Embed" in it })
    }
}
