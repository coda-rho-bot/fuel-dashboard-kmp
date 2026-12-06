package com.angussoftware.fueldashboard.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.awt.Desktop
import java.io.File
import java.net.URI
import java.util.concurrent.TimeUnit

/**
 * Desktop QwenCloud session status + on-demand re-authorization.
 *
 * Facts (verified Dec 6 2026 against the CLI source and the live server):
 * the access token lives about two days; the server returns a RefreshToken
 * at login that the CLI never stores; the auth endpoint has no refresh
 * grant. So there is no refresh to perform — the only cure for an expiring
 * token is another device-flow login, which needs a human click in a
 * browser.
 *
 * Design (Harry's UX ruling, Dec 6): the app NEVER opens a browser tab on
 * its own. Each poll asks [status] — one cheap `auth status` call — and
 * when the token is expiring or expired the tile shows a "Click to
 * re-authorize" button. The click runs [reauthorize]: mint a device code,
 * open the approval page the user asked for, wait for the approval, and
 * complete the login.
 *
 * Subprocess discipline (Uncia WH1/WH3 doctrine): waitFor first with a
 * real timeout and destroy on expiry; stdout and stderr read separately;
 * every command built from the trusted resolver path and constants here.
 */
internal object QwenSessionRenewer {

    /** Flag re-auth when the token dies within this horizon. */
    private const val RENEW_AHEAD_MS = 2 * 60 * 60 * 1000L

    /** How long `--complete` waits for the user's approval (device codes live ~5 min). */
    private const val COMPLETE_TIMEOUT_S = 240L

    /**
     * One `auth status` call. Null when the session is healthy with
     * margin; a short human-readable status when re-auth is needed.
     */
    suspend fun status(): QwenSessionNotice? = withContext(Dispatchers.IO) {
        val cli = resolveQwenCliCached { resolveQwenCli() } ?: return@withContext null
        val r = runCli(cli, "auth status --format json", waitSec = 45)
        needsReauth(r.stdout.parseAuthStatus(), System.currentTimeMillis())
    }

    /**
     * The click flow. Null on success; the failure text otherwise.
     * Opens the browser exactly once, and only because the user clicked.
     */
    suspend fun reauthorize(): String? = withContext(Dispatchers.IO) {
        val cli = resolveQwenCliCached { resolveQwenCli() }
            ?: return@withContext "qwencloud CLI not found — npm install -g @qwencloud/qwencloud-cli"
        val init = runCli(cli, "login --init-only --format json", waitSec = 45)
        val url = init.stdout.parseVerificationUrl()?.safeBrowseUrl()
            ?: return@withContext "could not start a login — run: qwencloud login"
        openInBrowser(url)
        val done = runCli(cli, "login --complete --timeout $COMPLETE_TIMEOUT_S --format json", waitSec = COMPLETE_TIMEOUT_S + 10)
        if (done.stdout.parseCompleteSuccess()) {
            null
        } else {
            done.stdout.extractJsonMessage()
                ?: done.stderr.lineSequence().firstOrNull { it.isNotBlank() }?.take(120)
                ?: "approval not received in time — click again to retry"
        }
    }

    private data class CliResult(val stdout: String, val stderr: String, val exit: Int)

    private fun runCli(cli: File, args: String, waitSec: Long): CliResult {
        // Trusted-origin interpolation: the path comes from resolveQwenCli's
        // fixed roots only; args are constants in this file.
        val process = ProcessBuilder("bash", "-lc", "\"${cli.absolutePath}\" $args")
            .start()
        return try {
            val exited = process.waitFor(waitSec, TimeUnit.SECONDS)
            if (!exited) {
                process.destroyForcibly()
                return CliResult("", "qwencloud CLI timed out (${waitSec}s)", -1)
            }
            val stdout = process.inputStream.bufferedReader().use { it.readText().take(16_000) }
            val stderr = process.errorStream.bufferedReader().use { it.readText().take(2_000) }
            CliResult(stdout, stderr, process.exitValue())
        } catch (e: Exception) {
            runCatching { process.destroyForcibly() }
            // The binary could not even be started: whatever was cached
            // about it is no longer true.
            invalidateQwenCliCache()
            throw e
        }
    }

    private fun openInBrowser(url: String) {
        runCatching {
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                Desktop.getDesktop().browse(URI(url))
                return
            }
        }
        runCatching {
            val p = ProcessBuilder("xdg-open", url).start()
            if (!p.waitFor(5, TimeUnit.SECONDS)) p.destroyForcibly()
        }
    }
}

