package com.angussoftware.fueldashboard.network

/** The qwencloud CLI cannot run on Android — desktop-only provider kind. */
internal actual suspend fun runQwenUsageSummary(): String {
    throw QwenCliUnavailable("Qwen Token Plan is desktop only — connect to the desktop dashboard to see it.")
}

/** No CLI on this platform — sessions are the desktop's business. */
internal actual suspend fun qwenSessionStatus(): QwenSessionNotice? = null

/** Re-auth needs the desktop CLI; refused here. */
internal actual suspend fun reauthorizeQwenSession(): String? =
    "Re-authorize from the desktop dashboard"
