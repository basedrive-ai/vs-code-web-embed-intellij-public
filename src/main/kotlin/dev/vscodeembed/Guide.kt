package dev.vscodeembed

import com.intellij.openapi.fileEditor.TextEditorWithPreview
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.fileTypes.PlainTextFileType
import com.intellij.openapi.fileTypes.UnknownFileType
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.text.StringUtil
import com.intellij.testFramework.LightVirtualFile

/**
 * The guide: setting up, everyday use, troubleshooting. It is the repository's SETUP.md, which the build packs into
 * the plugin ([RESOURCE]), so it is the guide of the installed version and needs no web page.
 *
 * It opens in an editor tab, as the IDE shows any Markdown file, in preview and read-only. With the IDE's Markdown
 * plugin turned off, it shows as the plain text it is.
 */
object Guide {

    /** Where the build puts SETUP.md in the plugin (`processResources` in build.gradle.kts). */
    internal const val RESOURCE = "/guide/SETUP.md"

    /** The tab's title. */
    private const val NAME = "VS Code Embed Guide.md"

    /** The guide's Markdown; null if the plugin was built without it. */
    internal fun text(): String? =
        Guide::class.java.getResourceAsStream(RESOURCE)?.use { it.readBytes().toString(Charsets.UTF_8) }

    /** One file for all projects, so pressing the action again goes to the tab that is open. */
    private val file by lazy {
        val type = FileTypeManager.getInstance().getFileTypeByFileName(NAME).takeUnless { it is UnknownFileType }
        // a document takes \n only: the file may have been checked out with Windows line ends
        val text = StringUtil.convertLineSeparators(text() ?: "The guide is missing from this build of VS Code Embed.")
        LightVirtualFile(NAME, type ?: PlainTextFileType.INSTANCE, text).apply { isWritable = false }
    }

    /** On the EDT: opens the guide in [project]'s editor, or goes to its tab. */
    fun open(project: Project) {
        TextEditorWithPreview.openPreviewForFile(project, file)
    }
}