internal data class AuthStatus(
    val authenticated: Boolean,
    val expiresAt: String?,
    val reason: String?,
) {
    /** Epoch ms of the token expiry, or null when unparseable/absent. */
    fun expiresAtMs(): Long? = expiresAt?.let { iso ->
        runCatching { kotlinx.datetime.Instant.parse(iso).toEpochMilliseconds() }.getOrNull()
    }
}

/**
 * The renewal verdict for one `auth status` reading. Null = healthy with
 * at least [aheadMs] of margin. Otherwise a status line the tile shows:
 * an expired token says so; a soon-to-expire one asks before it dies.
 */
internal fun needsReauth(status: AuthStatus, nowMs: Long, aheadMs: Long = 2 * 60 * 60 * 1000L): QwenSessionNotice? {
    if (!status.authenticated) return QwenSessionNotice("Needs re-auth — QwenCloud sign-in expired", lapsed = true)
    val exp = status.expiresAtMs() ?: return null // no expiry info: nothing to act on
    return if (exp - nowMs <= aheadMs) {
        QwenSessionNotice("Needs re-auth — QwenCloud sign-in expires soon", lapsed = false)
    } else {
        null
    }
}

internal fun String.parseAuthStatus(): AuthStatus {
    val obj = runCatching { Json { ignoreUnknownKeys = true }.parseToJsonElement(trim()).jsonObject }.getOrNull()
        ?: return AuthStatus(false, null, null)
    return AuthStatus(
        authenticated = obj["authenticated"]?.jsonPrimitive?.booleanOrNull == true,
        expiresAt = obj["token"]?.jsonObject?.get("expires_at")?.jsonPrimitive?.contentOrNull,
        reason = obj["reason"]?.jsonPrimitive?.contentOrNull,
    )
}

/**
 * Extracts the device-code verification URL from `login --init-only`
 * output. The CLI prints an `events` array; the device_code event carries
 * `verification_url`. Falls back to a plain https URL scan when the
 * shape changes — the caller still validates the host before opening.
 */
internal fun String.parseVerificationUrl(): String? {
    runCatching {
        val events = Json { ignoreUnknownKeys = true }.parseToJsonElement(trim()).jsonObject["events"]?.jsonArray
            ?: return@runCatching
        for (event in events) {
            val eo = event.jsonObject
            if (eo["event"]?.jsonPrimitive?.contentOrNull == "device_code") {
                eo["verification_url"]?.jsonPrimitive?.contentOrNull?.let { return it }
            }
        }
    }
    return Regex("https://[^\\s\"\\\\]+").find(this)?.value?.replace("&amp;", "&")
}

/**
 * The only URL this app will open for a re-auth: https, and exactly the
 * QwenCloud account host. Everything else is refused (null). This is the
 * exit that matters — the whole flow trains one-click approval of a page
 * the machine opened, so the machine may only ever open that one page.
 */
internal fun String.safeBrowseUrl(): String? = runCatching {
    val uri = URI(trim())
    val ok = uri.scheme == "https" && uri.host == "account.qwencloud.com" && uri.userInfo == null
    if (ok) uri.toString() else null
}.getOrNull()

/** True when `login --complete` reported an authenticated session (parsed, not sniffed). */
internal fun String.parseCompleteSuccess(): Boolean = runCatching {
    val events = Json { ignoreUnknownKeys = true }.parseToJsonElement(trim()).jsonObject["events"]?.jsonArray
        ?: return@runCatching false
    events.any { e -> e.jsonObject["authenticated"]?.jsonPrimitive?.booleanOrNull == true }
}.getOrDefault(false)

/**
 * The resolved CLI path, remembered. Resolution forks login shells to probe
 * PATH and install roots; on a resident dashboard polled every 30s that is
 * thousands of shells a day for an answer that changes only when the CLI is
 * (un)installed. The cache is re-validated by executability on every use and
 * dropped whenever a process fails to start (Uncia, PR #199).
 */
@Volatile
internal var cachedQwenCli: File? = null

internal fun resolveQwenCliCached(resolve: () -> File?): File? {
    cachedQwenCli?.let { if (it.canExecute()) return it }
    return resolve()?.also { cachedQwenCli = it }
}

internal fun invalidateQwenCliCache() {
    cachedQwenCli = null
}
