package com.angussoftware.fueldashboard.network

import com.angussoftware.fueldashboard.model.ProviderAdapter
import com.angussoftware.fueldashboard.model.ProviderReport
import com.angussoftware.fueldashboard.model.ProviderType
import com.angussoftware.fueldashboard.model.ReportWindow
import com.angussoftware.fueldashboard.util.epochMillis
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import kotlin.math.roundToInt

/**
 * Generic OpenAI-compatible endpoint: any server that speaks the OpenAI
 * wire protocol (vLLM, llama.cpp, Ollama's compat route, LiteLLM proxies,
 * self-hosted gateways).
 *
 * What this adapter honestly knows:
 * - **Up/down**: `GET {base}/v1/models` with the Bearer key. 2xx = the
 *   endpoint is reachable and the key is accepted → available.
 * - **Rate limits**: when the response carries OpenAI-style rate-limit
 *   headers (`x-ratelimit-*`), they become a live gauge. Most compatible
 *   servers don't send them — that's fine, absence renders no fake
 *   numbers.
 *
 * What it does NOT claim:
 * - **Spend**: there is no cross-server billing route. This provider type
 *   never reports dollars — no budget bar, no invented spend.
 * - **Model quotas**: compatible servers expose no usage/quota API shape
 *   we can rely on.
 *
 * The base URL has NO default — it is the one piece of configuration that
 * makes a compatible endpoint what it is, and defaulting it to
 * api.openai.com would silently send keys meant for a self-hosted server
 * to OpenAI.
 */
