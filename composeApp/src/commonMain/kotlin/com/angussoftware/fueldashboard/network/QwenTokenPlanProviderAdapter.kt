package com.angussoftware.fueldashboard.network

import com.angussoftware.fueldashboard.model.ProviderAdapter
import com.angussoftware.fueldashboard.model.ProviderReport
import com.angussoftware.fueldashboard.model.ProviderType
import com.angussoftware.fueldashboard.model.ReportWindow
import com.angussoftware.fueldashboard.util.epochMillis
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlin.math.roundToInt

/**
 * QwenCloud **Token Plan** gauge, backed by the official
 * `@qwencloud/qwencloud-cli`.
 *
 * Why a dedicated kind: the Token Plan inference endpoint accepts the
 * `sk-sp-` API key for model calls but exposes no usage/quota route to
 * that key — the credits, reset times and plan status live behind the
 * QwenCloud account session. The official CLI owns that session
 * end-to-end (one-time `qwencloud login` device-flow, credentials stored
 * at `~/.qwencloud/credentials` with automatic refresh), so shelling out
 * to it gives the dashboard a zero-touch gauge after that single login:
 *
 * - setup: `qwencloud login --init-only`, approve in the browser,
 *   `qwencloud login --complete` — once, ever;
 * - poll: `qwencloud usage summary --format json --period month`, parse
 *   the `token_plan` branch.
 *
 * What it reports (WINDOW_CREDIT): monthly plan credits —
 * `remainingCredits`/`totalCredits` as remaining %, `resetDate` as the
 * reset, `usedPct` as fallback. The raw carry line shows credits left.
 *
 * Failure honesty: not-logged-in, CLI-missing and expired credentials
 * each render the tile unavailable with the exact next step, never a
 * fabricated zero. Desktop only (the CLI lives on the desktop).
 */
class QwenTokenPlanProviderAdapter(
    override val providerId: String,
    private val customDisplayName: String? = null,
) : ProviderAdapter {

    override val displayName: String
        get() = customDisplayName?.takeIf { it.isNotBlank() } ?: "Qwen Token Plan"

    override val providerType: ProviderType = ProviderType.WINDOW_CREDIT

    override suspend fun poll(): ProviderReport {
        return try {
            val stdout = runQwenUsageSummary()
            parseUsageSummary(stdout, nowMs = epochMillis(), providerId = providerId, displayName = displayName)
                ?: unavailable("no Token Plan on this account")
        } catch (e: QwenCliUnavailable) {
            unavailable(e.message ?: "qwencloud CLI not installed")
        } catch (e: QwenCliAuth) {
            unavailable(e.message ?: "not logged in — run: qwencloud login")
        } catch (e: Exception) {
            unavailable("error: ${(e.message ?: "poll failed").take(80)}")
        }
    }

    override fun close() = Unit

    private fun unavailable(why: String): ProviderReport = ProviderReport(
        providerId = providerId,
        displayName = displayName,
        type = providerType,
        available = false,
        rawDisplay = why,
    )

    companion object {

        /**
         * Parses the CLI's `usage summary --format json` stdout into a
         * WINDOW_CREDIT report from the `token_plan` branch. The shape is
         * the official `UsageSummaryResponse`: { token_plan: {
         * subscribed, totalCredits, remainingCredits, usedPct, resetDate }
         * }. Returns null when no token plan is subscribed.
         */
        internal fun parseUsageSummary(
            stdout: String,
            nowMs: Long,
            providerId: String,
            displayName: String,
        ): ProviderReport? {
            return try {
                val root = SharedHttpClient.json.parseToJsonElement(stdout).jsonObject
                val tokenPlan = root["token_plan"]?.let { it as? JsonObject } ?: return null
                val subscribed = (tokenPlan["subscribed"] as? JsonPrimitive)?.let {
                    it.content == "true" || it.content == "1"
                } ?: true
                if (!subscribed) return null

                val total = (tokenPlan["totalCredits"] as? JsonPrimitive)?.doubleOrNull
                val remaining = (tokenPlan["remainingCredits"] as? JsonPrimitive)?.doubleOrNull
                val usedPct = (tokenPlan["usedPct"] as? JsonPrimitive)?.doubleOrNull
                val resetMs = isoToEpochMs((tokenPlan["resetDate"] as? JsonPrimitive)?.content)

                // Primary: credit counts. Fallback: usedPct alone.
                val remainingPct: Int? = when {
                    total != null && remaining != null && total > 0 ->
                        (remaining / total * 100.0).roundToInt().coerceIn(0, 100)
                    usedPct != null && usedPct >= 0 && usedPct <= 100 ->
                        (100.0 - usedPct).roundToInt()
                    else -> null
                }
                if (remainingPct == null) return unavailableReport(providerId, displayName, "no credit figures in usage data")

                val raw = buildString {
                    if (remaining != null && total != null && total > 0) {
                        append("${remaining.roundToInt()}/${total.roundToInt()} credits")
                    }
                }
                ProviderReport(
                    providerId = providerId,
                    displayName = displayName,
                    type = ProviderType.WINDOW_CREDIT,
                    remainingPct = remainingPct,
                    resetsAt = resetMs?.takeIf { it > nowMs },
                    windowHours = 30.0 * 24.0,
                    available = true,
                    windows = listOf(
                        ReportWindow(
                            name = "Monthly credits",
                            remainingPct = remainingPct,
                            resetsAt = resetMs?.takeIf { it > nowMs },
                            windowHours = 30.0 * 24.0,
                        ),
                    ),
                    rawDisplay = raw,
                )
            } catch (_: Exception) {
                null
            }
        }

        private fun unavailableReport(providerId: String, displayName: String, why: String) =
            ProviderReport(
                providerId = providerId,
                displayName = displayName,
                type = ProviderType.WINDOW_CREDIT,
                available = false,
                rawDisplay = why,
            )

        private fun isoToEpochMs(iso: String?): Long? {
            if (iso.isNullOrBlank()) return null
            return runCatching {
                java.time.Instant.parse(if (iso.endsWith("Z") || iso.contains("+")) iso else "${iso}Z").toEpochMilli()
            }.getOrNull()
        }
    }
}

/** CLI missing or not runnable on this machine. */
class QwenCliUnavailable(message: String) : Exception(message)

/** Credentials absent/expired — the fix is a login, not a config change. */
class QwenCliAuth(message: String) : Exception(message)

/**
 * Runs `qwencloud usage summary --format json --period month` and returns
 * its stdout. Desktop implementation shells out; mobile throws
 * [QwenCliUnavailable] (desktop-only provider kind).
 */
internal expect suspend fun runQwenUsageSummary(): String
