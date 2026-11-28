package com.angussoftware.fueldashboard.network

/** Android has no Codex CLI auth file; use a desktop Remote Dashboard instead. */
internal actual fun readCodexAuth(configDir: String?): CodexAuth? = null