class OpenAiCompatibleProviderAdapter(
    override val providerId: String,
    private val apiKey: String,
    private val baseUrl: String,
    private val customDisplayName: String? = null,
) : ProviderAdapter {

    override val displayName: String
        get() = customDisplayName?.takeIf { it.isNotBlank() } ?: "OpenAI-compatible"

    override val providerType: ProviderType = ProviderType.RATE_LIMIT

    override suspend fun poll(): ProviderReport {
        return try {
            val normalizedBase = normalizeBaseUrl(baseUrl)
            val response: HttpResponse = SharedHttpClient.client.get("$normalizedBase$MODELS_PATH") {
                header(HttpHeaders.Authorization, "Bearer $apiKey")
            }

            if (!response.status.isSuccess()) {
                // Wrong key is the most common setup failure and it is not
                // a network problem — say which one it is.
                val why = when (response.status.value) {
                    401, 403 -> "key rejected (HTTP ${response.status.value})"
                    else -> "endpoint unreachable (HTTP ${response.status.value})"
                }
                return ProviderReport(
                    providerId = providerId,
                    displayName = displayName,
                    type = ProviderType.RATE_LIMIT,
                    available = false,
                    rawDisplay = why,
                )
            }

            // OpenAI-style rate-limit headers, when the server sends them.
            // Absent on most compatible servers — absence is not an error.
            rateLimitReport(
                providerId = providerId,
                displayName = displayName,
                headerLookup = { name -> response.headers[name] },
            )
        } catch (e: Exception) {
            ProviderReport(
                providerId = providerId,
                displayName = displayName,
                type = ProviderType.RATE_LIMIT,
                available = false,
                rawDisplay = e.message?.let { "error: ${it.take(80)}" } ?: "connection failed",
            )
        }
    }

    override fun close() = Unit // SharedHttpClient owns the client lifecycle

    companion object {

        /**
         * Builds the available report from whatever rate-limit headers the
         * server sent (Kotlin immutable Map<String,String>-ish lookup over
         * Ktor headers — commonTest tests this without HTTP). Headers
         * absent → windows empty → "connected" with no fake numbers.
         */
        internal fun rateLimitReport(
            providerId: String,
            displayName: String,
            headerLookup: (String) -> String?,
            nowMs: Long = epochMillis(),
        ): ProviderReport {
            // -1 means "unknown" on some OpenAI tiers (documented in
            // OpenAIProviderAdapter) and LiteLLM forwards it verbatim —
            // a fabricated 0% (empty-tank) gauge is the exact lie this
            // provider kind exists to avoid. Treat negatives as absent.
            val limitReq = headerLookup(HDR_LIMIT_REQUESTS)?.toIntOrNull()
            val remainingReq = headerLookup(HDR_REMAINING_REQUESTS)?.toIntOrNull()?.takeIf { it >= 0 }
            val resetReqMs = headerLookup(HDR_RESET_REQUESTS)
                ?.let { parseResetSeconds(it) }
                ?.let { nowMs + it * 1000L }

            val windows = buildList {
                if (limitReq != null && remainingReq != null && limitReq > 0) {
                    add(
                        ReportWindow(
                            name = "Requests/min",
                            remainingPct = ((remainingReq * 100.0) / limitReq).roundToInt().coerceIn(0, 100),
                            resetsAt = resetReqMs,
                            windowHours = 1.0 / 60.0,
                        )
                    )
                }
                val limitTok = headerLookup(HDR_LIMIT_TOKENS)?.toLongOrNull()
                val remainingTok = headerLookup(HDR_REMAINING_TOKENS)?.toLongOrNull()?.takeIf { it >= 0 }
                if (limitTok != null && remainingTok != null && limitTok > 0) {
                    add(
                        ReportWindow(
                            name = "Tokens/min",
                            remainingPct = ((remainingTok * 100.0) / limitTok).roundToInt().coerceIn(0, 100),
                            resetsAt = resetReqMs,
                            windowHours = 1.0 / 60.0,
                        )
                    )
                }
            }

            return ProviderReport(
                providerId = providerId,
                displayName = displayName,
                type = ProviderType.RATE_LIMIT,
                available = true,
                remainingPct = windows.firstOrNull()?.remainingPct,
                resetsAt = windows.firstOrNull()?.resetsAt,
                windowHours = 1.0 / 60.0,
                windows = windows,
                // Empty when windows exist: the RATE_LIMIT branch already
                // renders one row per window — a rawDisplay line here would
                // repeat the same numbers underneath.
                rawDisplay = if (windows.isEmpty()) "connected" else "",
            )
        }

        /**
         * Trailing "/" or "/v1" on a pasted base URL is the most common
         * fat-finger for this kind's primary field, and raw concatenation
         * turns it into a 404 that reads as a down server instead of a
         * fixable URL. vLLM's own logs call the endpoint ".../v1", so
         * users paste it exactly that way.
         */
        internal fun normalizeBaseUrl(url: String): String = url.trim()
            .removeSuffix("/")
            .removeSuffix("/v1")
            .removeSuffix("/")

        internal fun parseResetSeconds(value: String): Long? {
            // OpenAI sends e.g. "1s" or "1m20s"; compatible servers vary.
            // Plain integer seconds is the common simple form.
            value.toLongOrNull()?.let { return it }
            val m = Regex("(?:(\\d+)m)?(?:([\\d.]+)s)?").matchEntire(value.trim()) ?: return null
            val mins = m.groupValues[1].toLongOrNull() ?: 0L
            val secs = m.groupValues[2].toDoubleOrNull()?.toLong() ?: 0L
            return if (mins == 0L && secs == 0L) null else mins * 60L + secs
        }
        private const val MODELS_PATH = "/v1/models"
        private const val HDR_LIMIT_REQUESTS = "x-ratelimit-limit-requests"
        private const val HDR_REMAINING_REQUESTS = "x-ratelimit-remaining-requests"
        private const val HDR_RESET_REQUESTS = "x-ratelimit-reset-requests"
        private const val HDR_LIMIT_TOKENS = "x-ratelimit-limit-tokens"
        private const val HDR_REMAINING_TOKENS = "x-ratelimit-remaining-tokens"
    }
}
