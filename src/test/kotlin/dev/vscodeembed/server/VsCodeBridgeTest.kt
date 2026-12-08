package dev.vscodeembed.server

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteExisting
import kotlin.io.path.writeText

class VsCodeBridgeTest {

    @TempDir
    lateinit var installed: Path

    /** A .vsix with [files] (path in the extension to content), laid out as the build lays the bridge's out. */
    private fun vsix(files: Map<String, String>): ByteArrayInputStream {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            zip.putNextEntry(ZipEntry("extension/"))
            zip.closeEntry()
            for ((name, content) in files) {
                zip.putNextEntry(ZipEntry("extension/$name"))
                zip.write(content.toByteArray())
                zip.closeEntry()
            }
            zip.putNextEntry(ZipEntry("extension.vsixmanifest"))
            zip.write("<PackageManifest/>".toByteArray())
            zip.closeEntry()
        }
        return ByteArrayInputStream(bytes.toByteArray())
    }

    /** The extension's folder as VS Code leaves it: the files, and its own writing of package.json. */
    private fun install(files: Map<String, String>) {
        for ((name, content) in files) {
            val file = installed.resolve(name)
            file.parent.createDirectories()
            file.writeText(if (name == "package.json") "$content\n" else content)
        }
        installed.resolve(".vsixmanifest").writeText("<PackageManifest/>")
    }

    private val bridge = mapOf(
        "package.json" to """{"name":"vscode-embed-bridge","version":"1.0.0"}""",
        "extension.js" to "exports.activate = () => {}",
        "lib/layout.js" to "exports.view = () => 'claude'",
    )

    @Test
    fun `the bridge VS Code installed from the plugin's vsix is the plugin's, though VS Code wrote its package json anew`() {
        install(bridge)
        assertTrue(VsCodeBridge.hasCodeOf(vsix(bridge), installed))
    }

    @Test
    fun `a bridge of the same version with other code is not - a plugin built again without a new version`() {
        install(bridge)
        val rebuilt = bridge + ("extension.js" to "exports.activate = () => { makeRoom() }")
        assertFalse(VsCodeBridge.hasCodeOf(vsix(rebuilt), installed))
        val changedBelow = bridge + ("lib/layout.js" to "exports.view = () => 'split'")
        assertFalse(VsCodeBridge.hasCodeOf(vsix(changedBelow), installed))
    }

    @Test
    fun `nor is a bridge that lacks one of the plugin's files`() {
        install(bridge)
        assertFalse(VsCodeBridge.hasCodeOf(vsix(bridge + ("lib/mcp.js" to "exports.serve = () => {}")), installed))
        installed.resolve("lib/layout.js").deleteExisting()
        assertFalse(VsCodeBridge.hasCodeOf(vsix(bridge), installed))
    }
}
