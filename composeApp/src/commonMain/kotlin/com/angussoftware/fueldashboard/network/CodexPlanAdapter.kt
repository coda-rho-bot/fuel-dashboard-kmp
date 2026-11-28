package com.angussoftware.fueldashboard.network

import com.angussoftware.fueldashboard.model.ProviderAdapter
import com.angussoftware.fueldashboard.model.ProviderReport
import com.angussoftware.fueldashboard.model.ProviderType
import com.angussoftware.fueldashboard.model.ReportWindow
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.isSuccess
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlin.math.roundToInt

/**
 * Reports the Codex ChatGPT-plan quota from the Codex CLI's local session.
 *
 * `auth.json` is reread for every poll. In particular, this adapter never uses
 * or rotates `refresh_token`: the CLI owns refresh and token rotation, while
 * this app sends only the current access token. That deliberate v1 trade-off
 * avoids the one unrecoverable failure here — invalidating the Codex CLI's
 * session by racing its single-use refresh token.
 *
 * The `wham/usage` endpoint is unofficial and may change. If it does, the
 * defensive parser returns no data rather than crashing or inventing a gauge.
 * Future maintainers may investigate Codex app-server's
 * `account/rateLimits/read` command as a fallback.
 *
 * This provider is desktop-only because the Codex CLI credentials live in
 * `~/.codex`; mobile builds receive the reading through Remote Dashboard.
 */
class CodexPlanAdapter(
    /** Stable provider id used to associate reports with settings. */
    override val providerId: String,
    /** Optional endpoint host override used by tests; production uses ChatGPT. */
    private val baseUrl: String = CHATGPT_BASE_URL,
    /** Optional custom name shown on the provider card. */
    customDisplayName: String? = null,
    /** Blank means the Codex CLI's default `~/.codex` directory. */
    private val configDir: String? = null,
) : ProviderAdapter {

    /** Display name shown on the provider card. */
    override val displayName: String = customDisplayName ?: "Codex (ChatGPT plan)"
    /** Codex plan usage is represented by refilling quota windows. */
    override val providerType: ProviderType = ProviderType.WINDOW_CREDIT

    private val client = SharedHttpClient.client

    /** Polls the current local session and ChatGPT usage snapshot. */
    override suspend fun poll(): ProviderReport {
        val auth = readCodexAuth(configDir)
            ?.takeIf { it.authMode == CHATGPT_AUTH_MODE }
            ?: return unavailableReport()

        val response = runCatching {
            client.get("$baseUrl$USAGE_PATH") {
                header(HttpHeaders.Authorization, "Bearer ${auth.accessToken}")
                header(ACCOUNT_HEADER, auth.accountId)
            }
        }.getOrNull() ?: return unavailableReport()

        if (!response.status.isSuccess()) return unavailableReport()

        val payload = runCatching { response.bodyAsText() }.getOrNull()
            ?: return unavailableReport()
        return parseCodexUsage(payload)?.let(::mapToProviderReport) ?: unavailableReport()
    }

    /**
     * Converts a validated usage snapshot to the dashboard's two-window gauge
     * model. The limiting headline is taken from the window with the least
     * remaining quota; a tie goes to the longer window.
     */
    internal fun mapToProviderReport(response: CodexUsageSnapshot): ProviderReport {
        val windows = response.windows.mapNotNull { window ->
            val name = classifyWindow(window.durationSeconds) ?: return@mapNotNull null
            ReportWindow(
                name = name,
                remainingPct = (100.0 - window.usedPercent).roundToInt().coerceIn(0, 100),
                resetsAt = window.resetAtSeconds
                    .takeIf { it >= 0 }
                    ?.let { it * 1_000L },
                windowHours = when (name) {
                    FIVE_HOUR_NAME -> FIVE_HOUR_WINDOW_HOURS
                    WEEKLY_NAME -> WEEKLY_WINDOW_HOURS
                    else -> 0.0
                },
            )
        }.sortedBy { if (it.name == FIVE_HOUR_NAME) 0 else 1 }

        val headline = windows.minWithOrNull(
            compareBy<ReportWindow> { it.remainingPct }.thenByDescending { it.windowHours },
        )
        return ProviderReport(
            providerId = providerId,
            displayName = displayName,
            type = providerType,
            remainingPct = headline?.remainingPct,
            resetsAt = headline?.resetsAt,
            windowHours = headline?.windowHours ?: 0.0,
            resetEstimated = headline?.resetEstimated ?: false,
            available = windows.isNotEmpty(),
            windows = windows,
            rawDisplay = listOfNotNull(
                windows.firstOrNull { it.name == FIVE_HOUR_NAME }?.remainingPct?.let { "5h:${100 - it}%" },
                windows.firstOrNull { it.name == WEEKLY_NAME }?.remainingPct?.let { "weekly:${100 - it}%" },
            ).joinToString(" ").let { if (it.isEmpty()) it else "used $it" },
            limitingWindow = headline?.name?.takeIf { windows.size > 1 },
        )
    }

    /** Releases no per-adapter resources; the shared HTTP client remains owned by the app. */
    override fun close() = Unit

    private fun unavailableReport() = ProviderReport(
        providerId = providerId,
        displayName = displayName,
        type = providerType,
        available = false,
    )

    companion object {
        private const val CHATGPT_BASE_URL = "https://chatgpt.com"
        private const val USAGE_PATH = "/backend-api/wham/usage"
        private const val ACCOUNT_HEADER = "ChatGPT-Account-Id"
        private const val CHATGPT_AUTH_MODE = "chatgpt"
        private const val FIVE_HOUR_MIN_SECONDS = 10_000L
        private const val FIVE_HOUR_MAX_SECONDS = 30_000L
        private const val WEEKLY_MIN_SECONDS = 600_000L
        private const val FIVE_HOUR_WINDOW_HOURS = 5.0
        private const val WEEKLY_WINDOW_HOURS = 168.0

        internal const val FIVE_HOUR_NAME = "5-hour"
        internal const val WEEKLY_NAME = "Weekly"

        /** Maps the endpoint's duration, never its primary/secondary position. */
        internal fun classifyWindow(durationSeconds: Long): String? = when {
            durationSeconds >= WEEKLY_MIN_SECONDS -> WEEKLY_NAME
            durationSeconds in FIVE_HOUR_MIN_SECONDS..FIVE_HOUR_MAX_SECONDS -> FIVE_HOUR_NAME
            else -> null
        }
    }
}

