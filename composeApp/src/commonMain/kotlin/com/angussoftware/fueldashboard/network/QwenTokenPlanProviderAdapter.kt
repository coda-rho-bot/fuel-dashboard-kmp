package com.angussoftware.fueldashboard.network

import com.angussoftware.fueldashboard.model.ProviderAdapter
import com.angussoftware.fueldashboard.model.ProviderReport
import com.angussoftware.fueldashboard.model.ProviderType
import com.angussoftware.fueldashboard.model.ReportWindow
import com.angussoftware.fueldashboard.util.epochMillis
import kotlinx.serialization.json.JsonArray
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
 * - poll: `qwencloud subscription status --format json`, parse the
 *   `individual` branch (tiers[].usedPct/remainingPct/resetAt,
 *   monthlyCredits, period.end). Chosen over `usage summary` because the
 *   subscription endpoint carries the live credit figures even when the
 *   usage-side token_plan branch reports subscribed:false (observed on
 *   a fresh Standard plan, Dec 2026).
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
) : ProviderAdapter,
    com.angussoftware.fueldashboard.model.Reauthorizable {

    override val displayName: String
        get() = customDisplayName?.takeIf { it.isNotBlank() } ?: "Qwen Token Plan"

    override val providerType: ProviderType = ProviderType.WINDOW_CREDIT

    override suspend fun poll(): ProviderReport {
        // Session awareness: one cheap `auth status`. When the sign-in is
        // about to lapse the gauge is still read (the token is valid) and
        // the tile offers the re-authorize button beside it — the gauge
        // never goes dark early. When it has lapsed, the poll fails and the
        // status replaces the reading. The app never opens a browser by
        // itself — see reauthorize().
        val notice = qwenSessionStatus()
        // Lapsed: the usage read is certain to fail (the token is gone),
        // so it is not attempted — on a resident dashboard that would be
        // thousands of guaranteed-failure forks a day per lapsed install.
        // The cheap `auth status` above still runs each tick, which is how
        // an external `qwencloud login` is noticed.
        if (notice?.lapsed == true) return unavailable(notice.status).withSessionStatus(notice.status)
        val reading = try {
            val stdout = runQwenUsageSummary()
            parseUsageSummary(stdout, nowMs = epochMillis(), providerId = providerId, displayName = displayName)
                ?: unavailable("no individual Token Plan on this account")
        } catch (e: QwenCliUnavailable) {
            unavailable(e.message ?: "qwencloud CLI not installed")
        } catch (e: QwenCliAuth) {
            unavailable(e.message ?: "not logged in — run: qwencloud login")
        } catch (e: Exception) {
            unavailable("error: ${(e.message ?: "poll failed").take(80)}")
        }
        return reading.withSessionStatus(notice?.status)
    }

    /**
     * Runs the device-flow login the user asked for (browser included —
     * that is the point of the click). Null on success; failure text otherwise.
     */
    override suspend fun reauthorize(): String? = reauthorizeQwenSession()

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
         * Parses the CLI's `subscription status --format json` stdout into
         * a WINDOW_CREDIT report from the `individual` branch. Shape (CLI
         * 1.7.0, verified live): { individual: { status, name, period: {
         * end }, tiers: [ { tier, windowType, usedPct, remainingPct,
         * resetAt } ], monthlyCredits: { usedPct, remainingPct, resetTime }
         * } }. Returns null when no individual token plan is subscribed.
         */
        internal fun parseUsageSummary(
            stdout: String,
            nowMs: Long,
            providerId: String,
            displayName: String,
        ): ProviderReport? {
            return try {
                val root = SharedHttpClient.json.parseToJsonElement(stdout).jsonObject
                val individual = root["individual"]?.let { it as? JsonObject } ?: return null
                val status = (individual["status"] as? JsonPrimitive)?.content
                if (status != null && status != "active") return null

                val tier = (individual["tiers"] as? JsonArray)
                    ?.firstOrNull()?.let { it as? JsonObject }
                val monthly = individual["monthlyCredits"]?.let { it as? JsonObject }

                val usedPct = numberFrom(tier, "usedPct")
                    ?: numberFrom(monthly, "usedPct")
                val resetIso = stringFrom(tier, "resetAt")
                    ?: stringFrom(monthly, "resetTime")
                    ?: (individual["period"] as? JsonObject)?.let { stringFrom(it, "end") }
                val resetMs = isoToEpochMs(resetIso)
                val planName = stringFrom(individual, "name")

                // remainingPct is the service's own figure when present;
                // else derive from usedPct. Both 0..100.
                val remainingPct: Int? = numberFrom(tier, "remainingPct")?.let {
                    if (it < 0 || it > 100) null else it.roundToInt()
                } ?: usedPct?.let {
                    if (it < 0 || it > 100) null else (100.0 - it).roundToInt()
                }
                if (remainingPct == null) {
                    return unavailableReport(providerId, displayName, "no credit figures in subscription data")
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
                    rawDisplay = planName?.let { "$it plan" } ?: "",
                )
            } catch (_: Exception) {
                null
            }
        }

        private fun numberFrom(obj: JsonObject?, key: String): Double? {
            val v = obj?.get(key) ?: return null
            return (v as? JsonPrimitive)?.doubleOrNull ?: (v as? JsonPrimitive)?.content?.toDoubleOrNull()
        }

        private fun stringFrom(obj: JsonObject?, key: String): String? =
            (obj?.get(key) as? JsonPrimitive)?.content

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

/**
 * Folds the session status into one reading.
 *
 * - healthy (null): the reading unchanged.
 * - status set, reading live (the sign-in expires soon): keep the gauge,
 *   mark re-auth so the tile offers the button beside it, and append the
 *   status to the raw line.
 * - status set, reading unavailable (the sign-in lapsed): the session
 *   status is the more precise reason — it replaces the reading's.
 */
internal fun ProviderReport.withSessionStatus(status: String?): ProviderReport {
    if (status == null) return this
    return if (available) {
        copy(
            reauthRequired = true,
            rawDisplay = if (rawDisplay.isBlank()) status else "$rawDisplay · $status",
        )
    } else {
        copy(reauthRequired = true, rawDisplay = status)
    }
}
