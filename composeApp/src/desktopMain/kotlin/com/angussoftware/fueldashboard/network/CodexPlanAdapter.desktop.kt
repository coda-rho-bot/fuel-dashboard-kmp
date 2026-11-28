package com.angussoftware.fueldashboard.network

import java.io.File

/**
 * Reads Codex CLI's plain-text auth file on every invocation. It intentionally
 * extracts only the access token and account id; refresh tokens are never
 * read, sent, written, or rotated by the dashboard.
 */
internal actual fun readCodexAuth(configDir: String?): CodexAuth? {
    val home = System.getProperty("user.home") ?: return null
    val configured = configDir?.trim().orEmpty()
    val directory = when {
        configured.isEmpty() -> File(home, ".codex")
        configured == "~" -> File(home)
        configured.startsWith("~/") -> File(home, configured.substring(2))
        else -> File(configured)
    }
    val file = File(directory, "auth.json")
    if (!file.isFile || !file.canRead()) return null
    return runCatching { parseCodexAuth(file.readText()) }.getOrNull()
}