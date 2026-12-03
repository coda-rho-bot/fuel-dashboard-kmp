package com.angussoftware.fueldashboard.network

import com.angussoftware.fueldashboard.model.LettaBillingResponse
import com.angussoftware.fueldashboard.model.LettaQuotaDetail
import com.angussoftware.fueldashboard.model.LettaQuotaResponse
import com.angussoftware.fueldashboard.model.LettaTierInfo
import com.angussoftware.fueldashboard.model.ProviderAdapter
import com.angussoftware.fueldashboard.model.ProviderReport
import com.angussoftware.fueldashboard.model.ProviderType
import com.angussoftware.fueldashboard.model.ReportWindow
import io.ktor.client.*
import io.ktor.client.call.*
import io.ktor.client.plugins.contentnegotiation.*
import io.ktor.client.request.*
import io.ktor.http.*
import io.ktor.serialization.kotlinx.json.*
import kotlinx.serialization.json.Json

/**
 * Polls the Letta Cloud quota and billing APIs.
 *
 * Two endpoints are queried:
 *
 * 1. **Quota endpoint**: `GET /v1/organizations/self/quotas`
 *    Returns categorical bucket values for `lettaTier`:
 *    - `bucket`: empty, low, medium, high, full
 *    - `dailyBucket`: same categorical scale for daily window
 *    - `quotaWindowEnd` / `dailyQuotaWindowEnd`: ISO timestamps for window resets
 *
 * 2. **Billing endpoint**: `GET /v1/organizations/self/billing-info`
 *    Returns exact usage percentages via `quotaDetails[]`:
 *    - Entry with `tier == "letta-tier"` has `percentUsed` (0-100)
 *    - When available, exact data overrides categorical buckets
 *
 * Auth: `Authorization: Bearer <api-key>`
 *
 * Bucket-to-percentage mapping (per Letta support, confirmed by Ezra):
 *   empty=0%, low=25%, medium=50%, high=75%, full=100%
 *
 * Per the orchestrator's provider-monitor.ts, only `lettaTier` is parsed —
 * basic/standard/premium tiers have zero limits on Pro plan.
 */
