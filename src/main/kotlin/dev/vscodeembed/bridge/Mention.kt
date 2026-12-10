package dev.vscodeembed.bridge

import com.intellij.openapi.editor.Editor
import com.intellij.openapi.fileEditor.FileDocumentManager

/**
 * A file, folder or line range for Claude Code. Lines are 1-based; 0 = the whole file. [at]: when it was picked.
 * [savedAt]: when the IDE saved the file so that its lines are on disk ([mentionOf]); 0 = it didn't have to.
 */
data class Mention(
    val path: String,
    val startLine: Int = 0,
    val endLine: Int = 0,
    val at: Long = System.currentTimeMillis(),
    val savedAt: Long = 0,
)

/**
 * The editor's selected lines, or its whole file when nothing is selected; null if it isn't a local file.
 *
 * Lines go to VS Code web as numbers, and VS Code and Claude Code read the file from disk: text typed since the last
 * save has other line numbers there, or isn't there at all. So a file with unsaved text is saved before its lines
 * are sent, and the bridge waits for VS Code to read it again ([Mention.savedAt]). Call on the EDT.
 */
fun mentionOf(editor: Editor): Mention? {
    val documents = FileDocumentManager.getInstance()
    val document = editor.document
    val file = documents.getFile(document)?.takeIf { it.isInLocalFileSystem } ?: return null
    val selection = editor.selectionModel
    if (!selection.hasSelection()) return Mention(file.path)
    var savedAt = 0L
    if (documents.isDocumentUnsaved(document)) {
        val before = System.currentTimeMillis()
        documents.saveDocument(document)
        if (!documents.isDocumentUnsaved(document)) savedAt = before // a read-only file stays unsaved
    }
    val start = document.getLineNumber(selection.selectionStart)
    var end = document.getLineNumber(selection.selectionEnd)
    if (end > start && document.getLineStartOffset(end) == selection.selectionEnd) end-- // ends at a line start
    return Mention(file.path, start + 1, end + 1, savedAt = savedAt)
}
