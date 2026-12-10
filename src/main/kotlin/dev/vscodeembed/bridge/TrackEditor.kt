package dev.vscodeembed.bridge

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.event.SelectionEvent
import com.intellij.openapi.editor.event.SelectionListener
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorManagerEvent
import com.intellij.openapi.fileEditor.FileEditorManagerListener
import com.intellij.openapi.fileEditor.TextEditor
import com.intellij.openapi.project.Project
import com.intellij.openapi.startup.ProjectActivity
import com.intellij.util.Alarm

/** Keeps [BridgeEvents.editor] in step with the project's selected editor and its selection (for Claude's chip). */
class TrackEditor : ProjectActivity {

    override suspend fun execute(project: Project) {
        val events = project.service<BridgeEvents>()

        fun update() {
            if (project.isDisposed) return
            val manager = FileEditorManager.getInstance(project)
            // With focus outside the editors (e.g. in the plugin's panel) selectedTextEditor can be null: fall back
            // to the selected editor, and keep the last file unless no files are open at all.
            val editor = manager.selectedTextEditor ?: (manager.selectedEditor as? TextEditor)?.editor
            val mention = editor?.let(::mentionOf)
            if (mention == null && manager.openFiles.isNotEmpty()) return
            events.setEditor(mention?.path.orEmpty(), mention?.startLine ?: 0, mention?.endLine ?: 0, mention?.savedAt ?: 0)
        }

        // A selection being dragged, or extended with the keyboard, changes many times a second, and each change makes
        // VS Code web switch editors to show it to Claude Code: only the selection it settles on is passed on.
        val settle = Alarm(Alarm.ThreadToUse.SWING_THREAD, events)
        fun updateWhenSettled() {
            settle.cancelAllRequests()
            settle.addRequest(::update, SELECTION_SETTLE_MS)
        }

        ApplicationManager.getApplication().invokeLater({ update() }, project.disposed)
        project.messageBus.connect(events).subscribe(
            FileEditorManagerListener.FILE_EDITOR_MANAGER,
            object : FileEditorManagerListener {
                override fun selectionChanged(event: FileEditorManagerEvent) {
                    settle.cancelAllRequests()
                    update() // another file: at once
                }
            },
        )
        EditorFactory.getInstance().eventMulticaster.addSelectionListener(object : SelectionListener {
            override fun selectionChanged(e: SelectionEvent) {
                if (e.editor.project == project && e.editor == FileEditorManager.getInstance(project).selectedTextEditor) {
                    updateWhenSettled()
                }
            }
        }, events)
    }

    private companion object {
        const val SELECTION_SETTLE_MS = 200
    }
}
