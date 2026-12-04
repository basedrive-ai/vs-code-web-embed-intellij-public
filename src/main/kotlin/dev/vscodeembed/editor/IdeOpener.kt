package dev.vscodeembed.editor

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.file.Path

/** Opens files in IntelliJ's editor at a line, or with a range of lines selected. */
object IdeOpener {

    /** [filePath] as an absolute, normalized path: relative paths are relative to the project; null without a base. */
    fun resolve(project: Project, filePath: String): Path? {
        val given = Path.of(filePath)
        val base = project.basePath
        return when {
            given.isAbsolute -> given
            base != null -> Path.of(base).resolve(given)
            else -> null
        }?.normalize()
    }

    /** The file at [path], refreshed from disk; null if it doesn't exist or is a directory. */
    fun findFile(path: Path): VirtualFile? =
        LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path)?.takeUnless { it.isDirectory }

    /**
     * On the EDT: opens [file] at [line]:[column] (1-based; line 0 = where it was last viewed) and selects
     * [line]..[endLine] when [endLine] is past [line].
     */
    fun navigate(project: Project, file: VirtualFile, line: Int, column: Int, endLine: Int, focus: Boolean) {
        val descriptor = if (line > 0) {
            OpenFileDescriptor(project, file, line - 1, maxOf(column - 1, 0))
        } else {
            OpenFileDescriptor(project, file)
        }
        descriptor.navigate(focus)
        if (line <= 0 || endLine <= line) return
        val editor = FileEditorManager.getInstance(project).selectedTextEditor?.takeIf { it.virtualFile == file } ?: return
        val document = editor.document
        val first = minOf(line - 1, document.lineCount - 1)
        val last = minOf(endLine - 1, document.lineCount - 1)
        editor.selectionModel.setSelection(document.getLineStartOffset(first), document.getLineEndOffset(last))
        editor.caretModel.moveToOffset(document.getLineStartOffset(first))
    }

    /** Resolves, finds and opens [filePath] (see [navigate]); null if there's no such file. */
    suspend fun open(project: Project, filePath: String, line: Int, column: Int, endLine: Int, focus: Boolean): VirtualFile? {
        val path = resolve(project, filePath) ?: return null
        val file = withContext(Dispatchers.IO) { findFile(path) } ?: return null
        withContext(Dispatchers.EDT) { navigate(project, file, line, column, endLine, focus) }
        return file
    }

    /**
     * A link from Claude Code's panel (see [FileLink]): opens it, looking it up on a pooled thread and opening it on the
     * EDT. [done] gets false when it isn't a file here, so the caller can fall back.
     */
    fun openLink(project: Project, href: String, done: (opened: Boolean) -> Unit) {
        val app = ApplicationManager.getApplication()
        app.executeOnPooledThread {
            val link = FileLink.parse(href)
            // a path the file system can't take (InvalidPathException) isn't a file here either
            val file = link?.let { runCatching { resolve(project, it.path) }.getOrNull() }?.let(::findFile)
            if (link == null || file == null) {
                done(false)
                return@executeOnPooledThread
            }
            app.invokeLater({
                navigate(project, file, link.line, 1, link.endLine, focus = true)
                done(true)
            }, project.disposed)
        }
    }
}
