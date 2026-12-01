package com.angussoftware.fueldashboard.network

import com.angussoftware.fueldashboard.model.ProviderAdapter
import com.angussoftware.fueldashboard.model.ProviderReport
import com.angussoftware.fueldashboard.model.ProviderType
import com.angussoftware.fueldashboard.model.ReportWindow
import com.angussoftware.fueldashboard.util.epochMillis
import io.ktor.client.request.*
import io.ktor.client.request.forms.*
import io.ktor.client.statement.*
import io.ktor.http.*
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlin.math.roundToInt

/**
 * QwenCloud **Token Plan** (individual subscription) gauge.
 *
 * Why this exists as a dedicated kind: the Token Plan inference endpoint
 * (`token-plan.maas.qwencloudapi.com/compatible-mode/v1`) accepts the
 * `sk-sp-` API key for model calls but exposes **no** usage/quota route to
 * that key — the credits, request windows and reset times live behind the
 * QwenCloud console's session gateway, which authenticates with the
 * browser login cookie, not the API key. An OpenAI-compatible provider
 * pointed at the Token Plan endpoint therefore renders "connected" with no
 * gauges — not a bug, just a credential the wrong door doesn't accept.
 *
 * Credential: the `Cookie:` header string copied from a logged-in
 * `home.qwencloud.com` browser session (DevTools → Network → any
 * cs-data.qwencloud.com request → request headers → full Cookie value).
 * Needs at least one of the login tickets (`login_qwencloud_ticket`,
 * `login_aliyunid_ticket`, `qwen_sso_ticket`) to survive; the gateway also
 * wants the console's `sec_token`, which this adapter resolves itself when
 * the cookie does not already carry one.
 *
 * What it reports (WINDOW_CREDIT):
 * - Monthly plan credits as the headline gauge (remaining % + reset).
 * - Rolling request windows when the console reports them (5h / weekly).
 *
 * Failure honesty: an expired console session renders the tile
 * unavailable with "session expired — re-copy the Cookie header", never a
 * fabricated zero. This adapter only ever talks to the QwenCloud gateway;
 * it never sends the cookie anywhere else.
 */
