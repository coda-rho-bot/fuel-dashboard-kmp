package com.angussoftware.fueldashboard.network

/** iOS has no Codex CLI auth file; use a desktop Remote Dashboard instead. */
internal actual fun readCodexAuth(configDir: String?): CodexAuth? = null