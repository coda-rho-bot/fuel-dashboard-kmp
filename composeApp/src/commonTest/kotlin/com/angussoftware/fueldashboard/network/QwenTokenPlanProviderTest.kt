package com.angussoftware.fueldashboard.network

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class QwenTokenPlanProviderTest {

    private val now = 1_797_000_000_000L

    // ── Envelope: nested/stringified JSON is expanded ────────────────
    @Test
    fun parsesMonthlyOnlyShape() {
        // Post-Sept-2026 Individual Plan: monthly quota only, legacy fields absent.
        // (JSON strings cannot contain raw newlines — fixture is single-line.)
        val body = """{"success":true,"Data":"{\"module\":\"tokenplan.solo\",\"usage\":{\"per1MonthPercentage\":0.932,\"per1MonthResetTime\":1797613200000}}","Ret":"0"}"""
            .trim()
        val report = QwenTokenPlanProviderAdapter.parseUsageResponse(body, now, "p1", "Qwen Token Plan")
        assertNotNull(report)
        assertTrue(report.available)
        assertEquals(1, report.windows.size)
        assertEquals("Monthly credits", report.windows[0].name)
        assertEquals(93, report.remainingPct)
        assertEquals(1_797_613_200_000L, report.resetsAt)
    }

    @Test
    fun parsesLegacyRollingWindows() {
        // Pre-Sept-2026 shape: 5h + weekly ratios, no monthly field.
        val body = """
            {"success":true,"data":{"usage":{"per5HourPercentage":0.44,
            "per5HourResetTime":1797000180000,"per1WeekPercentage":0.81,"per1WeekResetTime":1797571200000}}}
        """.trimIndent()
        val report = QwenTokenPlanProviderAdapter.parseUsageResponse(body, now, "p1", "Qwen Token Plan")
        assertNotNull(report)
        assertEquals(2, report.windows.size)
        assertEquals(44, report.windows[0].remainingPct)
        assertEquals(81, report.windows[1].remainingPct)
        // Headline = window closest to empty (5h), and named.
        assertEquals(44, report.remainingPct)
        assertEquals("5h window", report.limitingWindow)
    }

    @Test
    fun headlineIsTheEmptiestWindow() {
        val body = """
            {"success":true,"data":{"usage":{"per5HourPercentage":0.90,"per5HourResetTime":1797000180000,
            "per1WeekPercentage":0.15,"per1WeekResetTime":1797571200000,
            "per1MonthPercentage":0.5,"per1MonthResetTime":1797571200000}}}
        """.trimIndent()
        val report = QwenTokenPlanProviderAdapter.parseUsageResponse(body, now, "p1", "Qwen Token Plan")
        assertNotNull(report)
        assertEquals(15, report.remainingPct)
        assertEquals("7d window", report.limitingWindow)
    }

    @Test
    fun authFailureShapesReturnNull() {
        // Session-expired frames: success:false, and console error wording.
        assertNull(QwenTokenPlanProviderAdapter.parseUsageResponse(
            """{"success":false,"message":"ConsoleNeedLogin"}""", now, "p1", "x"))
        assertNull(QwenTokenPlanProviderAdapter.parseUsageResponse(
            """{"successResponse":false,"code":"TokenError"}""", now, "p1", "x"))
    }

    @Test
    fun garbageAndEmptyReturnNull() {
        assertNull(QwenTokenPlanProviderAdapter.parseUsageResponse("not json", now, "p1", "x"))
        assertNull(QwenTokenPlanProviderAdapter.parseUsageResponse("""{"success":true}""", now, "p1", "x"))
    }

    @Test
    fun ratioOutOfRangeIsRefusedNotClamped() {
        // A percentage (0..100) in the ratio field is NOT a ratio — refuse
        // the window rather than render 100x-off numbers.
        val body = """{"data":{"usage":{"per5HourPercentage":44.0,"per5HourResetTime":1797000180000}}}"""
        val report = QwenTokenPlanProviderAdapter.parseUsageResponse(body, now, "p1", "x")
        assertNull(report)
    }

    @Test
    fun pastResetsAreDropped() {
        // A reset timestamp in the past is stale — no fabricated countdown.
        val body = """{"data":{"usage":{"per5HourPercentage":0.5,"per5HourResetTime":1000}}}"""
        val report = QwenTokenPlanProviderAdapter.parseUsageResponse(body, now, "p1", "x")
        assertNotNull(report)
        assertEquals(50, report.remainingPct)
        assertNull(report.resetsAt)
    }

    @Test
    fun usedPctFieldMonthlyShape() {
        // Token-plan summary shape: usedPct 0..100 + resetDate ISO.
        val body = """{"Data":{"usage":{"usedPct":7.2,"resetDate":"2026-12-18T17:00:00.000Z"}}}""".trim()
        val report = QwenTokenPlanProviderAdapter.parseUsageResponse(body, now, "p1", "x")
        assertNotNull(report)
        assertEquals(93, report.remainingPct)
        assertEquals(1_797_613_200_000L, report.resetsAt)
    }

    @Test
    fun paramsJsonCarriesUsageApi() {
        val params = QwenTokenPlanProviderAdapter.buildParamsJson(QwenTokenPlanProviderAdapter.USAGE_API)
        assertTrue(params.contains("zeldaHttp.apikeyMgr./tokenplan/personal/api/v2/usage"))
        assertTrue(params.contains("sfm_tokenplansolo_public_intl"))
        assertTrue(params.contains("home.qwencloud.com"))
    }

    @Test
    fun monthlyNegativeRemainingDropsWindow() {
        // usedPct above 100 (arrears) must not render a negative gauge.
        val body = """{"data":{"usage":{"usedPct":120.0,"resetDate":"2026-12-18T17:00:00.000Z"}}}"""
        val report = QwenTokenPlanProviderAdapter.parseUsageResponse(body, now, "p1", "x")
        assertNull(report)
    }
}