class LettaCloudProviderAdapter(
    override val providerId: String,
    private val apiKey: String,
    private val baseUrl: String = "https://api.letta.com",
    customDisplayName: String? = null,
) : ProviderAdapter {

    override val displayName: String = customDisplayName ?: "Letta Cloud"
    override val providerType: ProviderType = ProviderType.SPEND_BUDGET

    private val json = SharedHttpClient.json
    private val client = SharedHttpClient.client

    companion object {
        private const val QUOTA_PATH = "/v1/organizations/self/quotas"
        private const val BILLING_PATH = "/v1/organizations/self/billing-info"
        private const val SHORT_WINDOW_HOURS = 4.0
        private const val DAILY_WINDOW_HOURS = 24.0

    }

    override suspend fun poll(): ProviderReport {
        // 1. Query quota endpoint for categorical buckets + window ends
        val quotaResponse: LettaQuotaResponse = try {
            client.get("$baseUrl$QUOTA_PATH") {
                header(HttpHeaders.Authorization, "Bearer $apiKey")
            }.body()
        } catch (e: Exception) {
            throw RuntimeException("Letta Cloud quota API error: ${e.message}", e)
        }

        // 2. Query billing endpoint for exact percentages + credit numbers
        val billing = fetchExactUsage()

        // 3. Build report from quota data, using exact percentage when available
        return buildReport(quotaResponse, billing)
    }

    /**
     * Queries the billing-info endpoint for exact quota usage and credit numbers.
     * Returns null if billing data is unavailable or the letta-tier entry isn't found.
     *
     * Ported from orchestrator's `fetchBillingInfo()` + `parseLetta()` billing logic.
     */
    private suspend fun fetchExactUsage(): BillingData? {
        return try {
            val billingResponse: LettaBillingResponse =
                client.get("$baseUrl$BILLING_PATH") {
                    header(HttpHeaders.Authorization, "Bearer $apiKey")
                }.body()

            val detail = billingResponse.quotaDetails
                ?.firstOrNull { it.tier == "letta-tier" }

            BillingData(
                percentUsed = detail?.percentUsed,
                used = detail?.used,
                limit = detail?.limit,
                totalCredits = billingResponse.totalCredits,
                isLow = detail?.isLow,
                billingPeriodEnd = billingResponse.billingPeriodEnd,
                recurrentCredits = billingResponse.recurrentCredits,
            )
        } catch (e: Exception) {
            null
        }
    }

    internal data class BillingData(
        val percentUsed: Double?,
        val used: Int?,
        val limit: Int?,
        val totalCredits: Int?,
        val isLow: Boolean?,
        val billingPeriodEnd: String?,
        val recurrentCredits: Int? = null,
    ) {
        /**
         * Remaining fraction (0.0-1.0) of the monthly credit pool, per the
         * Dec 2026 credit model. Units are millidollars:
         * recurrentCredits = allowance pool this period, totalCredits =
         * purchased/pay-as-you-go balance (negative = overspend). UI
         * cross-check (Dec 2): recurrent 14512 + total -19 = 14493 = the
         * dashboard's "Total remaining $14.493".
         */
        val creditPoolRemainingPct: Double?
            get() {
                val pool = recurrentCredits ?: return null
                if (pool <= 0) return null
                return (((totalCredits ?: 0) + pool).toDouble() / pool)
                    .coerceIn(0.0, 1.0)
            }
    }

    /**
     * Builds the ProviderReport from quota + billing data.
     *
     * Logic ported from orchestrator's `parseLetta()`:
     * - When exact percentage is available, it overrides categorical buckets for both windows
     * - Only lettaTier is parsed (basic/standard/premium have zero limits on Pro)
     * - Available = true even when exhausted (pay-as-you-go credits or BYOK may still serve)
     */
    internal fun buildReport(
        quotaResponse: LettaQuotaResponse,
        billing: BillingData?,
    ): ProviderReport {
        val lettaTier: LettaTierInfo? = quotaResponse.lettaTier

        // Parse ISO timestamps to epoch millis
        val windowEnd = quotaResponse.quotaWindowEnd?.let { parseIsoToEpochMs(it) }
        val dailyWindowEnd = quotaResponse.dailyQuotaWindowEnd?.let { parseIsoToEpochMs(it) }

        val windows = mutableListOf<ReportWindow>()

        // Dec 2 2026, Harry: Letta renders as a CREDIT BALANCE only —
        // no gauges, no percentages. The monthly grant size is not exposed
        // by the API, so "percent of max" is uncomputable and misleading
        // (recurrentCredits is the remaining allowance, not the grant).
        // Prepaid-credit-pool pattern, same as DeepSeek.
        val poolRemainingDollars = billing?.let { b ->
            b.recurrentCredits?.let { pool -> (pool + (b.totalCredits ?: 0)).toDouble() / 1000.0 }
        }
        // No gauges, no windows, no percentages — balance card only.
        // Bucket data is intentionally ignored: since the Dec 2026 API
        // change it reports "empty" regardless of actual credit state.
        val remainingMilli = billing?.let { b ->
            b.recurrentCredits?.let { (it + (b.totalCredits ?: 0)).coerceAtLeast(0) }
        }
        val creditsResetAt = billing?.billingPeriodEnd?.let { parseIsoToEpochMs(it) }

        val rawDisplay = buildString {
            append("lettaTier:")
            append(lettaTier?.bucket ?: "?")
            append("/")
            append(lettaTier?.dailyBucket ?: "?")
            if (remainingMilli != null) {
                append(" remaining:$${"%.2f".format(remainingMilli / 1000.0)}")
                append(" renews:")
                append(billing?.billingPeriodEnd ?: "?")
            }
        }

        return ProviderReport(
            providerId = providerId,
            displayName = displayName,
            type = providerType,
            remainingPct = null,
            resetsAt = creditsResetAt,
            windowHours = 0.0,
            available = true,
            windows = emptyList(),
            rawDisplay = rawDisplay,
            isPrepaidCreditPool = true,
            usedDollars = null,
            limitDollars = remainingMilli?.let { it / 1000.0 },
            creditsResetAt = creditsResetAt,
        )
    }

    /**
     * Parses an ISO-8601 timestamp to epoch milliseconds.
     * Returns null for unparseable values.
     *
     * Uses kotlinx-datetime's Instant parser for KMP compatibility.
     */
    private fun parseIsoToEpochMs(iso: String): Long? = try {
        kotlinx.datetime.Instant.parse(iso).toEpochMilliseconds()
    } catch (e: Exception) {
        null
    }

    override fun close() = Unit
}
