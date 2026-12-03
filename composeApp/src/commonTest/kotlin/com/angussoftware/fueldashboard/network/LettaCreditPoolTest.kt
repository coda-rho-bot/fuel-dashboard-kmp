package com.angussoftware.fueldashboard.network

import com.angussoftware.fueldashboard.model.LettaQuotaResponse
import com.angussoftware.fueldashboard.model.LettaTierInfo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Dec 2026 Letta credit model + Harry's rendering ruling (Dec 2):
 * the API moved to a millidollar credit pool (recurrentCredits =
 * remaining monthly allowance, totalCredits = purchased balance);
 * the grant size is NOT exposed, so percent-of-max gauges are
 * uncomputable — Letta renders as a pure credit BALANCE (prepaid
 * pool, DeepSeek pattern): dollars remaining + renewal date, no
 * gauges, no percentages. Buckets report "empty" regardless of
 * state since the API change and are ignored entirely.
 *
 * Live-observed fixture (Harry's account, Dec 2 2026): recurrentCredits
 * 14512, totalCredits -19, dashboard UI "Total remaining $14.493".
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
    fun balanceIsDollarsFromMillidollarPool() {
        // (14512 + -19) / 1000 = $14.493 — matches the dashboard UI exactly
        val report = adapter().buildReport(
            quotaResponse(),
            billing(totalCredits = -19, recurrentCredits = 14512),
        )
        assertEquals(14.493, report.limitDollars!!, 0.0001)
    }

    @Test
    fun noGaugesNoPercentages() {
        // Harry, Dec 2: "it should no longer have gauges"
        val report = adapter().buildReport(
            quotaResponse(),
            billing(totalCredits = -19, recurrentCredits = 14512),
        )
        assertNull(report.remainingPct)
        assertTrue(report.windows.isEmpty())
    }

    @Test
    fun overspendClampsToZeroDollarsNotNegative() {
        val report = adapter().buildReport(
            quotaResponse(),
            billing(totalCredits = -20000, recurrentCredits = 14512),
        )
        assertEquals(0.0, report.limitDollars!!, 0.0001)
    }

    @Test
    fun bucketsIgnoredRegardlessOfValue() {
        // "full" buckets must NOT resurrect a gauge or percent
        val report = adapter().buildReport(
            quotaResponse(bucket = "full", dailyBucket = "full"),
            billing(totalCredits = -19, recurrentCredits = 14512),
        )
        assertNull(report.remainingPct)
        assertTrue(report.windows.isEmpty())
        assertEquals(14.493, report.limitDollars!!, 0.0001)
    }

    @Test
    fun prepaidPoolFlagSetForBalanceCard() {
        val report = adapter().buildReport(
            quotaResponse(),
            billing(totalCredits = -19, recurrentCredits = 14512),
        )
        assertTrue(report.isPrepaidCreditPool)
        assertNull(report.usedDollars)
    }

    @Test
    fun renewalDateFromBillingPeriodEnd() {
        val report = adapter().buildReport(
            quotaResponse(),
            billing(
                totalCredits = -19,
                recurrentCredits = 14512,
                billingPeriodEnd = "2027-01-01T14:23:33.000Z",
            ),
        )
        val expected = kotlinx.datetime.Instant.parse("2027-01-01T14:23:33.000Z").toEpochMilliseconds()
        assertEquals(expected, report.creditsResetAt)
    }

    @Test
    fun missingPoolDataDegradesGracefully() {
        // No recurrentCredits (API rollback / legacy) → no balance figure
        val report = adapter().buildReport(
            quotaResponse(),
            billing(totalCredits = -19, recurrentCredits = null),
        )
        assertNull(report.limitDollars)
        assertNull(report.remainingPct)
        assertTrue(report.windows.isEmpty())
    }

    @Test
    fun rawDisplayRendersDollarsAndRenewal() {
        val report = adapter().buildReport(
            quotaResponse(),
            billing(
                totalCredits = -19,
                recurrentCredits = 14512,
                billingPeriodEnd = "2027-01-01T14:23:33.000Z",
            ),
        )
        assertTrue(report.rawDisplay.contains("remaining:$14.49"))
        assertTrue(report.rawDisplay.contains("renews:2027-01-01"))
    }

    @Test
    fun wireFormatRoundTripGuardsFieldNames() {
        // UGLY-fence (Dec 2026 review): the pool model dies silently if
        // Letta ever normalizes the wire to snake_case. Pin the camelCase
        // contract against the live-observed JSON shape.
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
}