/** Credentials needed for one Codex usage request; refresh tokens are excluded. */
internal data class CodexAuth(
    val authMode: String,
    val accessToken: String,
    val accountId: String,
)

/** One validated rate-limit window from the wham usage response. */
internal data class CodexUsageWindow(
    val durationSeconds: Long,
    val usedPercent: Double,
    val resetAtSeconds: Long,
)

/** Validated subset of the unofficial wham usage response. */
internal data class CodexUsageSnapshot(val windows: List<CodexUsageWindow>)

/**
 * Parses the local auth JSON without retaining or touching refresh credentials.
 * Any malformed or incomplete required field becomes a clean no-data result.
 *
 * Two layouts are accepted because Codex changed formats across versions:
 * older flat `{"auth_mode","access_token","account_id"}` and the current
 * `{"auth_mode","tokens":{"access_token","account_id"}}`. Field lookup never
 * touches `refresh_token`, so both layouts parse without reading it.
 */
internal fun parseCodexAuth(payload: String): CodexAuth? = runCatching {
    val root = SharedHttpClient.json.parseToJsonElement(payload).jsonObject
    val authMode = root.stringValue("auth_mode") ?: return@runCatching null
    val tokens = root["tokens"]?.jsonObject
    val accessToken = root.stringValue("access_token")
        ?: tokens?.stringValue("access_token")
        ?: return@runCatching null
    val accountId = root.stringValue("account_id")
        ?: tokens?.stringValue("account_id")
        ?: return@runCatching null
    CodexAuth(authMode, accessToken, accountId)
}.getOrNull()

/**
 * Parses the fields needed by the two quota gauges. A missing secondary window
 * is valid for Pro plans; a present but malformed window invalidates the whole
 * snapshot so stale or partial data is never displayed as current.
 */
internal fun parseCodexUsage(payload: String): CodexUsageSnapshot? = runCatching {
    val root = SharedHttpClient.json.parseToJsonElement(payload).jsonObject
    val rateLimit = root["rate_limit"]?.jsonObject ?: return@runCatching null
    val windows = listOf("primary_window", "secondary_window").mapNotNull { key ->
        val element = rateLimit[key] ?: return@mapNotNull null
        parseCodexWindow(element) ?: return@runCatching null
    }
    if (windows.none { CodexPlanAdapter.classifyWindow(it.durationSeconds) != null }) {
        return@runCatching null
    }
    CodexUsageSnapshot(windows)
}.getOrNull()

private fun parseCodexWindow(element: JsonElement): CodexUsageWindow? {
    val window = element.jsonObject
    val usedPercent = window.numberValue("used_percent")
        ?.takeIf { it.isFinite() && it in 0.0..100.0 }
        ?: return null
    val resetAt = window.longValue("reset_at") ?: return null
    val duration = window.longValue("limit_window_seconds") ?: return null
    return CodexUsageWindow(duration, usedPercent, resetAt)
}

private fun JsonObject.stringValue(name: String): String? = this[name]
    ?.jsonPrimitive
    ?.contentOrNull
    ?.takeIf { it.isNotBlank() }

private fun JsonObject.numberValue(name: String): Double? = this[name]
    ?.jsonPrimitive
    ?.doubleOrNull

private fun JsonObject.longValue(name: String): Long? = this[name]
    ?.jsonPrimitive
    ?.longOrNull

/** Reads the current auth file on every poll; platform implementations never write it. */
internal expect fun readCodexAuth(configDir: String? = null): CodexAuth?