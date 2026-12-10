package dev.vscodeembed.editor

import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFileManager
import kotlinx.coroutines.delay
import java.nio.file.InvalidPathException
import java.nio.file.Path

/**
 * Files that changed on disk from inside the panel: saved in VS Code's editor, written by Claude Code, or by a command
 * in VS Code's terminal.
 *
 * The IDE looks at the disk when its window becomes the active one (or a tab is opened). The panel is inside that
 * window, so going from it to the IDE's editor is no such moment: a file that is open in the IDE kept showing its old
 * text until Reload from Disk. With VS Code in a window of its own the problem doesn't exist, because coming back
 * from it activates the IDE's window.
 *
 * So the bridge reports what its file watcher sees (`vscodeembed_bridge`, op `changed`; `bridge/lib/changes.js`),
 * and the IDE reads exactly those files again, at once.
 */
object ChangedOnDisk {

    /** More than the bridge sends in one report (`maxPaths` in `bridge/lib/changes.js`); the rest would be dropped. */
    const val MAX_PATHS = 500

    /** The IDE's own file watcher has reported a change by then, which [readAll] relies on. */
    private const val WATCHER_MS = 500L

    /** The absolute paths in [lines] (one per line), each once; what isn't one is left out. */
    fun pathsOf(lines: String): List<Path> = lines.lineSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .mapNotNull {
            try {
                Path.of(it).takeIf(Path::isAbsolute)?.normalize()
            } catch (_: InvalidPathException) {
                null
            }
        }
        .distinct()
        .take(MAX_PATHS)
        .toList()

    /**
     * Reads [paths] again, whatever the IDE's file watcher has noticed so far (the bridge's report can be the first to
     * arrive). A file the IDE knows is checked itself: changed or deleted. One it doesn't know is new: the nearest
     * folder it does know is checked, and finds it. Not on the EDT: looking a file up can touch the disk.
     */
    fun read(paths: List<Path>) {
        val fs = LocalFileSystem.getInstance()
        val files = paths.mapNotNull { path -> generateSequence(path) { it.parent }.firstNotNullOfOrNull(fs::findFileByNioFile) }
            .distinct()
        if (files.isNotEmpty()) VfsUtil.markDirtyAndRefresh(true, false, false, *files.toTypedArray())
    }

    /**
     * Too many files changed to name them (a build, a checkout): what the IDE does when its window becomes the active
     * one, a look at everything its own file watcher reported.
     */
    suspend fun readAll() {
        delay(WATCHER_MS)
        VirtualFileManager.getInstance().asyncRefresh()
    }
}
