package com.angussoftware.fueldashboard.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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
    val resolved = resolveQwenCliCached { resolveQwenCli() } ?: throw QwenCliUnavailable(
        "qwencloud CLI not found — npm install -g @qwencloud/qwencloud-cli"
    )
    // Command is built from a constant + a path discovered from fixed
    // roots only (see resolveQwenCli) — trusted-origin, not user input.
    // If the resolver ever grows a source that is not hard-coded,
    // quote-escape properly before interpolating here.
    val process = ProcessBuilder("bash", "-lc", "\"${resolved.absolutePath}\" subscription status --format json")
        .start()
    try {
        // waitFor FIRST: a blocking readText() cannot receive coroutine
        // cancellation, so a withTimeout around the read is decorative.
        // waitFor(45s) is a real JVM timeout; on expiry the process is
        // killed before any read blocks the IO thread forever.
        val exited = process.waitFor(45, TimeUnit.SECONDS)
        if (!exited) {
            process.destroyForcibly()
            throw QwenCliUnavailable("qwencloud CLI timed out (45s)")
        }
        // Separate streams: stdout is the JSON parse input and nothing
        // else; stderr is classification context on failure only. A Node
        // deprecation warning on stderr must not masquerade as "no
        // Token Plan on this account" by corrupting the parsed stdout.
        val stdout = process.inputStream.bufferedReader().use { it.readText() }
        val stderr = process.errorStream.bufferedReader().use { it.readText() }
        if (process.exitValue() != 0) {
            throw classifyCliFailure(stdout, stderr)
        }
        if (stdout.contains(AUTH_MARKER)) {
            throw QwenCliAuth("not logged in — run: qwencloud login")
        }
        stdout
    } catch (e: Exception) {
        runCatching { process.destroyForcibly() }
        invalidateQwenCliCache() // a start failure invalidates what was cached
        throw e
    }
}

/** One spelling of the auth marker, both check sites (UGLY fix). */
internal const val AUTH_MARKER = "\"AUTH_REQUIRED\""
internal const val EXPIRY_MARKER = "\"TOKEN_EXPIRED\""

/**
 * Extracts the "message" field value from a single-line CLI error JSON
 * (bounded scan, no eval): returns the text between "message":" and the
 * closing quote. Null when absent — caller supplies the fallback.
 */
internal fun String.extractJsonMessage(): String? {
    val key = "\"message\""
    val i = indexOf(key)
    if (i < 0) return null
    val start = indexOf('"', i + key.length) + 1
    if (start <= i + key.length) return null
    val end = indexOf('"', start)
    if (end < 0) return null
    return substring(start, end).take(120).ifBlank { null }
}

/** A non-zero exit with no recognized auth marker is a CLI/infra problem. */
internal fun classifyCliFailure(stdout: String, stderr: String): Exception =
    if (stdout.contains(AUTH_MARKER) || stderr.contains(AUTH_MARKER) ||
        stdout.contains(EXPIRY_MARKER) || stderr.contains(EXPIRY_MARKER)
    ) {
        // TOKEN_EXPIRED (observed live Dec 3: 2-day access token, refresh
        // did not fire) has the same remedy as not-logged-in: re-run the
        // device-flow login. Without this it landed as a generic
        // QwenCliUnavailable and the tile showed the useless empty-state.
        // The CLI's own message carries the precise remedy — prefer it
        // over the synthesized fallback (Uncia rider, Dec 3).
        val cliLine = stdout.lineSequence().firstOrNull { AUTH_MARKER in it || EXPIRY_MARKER in it }
            ?.extractJsonMessage()
            ?: stderr.lineSequence().firstOrNull { AUTH_MARKER in it || EXPIRY_MARKER in it }
                ?.extractJsonMessage()
        QwenCliAuth(cliLine ?: "not logged in — run: qwencloud login")
    } else {
        val line = stderr.lineSequence().firstOrNull { it.isNotBlank() }
            ?: stdout.lineSequence().firstOrNull { it.isNotBlank() }
        QwenCliUnavailable(line?.take(100) ?: "qwencloud CLI failed")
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
        // waitFor(false) is not an exception — without an explicit kill
        // the hung probe bash outlives this call and accumulates across
        // polls. Destroy, then fall through to the roots list.
        if (!which.waitFor(5, TimeUnit.SECONDS)) {
            which.destroyForcibly()
            return@runCatching
        }
        val path = which.inputStream.bufferedReader().use { it.readText() }.trim()
        if (path.startsWith("/") && File(path).canExecute()) return File(path)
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

/** Desktop session status (see [QwenSessionRenewer]). */
internal actual suspend fun qwenSessionStatus(): QwenSessionNotice? = QwenSessionRenewer.status()

/** Desktop re-auth — only ever called from the user's click. */
internal actual suspend fun reauthorizeQwenSession(): String? = QwenSessionRenewer.reauthorize()
