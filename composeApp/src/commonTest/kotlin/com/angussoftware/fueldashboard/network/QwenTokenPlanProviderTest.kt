package com.angussoftware.fueldashboard.network

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class QwenTokenPlanProviderTest {

    private val now = 1_797_000_000_000L // 2026-12-11T14:40Z

    // ── token_plan parsing (CLI `usage summary --format json` shape) ──
    @Test
    fun parsesCreditsCounts() {
        val body = """
            {"period":{"from":"2026-11-01","to":"2026-12-01"},
             "token_plan":{"subscribed":true,"planName":"Token Plan (Monthly)",
             "status":"valid","totalCredits":600,"remainingCredits":559.2,
             "usedPct":6.8,"resetDate":"2026-12-18T17:00:00Z"},
             "free_tier":[],"coding_plan":{"subscribed":false},
             "pay_as_you_go":{"models":[],"total":{"cost":0,"currency":"USD"}}}
        """.trimIndent()
        val report = QwenTokenPlanProviderAdapter.parseUsageSummary(body, now, "p1", "Qwen Token Plan")
        assertNotNull(report)
        assertTrue(report.available)
        assertEquals(93, report.remainingPct)
        assertEquals(1_797_613_200_000L, report.resetsAt)
        assertEquals("559/600 credits", report.rawDisplay)
        assertEquals(1, report.windows.size)
        assertEquals("Monthly credits", report.windows[0].name)
    }

    @Test
    fun usedPctFallbackWhenCountsAbsent() {
        val body = """{"token_plan":{"subscribed":true,"usedPct":7.5,"resetDate":"2026-12-18T17:00:00Z"}}"""
        val report = QwenTokenPlanProviderAdapter.parseUsageSummary(body, now, "p1", "x")
        assertNotNull(report)
        assertEquals(93, report.remainingPct)
    }

    @Test
    fun notSubscribedReturnsNull() {
        val body = """{"token_plan":{"subscribed":false}}"""
        assertNull(QwenTokenPlanProviderAdapter.parseUsageSummary(body, now, "p1", "x"))
    }

    @Test
    fun missingTokenPlanBranchReturnsNull() {
        val body = """{"period":{"from":"x","to":"y"},"free_tier":[]}"""
        assertNull(QwenTokenPlanProviderAdapter.parseUsageSummary(body, now, "p1", "x"))
    }

    @Test
    fun totalZeroRefusesDivision() {
        // totalCredits 0 with remaining 0 — no 0/0 fiction; usedPct fallback saves it.
        val body = """{"token_plan":{"subscribed":true,"totalCredits":0,"remainingCredits":0,"usedPct":12.0}}"""
        val report = QwenTokenPlanProviderAdapter.parseUsageSummary(body, now, "p1", "x")
        assertNotNull(report)
        assertEquals(88, report.remainingPct)
    }

    @Test
    fun noFiguresAtAllIsUnavailableNotZero() {
        val body = """{"token_plan":{"subscribed":true}}"""
        val report = QwenTokenPlanProviderAdapter.parseUsageSummary(body, now, "p1", "x")
        assertNotNull(report)
        assertEquals(false, report.available)
    }

    @Test
    fun pastResetIsDropped() {
        val body = """{"token_plan":{"subscribed":true,"totalCredits":100,"remainingCredits":50,"resetDate":"2026-11-01T00:00:00Z"}}"""
        val report = QwenTokenPlanProviderAdapter.parseUsageSummary(body, now, "p1", "x")
        assertNotNull(report)
        assertEquals(50, report.remainingPct)
        assertNull(report.resetsAt)
    }

    @Test
    fun overrunIsClampedNotNegative() {
        // remaining > total (arrears edge): clamp at 100, never negative/fabricated-under.
        val body = """{"token_plan":{"subscribed":true,"totalCredits":100,"remainingCredits":-5}}"""
        val report = QwenTokenPlanProviderAdapter.parseUsageSummary(body, now, "p1", "x")
        assertNotNull(report)
        assertEquals(0, report.remainingPct)
    }

    @Test
    fun garbageStdinReturnsNull() {
        assertNull(QwenTokenPlanProviderAdapter.parseUsageSummary("not json", now, "p1", "x"))
    }

    @Test
    fun resetDateWithoutZoneSuffixStillParses() {
        val body = """{"token_plan":{"subscribed":true,"totalCredits":100,"remainingCredits":50,"resetDate":"2026-12-18T17:00:00"}}"""
        val report = QwenTokenPlanProviderAdapter.parseUsageSummary(body, now, "p1", "x")
        assertNotNull(report)
        assertEquals(1_797_613_200_000L, report.resetsAt)
    }
}
