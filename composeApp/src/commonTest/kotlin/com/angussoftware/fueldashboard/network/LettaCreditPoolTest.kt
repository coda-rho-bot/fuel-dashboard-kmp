package com.angussoftware.fueldashboard.network

import com.angussoftware.fueldashboard.model.LettaQuotaResponse
import com.angussoftware.fueldashboard.model.LettaTierInfo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Dec 2026 Letta credit-model change: billing-info lost quotaDetails[] and
 * gained flat credit fields (millidollar units). Buckets now report
 * "empty" regardless of actual credit state — the credit-pool model is
 * the exact source, buckets are last-resort fallback only.
 *
 * Live-observed fixture (Harry's account, Dec 2 2026): recurrentCredits
 * 14512, totalCredits -19, dashboard UI shows "Total remaining $14.493".
 */
class LettaCreditPoolTest {

    private fun adapter() = LettaCloudProviderAdapter("letta-test", "key")

    private fun quotaResponse(
        bucket: String = "empty",
        dailyBucket: String = "empty",
    ) = LettaQuotaResponse(
        lettaTier = LettaTierInfo(bucket = bucket, dailyBucket = dailyBucket),
        quotaWindowEnd = "2026-12-03T04:00:00.000Z",
        dailyQuotaWindowEnd = "2026-12-04T00:00:00.000Z",
    )

    @Test
    fun creditPoolModelComputesRemainingFromMillidollars() {
        val billing = billing(totalCredits = -19, recurrentCredits = 14512, billingPeriodEnd = "2027-01-01T14:23:33.000Z")
        // (14512 + -19) / 14512 = 0.99869... → roundToInt → 100% remaining
        val report = adapter().buildReport(quotaResponse(), billing)
        assertEquals(100, report.remainingPct)
    }

    @Test
    fun overspentPoolClampsToZeroNotNegative() {
        val billing = billing(totalCredits = -20000, recurrentCredits = 14512)
        val report = adapter().buildReport(quotaResponse(), billing)
        assertEquals(0, report.remainingPct)
    }

    @Test
    fun bucketsDistrustedWhenPoolDataExists() {
        // Dec 2026: buckets say "empty" while the pool is near-full.
        // The pool model must win — gauge shows ~99%, not 0%.
        val billing = billing(totalCredits = -19, recurrentCredits = 14512)
        val report = adapter().buildReport(quotaResponse(bucket = "empty"), billing)
        assertEquals(100, report.remainingPct)
        assertTrue(report.windows.isNotEmpty())
        // every window carries the pool-derived pct, not the bucket's 0
        report.windows.forEach { assertEquals(100, it.remainingPct) }
    }

    @Test
    fun bucketsStillUsedWhenNoPoolData() {
        // Legacy accounts (or API rollback): no recurrentCredits → bucket fallback
        val report = adapter().buildReport(
            quotaResponse(bucket = "high", dailyBucket = "high"),
            null,
        )
        assertEquals(75, report.remainingPct)
    }

    @Test
    fun billingPeriodEndBecomesResetAt() {
        val billing = billing(totalCredits = -19, recurrentCredits = 14512, billingPeriodEnd = "2027-01-01T14:23:33.000Z")
        val report = adapter().buildReport(quotaResponse(), billing)
        // 2027-01-01T14:23:33Z
        val expected = kotlinx.datetime.Instant.parse("2027-01-01T14:23:33.000Z").toEpochMilliseconds()
        assertEquals(expected, report.creditsResetAt)
    }

    private fun billing(
        totalCredits: Int,
        recurrentCredits: Int?,
        billingPeriodEnd: String? = null,
    ) = LettaCloudProviderAdapter.BillingData(
        percentUsed = null,
        used = null,
        limit = null,
        totalCredits = totalCredits,
        isLow = null,
        billingPeriodEnd = billingPeriodEnd,
        recurrentCredits = recurrentCredits,
    )

    @Test
    fun rawDisplayRendersDollars() {
        val billing = billing(totalCredits = -19, recurrentCredits = 14512)
        val report = adapter().buildReport(quotaResponse(), billing)
        assertTrue(report.rawDisplay.contains("remaining:$14.49 of $14.51"))
    }
}

    @Test
    fun wireFormatRoundTripGuardsFieldNames() {
        // UGLY-fence (Dec 2026 review): the pool model dies silently if
        // Letta ever normalizes the wire to snake_case — fields deserialize
        // to null, gauge falls to lying buckets. Pin the camelCase contract
        // against the live-observed JSON shape.
        val wire = """
            {"billingTier":"pro","isCancelled":false,"billingPeriodStart":"2026-12-01T14:23:33.000Z","billingPeriodEnd":"2027-01-01T14:23:33.000Z","activeAgentsCount":6,"quotaPeriodEndInMs":0,"totalCredits":-19,"recurrentCredits":14512,"cloudSandboxesDisabled":true,"sandboxCreditsRequired":true,"sandboxCreditsExhausted":false,"subscriptionStatus":"active"}
        """.trimIndent()
        val parsed = com.angussoftware.fueldashboard.network.SharedHttpClient.json
            .decodeFromString<com.angussoftware.fueldashboard.model.LettaBillingResponse>(wire)
        assertEquals(-19, parsed.totalCredits)
        assertEquals(14512, parsed.recurrentCredits)
        assertEquals(
            "2027-01-01T14:23:33.000Z",
            parsed.billingPeriodEnd,
        )
    }
