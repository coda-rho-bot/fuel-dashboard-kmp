package com.angussoftware.fueldashboard.network

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class QwenTokenPlanProviderTest {

    private val now = 1_797_000_000_000L // 2026-12-11T14:40Z

    // Live-observed shape (Harry's account, CLI 1.7.0, Dec 2026) — abridged.
    private val liveShape = """
        {"individual":{"edition":"individual","commodityCode":"sfm_tokenplansolo_public_intl",
        "status":"active","type":"token_plan_individual_standard","name":"Standard",
        "period":{"start":"2026-12-01T00:15:53.000Z","end":"2027-12-01T16:00:00.000Z","remainingDays":364},
        "tiers":[{"tier":"standard","windowType":"monthly","usedPct":0,"remainingPct":100,
        "resetAt":"2027-01-01T00:15:53.000Z"}],
        "monthlyCredits":{"usedPct":0,"resetTime":"2027-01-01T00:15:53.000Z","remainingPct":100}},
        "team":{"status":"not_subscribed"},"isGray":true,"plan":"Token Plan"}
    """.trimIndent()

    @Test
    fun parsesLiveSubscriptionShape() {
        val report = QwenTokenPlanProviderAdapter.parseUsageSummary(liveShape, now, "p1", "Qwen Token Plan")
        assertNotNull(report)
        assertTrue(report.available)
        assertEquals(100, report.remainingPct)
        assertEquals(1_798_762_553_000L, report.resetsAt) // 2027-01-01T00:15:53Z
        assertEquals("Standard plan", report.rawDisplay)
        assertEquals(1, report.windows.size)
        assertEquals("Monthly credits", report.windows[0].name)
    }

    @Test
    fun partialUsageDerivesFromUsedPct() {
        // tiers[] present but no remainingPct — derive 100 - usedPct.
        val body = """{"individual":{"status":"active","name":"Standard",
        "tiers":[{"tier":"standard","usedPct":30.5,"resetAt":"2027-01-01T00:15:53Z"}]}}"""
        val report = QwenTokenPlanProviderAdapter.parseUsageSummary(body, now, "p1", "x")
        assertNotNull(report)
        assertEquals(70, report.remainingPct) // 69.5 → banker's? roundToInt: 70 or 69 — 69.5 rounds to 70 in Kotlin
    }

    @Test
    fun monthlyCreditsFallbackWhenTiersAbsent() {
        val body = """{"individual":{"status":"active","monthlyCredits":{"usedPct":12.0,"remainingPct":88.0,"resetTime":"2027-01-01T00:15:53.000Z"}}}"""
        val report = QwenTokenPlanProviderAdapter.parseUsageSummary(body, now, "p1", "x")
        assertNotNull(report)
        assertEquals(88, report.remainingPct)
    }

    @Test
    fun periodEndUsedWhenNoTierReset() {
        val body = """{"individual":{"status":"active","period":{"end":"2027-12-01T16:00:00.000Z"},"monthlyCredits":{"usedPct":5.0}}}"""
        val report = QwenTokenPlanProviderAdapter.parseUsageSummary(body, now, "p1", "x")
        assertNotNull(report)
        assertEquals(95, report.remainingPct)
        assertEquals(1_827_676_800_000L, report.resetsAt)
    }

    @Test
    fun notActiveStatusReturnsNull() {
        val body = """{"individual":{"status":"expired"},"tiers":[{"usedPct":0,"remainingPct":100}]}"""
        assertNull(QwenTokenPlanProviderAdapter.parseUsageSummary(body, now, "p1", "x"))
    }

    @Test
    fun missingIndividualBranchReturnsNull() {
        val body = """{"team":{"status":"not_subscribed"},"plan":"Token Plan"}"""
        assertNull(QwenTokenPlanProviderAdapter.parseUsageSummary(body, now, "p1", "x"))
    }

    @Test
    fun noFiguresAtAllIsUnavailableNotZero() {
        val body = """{"individual":{"status":"active","name":"Standard"}}"""
        val report = QwenTokenPlanProviderAdapter.parseUsageSummary(body, now, "p1", "x")
        assertNotNull(report)
        assertEquals(false, report.available)
    }

    @Test
    fun outOfRangePercentagesRefusedNotClamped() {
        // remainingPct 150 or usedPct 200 — refuse the gauge (unavailable),
        // never clamp into a fabricated number. The plan is still subscribed,
        // so this is an unavailable report, not a null (no-plan) one.
        val a = """{"individual":{"status":"active","tiers":[{"remainingPct":150.0}]}}"""
        val ra = QwenTokenPlanProviderAdapter.parseUsageSummary(a, now, "p1", "x")
        assertNotNull(ra)
        assertEquals(false, ra.available)
        assertEquals(null, ra.remainingPct)
        val b = """{"individual":{"status":"active","tiers":[{"usedPct":200.0}]}}"""
        val rb = QwenTokenPlanProviderAdapter.parseUsageSummary(b, now, "p1", "x")
        assertNotNull(rb)
        assertEquals(false, rb.available)
        assertEquals(null, rb.remainingPct)
    }

    @Test
    fun pastResetIsDropped() {
        val body = """{"individual":{"status":"active","tiers":[{"usedPct":5.0,"resetAt":"2020-01-01T00:00:00Z"}]}}"""
        val report = QwenTokenPlanProviderAdapter.parseUsageSummary(body, now, "p1", "x")
        assertNotNull(report)
        assertEquals(95, report.remainingPct)
        assertNull(report.resetsAt)
    }

    @Test
    fun garbageStdinReturnsNull() {
        assertNull(QwenTokenPlanProviderAdapter.parseUsageSummary("not json", now, "p1", "x"))
    }
}
