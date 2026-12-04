package dev.vscodeembed.bridge

import com.intellij.openapi.editor.Editor
import com.intellij.openapi.fileEditor.FileDocumentManager

/** A file, folder or line range for Claude Code. Lines are 1-based; 0 = the whole file. [at]: when it was picked. */
data class Mention(
    val path: String,
    val startLine: Int = 0,
    val endLine: Int = 0,
    val at: Long = System.currentTimeMillis(),
)

/** The editor's selected lines, or its whole file when nothing is selected; null if it isn't a local file. */
fun mentionOf(editor: Editor): Mention? {
    val file = FileDocumentManager.getInstance().getFile(editor.document)?.takeIf { it.isInLocalFileSystem } ?: return null
    val selection = editor.selectionModel
    if (!selection.hasSelection()) return Mention(file.path)
    val document = editor.document
    val start = document.getLineNumber(selection.selectionStart)
    var end = document.getLineNumber(selection.selectionEnd)
    if (end > start && document.getLineStartOffset(end) == selection.selectionEnd) end-- // ends at a line start
    return Mention(file.path, start + 1, end + 1)
}
