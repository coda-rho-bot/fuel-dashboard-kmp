package com.angussoftware.fueldashboard.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.util.concurrent.TimeUnit

/**
 * Desktop implementation: shells out to the official qwencloud CLI.
 *
 * `bash -lc` for PATH parity with the login-shell environments the CLI
 * is installed into (npm global bin, ~/.local/bin) — the same
 * discrepancy ClaudeLogin solves. The command is a fixed constant, so
 * the shell is not an injection surface.
 *
 * Auth failures are recognized by the CLI's own structured JSON error
 * (`{"error":{"code":"AUTH_REQUIRED",...}}`) and re-thrown as
 * [QwenCliAuth] so the tile can say "run: qwencloud login" instead of a
 * generic failure.
 */
internal actual suspend fun runQwenUsageSummary(): String = withContext(Dispatchers.IO) {
    val process = ProcessBuilder("bash", "-lc", QWEN_USAGE_COMMAND)
        .redirectErrorStream(true)
        .start()
    try {
        withTimeout(45_000L) {
            val output = process.inputStream.bufferedReader().use { it.readText() }
            if (process.waitFor() != 0) {
                throw classifyCliFailure(output)
            }
            if (output.contains("\"AUTH_REQUIRED\"")) {
                throw QwenCliAuth("not logged in — run: qwencloud login")
            }
            output
        }
    } catch (e: Exception) {
        runCatching { process.destroyForcibly() }
        throw e
    }
}

/** A non-zero exit with no recognized auth marker is a CLI/infra problem. */
private fun classifyCliFailure(output: String): Exception =
    if (output.contains("AUTH_REQUIRED")) {
        QwenCliAuth("not logged in — run: qwencloud login")
    } else {
        QwenCliUnavailable(
            output.lineSequence().firstOrNull { it.isNotBlank() }?.take(100) ?: "qwencloud CLI failed"
        )
    }

internal const val QWEN_USAGE_COMMAND = "qwencloud usage summary --format json --period month"
