package dev.vscodeembed

/**
 * Identifiers shared across the plugin; each must match `plugin.xml` (or, for bridge commands, `bridge/extension.js`).
 *
 * They are ids, not what users read: the IDE keeps each user's docking of the tool window and settings for the
 * notification groups by them, so they stay "VS Code Embed" though the plugin is now Claude Code GUI: VS Code Embed.
 * The names shown are in `messages/VsCodeEmbedBundle.properties`.
 */
object VsCodeEmbed {

    /** The tool window that shows VS Code web. */
    const val TOOL_WINDOW_ID = "VS Code Embed"

    /** Balloons that go away on their own. */
    const val NOTIFICATION_GROUP = "VS Code Embed"

    /** Sticky balloons: offers the user should answer. */
    const val TIPS_NOTIFICATION_GROUP = "VS Code Embed Tips"
}

/** Action ids from `plugin.xml`. */
object ActionIds {
    const val RELOAD = "dev.vscodeembed.Reload"
    const val RESTART = "dev.vscodeembed.Restart"
    const val CLAUDE_ONLY = "dev.vscodeembed.ClaudeOnly"
    const val SHOW_EDITOR = "dev.vscodeembed.ShowEditor"
    const val IN_PROCESS_MODE = "dev.vscodeembed.InProcessMode"
    const val SETUP = "dev.vscodeembed.Setup"
    const val GUIDE = "dev.vscodeembed.Guide"
    const val OPEN_IN_BROWSER = "dev.vscodeembed.OpenInBrowser"
    const val COPY_DIAGNOSTICS = "dev.vscodeembed.CopyDiagnostics"
    const val KEEP_RUNNING = "dev.vscodeembed.KeepRunning"
}

/** VS Code commands the bridge (`bridge/extension.js`) registers and runs when IntelliJ posts them. */
object BridgeCommands {
    const val SHOW_EDITOR = "vscodeEmbed.showEditor"
    const val HIDE_EDITOR = "vscodeEmbed.hideEditor"

    /** Closes VS Code's side bars and bottom panel: under Claude Code they left its panel no room (CoverEditor). */
    const val MAKE_ROOM = "vscodeEmbed.makeRoom"
}
