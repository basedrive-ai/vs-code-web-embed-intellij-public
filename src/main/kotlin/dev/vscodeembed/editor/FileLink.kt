package dev.vscodeembed.editor

import java.net.URLDecoder

/**
 * A file link from Claude Code's panel: a path relative to the project (or absolute, or `file://`), optionally with
 * `#L12` or `#L12-20` / `#L12-L20`. [line] is 1-based (a link without a line: the file's top); [endLine] 0 = no range.
 */
data class FileLink(val path: String, val line: Int, val endLine: Int) {

    companion object {
        private val LINES = Regex("""^L(\d+)(?:-L?(\d+))?$""")

        /** Parses an href; null if it has no usable path. */
        fun parse(href: String): FileLink? {
            val rawPath = href.substringBefore('#').removePrefix("file://")
            val fragment = href.substringAfter('#', missingDelimiterValue = "")
            // '+' is a literal plus in a path, not a space
            val path = runCatching { URLDecoder.decode(rawPath.replace("+", "%2B"), Charsets.UTF_8) }.getOrNull()
            if (path.isNullOrBlank()) return null
            val lines = LINES.find(fragment)?.groupValues
            val line = lines?.get(1)?.toIntOrNull() ?: 1
            val endLine = lines?.get(2)?.toIntOrNull() ?: 0
            return FileLink(path, line, endLine)
        }
    }
}