class QwenTokenPlanProviderAdapter(
    override val providerId: String,
    private val cookieHeader: String,
    private val customDisplayName: String? = null,
) : ProviderAdapter {

    override val displayName: String
        get() = customDisplayName?.takeIf { it.isNotBlank() } ?: "Qwen Token Plan"

    override val providerType: ProviderType = ProviderType.WINDOW_CREDIT

    private val client = SharedHttpClient.client

    override suspend fun poll(): ProviderReport {
        return try {
            val secToken = resolveSecToken(cookieHeader)
            if (secToken == null) {
                return sessionExpiredReport("session expired — re-copy the Cookie header")
            }
            val body = fetchUsage(cookieHeader, secToken)
                ?: return sessionExpiredReport("session expired — re-copy the Cookie header")
            parseUsageResponse(body, nowMs = epochMillis(), providerId = providerId, displayName = displayName)
                ?: sessionExpiredReport("usage data unavailable — check console session")
        } catch (e: Exception) {
            ProviderReport(
                providerId = providerId,
                displayName = displayName,
                type = providerType,
                available = false,
                rawDisplay = e.message?.let { "error: ${it.take(80)}" } ?: "connection failed",
            )
        }
    }

    override fun close() = Unit // SharedHttpClient owns the client lifecycle

    private suspend fun fetchUsage(cookie: String, secToken: String): String? {
        val response: HttpResponse = client.post(USAGE_GATEWAY) {
            header(HttpHeaders.Cookie, cookie)
            header(HttpHeaders.ContentType, ContentType.Application.FormUrlEncoded.toString())
            setBody(FormDataContent(Parameters.build {
                append("product", "sfm_bailian")
                append("action", "IntlBroadScopeAspnGateway")
                append("api", USAGE_API)
                append("sec_token", secToken)
                append("region", "ap-southeast-1")
                append("language", "en-US")
                append("params", buildParamsJson(USAGE_API))
            }))
        }
        if (!response.status.isSuccess()) return null
        return response.bodyAsText()
    }

    /**
     * sec_token resolution order (cheapest first):
     * 1. a `sec_token=...` value already inside the pasted cookie;
     * 2. the user-info JSON the console serves at /tool/user/info.json.
     * A login page instead of JSON means the session is dead — [null].
     */
    private suspend fun resolveSecToken(cookie: String): String? {
        cookie.substringAfter("sec_token=", "").substringBefore(";").takeIf { it.isNotBlank() }?.let { return it }
        return try {
            val response: HttpResponse = client.get(USER_INFO_URL) {
                header(HttpHeaders.Cookie, cookie)
            }
            if (!response.status.isSuccess()) return null
            val text = response.bodyAsText()
            if (text.isBlank() || text.trimStart().startsWith("<")) return null // login page
            val element = SharedHttpClient.json.parseToJsonElement(text)
            (element as? JsonObject)?.let { obj ->
                listOf("sec_token", "secToken", "token")
                    .firstNotNullOfOrNull { key -> (obj[key] as? JsonPrimitive)?.content }
                    // some shapes nest one level deep
                    ?: (obj["data"] as? JsonObject)?.let { data ->
                        listOf("sec_token", "secToken", "token")
                            .firstNotNullOfOrNull { key -> (data[key] as? JsonPrimitive)?.content }
                    }
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun sessionExpiredReport(why: String): ProviderReport = ProviderReport(
        providerId = providerId,
        displayName = displayName,
        type = providerType,
        available = false,
        rawDisplay = why,
    )

    companion object {
        internal const val USAGE_GATEWAY = "https://cs-data.qwencloud.com/data/api.json"
        internal const val USER_INFO_URL = "https://home.qwencloud.com/tool/user/info.json"
        internal const val USAGE_API = "zeldaHttp.apikeyMgr./tokenplan/personal/api/v2/usage"

        internal fun buildParamsJson(api: String): String =
            """{"Api":"$api","V":"1.0","Data":{"commodityCode":"sfm_tokenplansolo_public_intl","cornerstoneParam":{"console":"ONE_CONSOLE","consoleSite":"QWENCLOUD","domain":"home.qwencloud.com","productCode":"p_efm","protocol":"V2","xsp_lang":"en-US"}}}"""

        /**
         * Parses the console gateway's response into a WINDOW_CREDIT
         * report. The envelope nests JSON inside JSON strings, so parsing
         * walks and expands string-encoded objects. Windows read by the
         * ratio fields the console actually sends — monthly first (the
         * current Individual Plan shape), then the older rolling pair
         * (5h/weekly) for accounts still on it. Ratios are 0..1.
         */
        internal fun parseUsageResponse(
            body: String,
            nowMs: Long,
            providerId: String,
            displayName: String,
        ): ProviderReport? {
            return try {
                val root = SharedHttpClient.json.parseToJsonElement(body).jsonObject
                if (looksLikeAuthFailure(root)) return null
                val usage = findUsageObject(root) ?: return null

                val windows = buildList {
                    monthlyWindow(usage, nowMs)?.let { add(it) }
                    ratioWindow(usage, "per5HourPercentage", "per5HourResetTime", "5h window", 5.0, nowMs)?.let { add(it) }
                    ratioWindow(usage, "per1WeekPercentage", "per1WeekResetTime", "7d window", 7.0 * 24.0, nowMs)?.let { add(it) }
                }
                if (windows.isEmpty()) return null

                // Headline: the window closest to empty (the one that
                // gates work first), same rule as the engine's swap logic.
                val limiting = windows.filter { it.remainingPct != null }
                    .minByOrNull { it.remainingPct!! } ?: windows.first()
                ProviderReport(
                    providerId = providerId,
                    displayName = displayName,
                    type = ProviderType.WINDOW_CREDIT,
                    remainingPct = limiting.remainingPct,
                    resetsAt = limiting.resetsAt,
                    windowHours = limiting.windowHours,
                    available = true,
                    windows = windows,
                    limitingWindow = if (windows.size > 1) limiting.name else null,
                    rawDisplay = "",
                )
            } catch (_: Exception) {
                null
            }
        }

        private fun looksLikeAuthFailure(root: JsonObject): Boolean {
            // Console frames say success:false / successResponse:false, or
            // carry sign-in wording, when the session is dead.
            val success = (root["success"] as? JsonPrimitive)?.booleanOrNull
                ?: (root["successResponse"] as? JsonPrimitive)?.booleanOrNull
            if (success == false) return true
            val ret = (root["Ret"] as? JsonPrimitive)?.content ?: (root["ret"] as? JsonPrimitive)?.content
            if (ret != null && ret != "0" && ret.lowercase() != "success") return true
            return false
        }

        /** Walks the envelope (expanding string-encoded JSON) for the usage object. */
        private fun findUsageObject(root: JsonObject): JsonObject? {
            val expanded = expand(root)
            return findObjectWithKey(expanded, "per5HourPercentage")
                ?: findObjectWithKey(expanded, "per1WeekPercentage")
                ?: findObjectWithKey(expanded, "per1MonthPercentage")
                ?: findObjectWithKey(expanded, "monthlyQuota")
                ?: findObjectWithKey(expanded, "usedPct")
        }

        private fun expand(element: JsonElement): JsonElement {
            return when (element) {
                is JsonObject -> JsonObject(element.entries.associate { (k, v) -> k to expand(v) })
                is JsonArray -> JsonArray(element.map { expand(it) })
                is JsonPrimitive -> {
                    val content = element.content
                    val trimmed = content.trim()
                    if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
                        runCatching { SharedHttpClient.json.parseToJsonElement(trimmed) }.getOrNull()
                            ?.let { expand(it) } ?: element
                    } else {
                        element
                    }
                }
            }
        }

        private fun findObjectWithKey(element: JsonElement, key: String): JsonObject? {
            when (element) {
                is JsonObject -> {
                    if (element.containsKey(key)) return element
                    for (v in element.values) {
                        findObjectWithKey(v, key)?.let { return it }
                    }
                }
                is JsonArray -> for (v in element) {
                    findObjectWithKey(v, key)?.let { return it }
                }
                is JsonPrimitive -> {}
            }
            return null
        }

        /**
         * Monthly window. Two console dialects, disambiguated by field:
         * - `usedPct` (0..100 used) in the token-plan summary shape;
         * - `per1MonthPercentage` (0..1 REMAINING ratio) — same semantics
         *   as the other `per*` ratio fields.
         */
        private fun monthlyWindow(usage: JsonObject, nowMs: Long): ReportWindow? {
            val remaining = numberOrNull(usage, "per1MonthPercentage")
                ?.takeIf { it in 0.0..1.0 }?.let { (it * 100.0).roundToInt() }
                ?: numberOrNull(usage, "usedPct")?.let {
                    // Negative remaining = quota overrun / arrears — dropping
                    // the window is the honest render; clamping to 0 would
                    // fake an empty-tank gauge the console did not send.
                    if (it > 100.0) return null
                    (100.0 - it).roundToInt().coerceIn(0, 100)
                }
                ?: return null
            val resetMs = resetEpochMs(usage, "per1MonthResetTime")
                ?: resetEpochMs(usage, "resetDate")
                ?: resetEpochMs(usage, "NextCycleFlushTime")
            return ReportWindow(
                name = "Monthly credits",
                remainingPct = remaining,
                resetsAt = resetMs?.takeIf { it > nowMs },
                windowHours = 30.0 * 24.0,
            )
        }

        /** Rolling ratio window: field is a 0..1 ratio; reset is epoch ms. */
        private fun ratioWindow(
            usage: JsonObject,
            pctField: String,
            resetField: String,
            name: String,
            hours: Double,
            nowMs: Long,
        ): ReportWindow? {
            val ratio = numberOrNull(usage, pctField) ?: return null
            if (ratio < 0.0 || ratio > 1.0) return null // not a ratio — refuse to guess
            val remaining = (ratio * 100.0).roundToInt().coerceIn(0, 100)
            val resetMs = resetEpochMs(usage, resetField)
            return ReportWindow(
                name = name,
                remainingPct = remaining,
                resetsAt = resetMs?.takeIf { it > nowMs },
                windowHours = hours,
            )
        }

        private fun numberOrNull(obj: JsonObject, key: String): Double? {
            val v = obj[key] ?: return null
            return when (v) {
                is JsonPrimitive -> v.doubleOrNull ?: v.content.toDoubleOrNull()
                is JsonObject -> (v["value"] as? JsonPrimitive)?.doubleOrNull
                    ?: (v["value"] as? JsonPrimitive)?.content?.toDoubleOrNull()
                else -> null
            }
        }

        private fun resetEpochMs(obj: JsonObject, key: String): Long? {
            val v = obj[key] ?: return null
            return when (v) {
                is JsonPrimitive -> {
                    val content = v.content
                    content.toLongOrNull()?.takeIf { it > 10_000_000_000L } // epoch ms, not seconds
                        ?: runCatching { java.time.Instant.parse(content).toEpochMilli() }.getOrNull()
                }
                else -> null
            }
        }
    }
}
