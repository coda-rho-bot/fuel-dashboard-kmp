package com.angussoftware.fueldashboard.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Desktop implementation: shells out to the official qwencloud CLI.
 *
 * ## Path resolution
 *
 * `bash -lc` covers login-shell PATH (~/.local/bin etc.) but NOT the
 * nvm-managed npm global bin this CLI typically installs into — nvm is
 * an interactive-rc construct. So the CLI is resolved explicitly:
 * PATH first, then the common install roots (the per-version bin under
 * ~/.local/bin, ~/.npm-global/bin, /usr/local/bin). A settings field is
 * never consulted for this — the executable is discovered, not
 * configured, so it cannot become an injection surface.
 *
 * ## Error classification
 *
 * The CLI emits structured JSON for auth failures
 * (`{"error":{"code":"AUTH_REQUIRED",...}}`), which is re-thrown as
 * [QwenCliAuth] so the tile can say "run: qwencloud login" instead of a
 * generic failure. Anything else non-zero is [QwenCliUnavailable].
 */
internal actual suspend fun runQwenUsageSummary(): String = withContext(Dispatchers.IO) {
    val resolved = resolveQwenCli() ?: throw QwenCliUnavailable(
        "qwencloud CLI not found — npm install -g @qwencloud/qwencloud-cli"
    )
    val process = ProcessBuilder("bash", "-lc", "\"${resolved.absolutePath}\" usage summary --format json --period month")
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

/**
 * Resolves the qwencloud executable: $PATH via `which` first, then the
 * known install roots. Returns null when nothing runnable exists.
 */
internal fun resolveQwenCli(home: String = System.getProperty("user.home")): File? {
    // 1. PATH lookup (works when the app inherits an nvm shell's PATH).
    runCatching {
        val which = ProcessBuilder("bash", "-lc", "command -v qwencloud")
            .redirectErrorStream(true)
            .start()
        if (which.waitFor(5, TimeUnit.SECONDS)) {
            val path = which.inputStream.bufferedReader().use { it.readText() }.trim()
            if (path.startsWith("/") && File(path).canExecute()) return File(path)
        }
    }
    // 2. Known install roots, newest nvm version first.
    val roots = buildList {
        File(home, ".nvm/versions/node").takeIf { it.isDirectory }
            ?.listFiles { f -> f.isDirectory }?.sortedByDescending { it.name }
            ?.forEach { add(File(it, "bin/qwencloud")) }
        add(File(home, ".local/bin/qwencloud"))
        add(File(home, ".npm-global/bin/qwencloud"))
        add(File("/usr/local/bin/qwencloud"))
    }
    return roots.firstOrNull { it.canExecute() }
}
