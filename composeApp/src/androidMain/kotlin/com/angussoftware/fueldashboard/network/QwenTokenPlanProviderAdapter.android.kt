package com.angussoftware.fueldashboard.network

/** The qwencloud CLI cannot run on Android — desktop-only provider kind. */
internal actual suspend fun runQwenUsageSummary(): String {
    throw QwenCliUnavailable("Qwen Token Plan is desktop only — connect to the desktop dashboard to see it.")
}
