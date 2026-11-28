package com.angussoftware.fueldashboard.network

import com.angussoftware.fueldashboard.model.ProviderType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Parsing and gauge mapping tests for the unofficial Codex plan endpoint. */
class CodexPlanAdapterTest {

    private val adapter = CodexPlanAdapter(providerId = "codex-1")

    @Test
    fun parsesTwoWindowsAndMapsUsageAndResetCountdown() {
        val snapshot = parseCodexUsage(fullTwoWindowFixture)
        assertTrue(snapshot != null)

        val report = adapter.mapToProviderReport(snapshot)
        assertEquals(ProviderType.WINDOW_CREDIT, report.type)
        assertTrue(report.available)
        assertEquals(listOf("5-hour", "Weekly"), report.windows.map { it.name })
        assertEquals(83, report.windows[0].remainingPct)
        assertEquals(1_800_003_600_000L, report.resetsAt)
        assertEquals(23, report.windows[1].remainingPct)
        assertEquals(168.0, report.windows[1].windowHours)
    }

    @Test
    fun proSingleWindowHidesMissingFiveHourGauge() {
        val report = adapter.mapToProviderReport(parseCodexUsage(proSingleWindowFixture)!!)

        assertEquals(listOf("Weekly"), report.windows.map { it.name })
        assertEquals(60, report.remainingPct)
        assertEquals(168.0, report.windowHours)
        assertNull(report.limitingWindow)
    }

    @Test
    fun apiKeyAuthModeIsNotAPlanCredential() {
        val auth = parseCodexAuth(apiKeyAuthFixture)

        assertEquals("apikey", auth?.authMode)
        assertFalse(auth?.authMode == "chatgpt")
    }

    @Test
    fun nestedTokensLayoutParsesLikeCurrentCodex() {
        val auth = parseCodexAuth(nestedTokensAuthFixture)

        assertEquals("chatgpt", auth?.authMode)
        assertEquals("nested-access", auth?.accessToken)
        assertEquals("nested-account", auth?.accountId)
    }

    @Test
    fun malformedJsonIsCleanNoData() {
        assertNull(parseCodexUsage("{ definitely not json"))
        assertNull(parseCodexUsage(missingRequiredFieldFixture))
        assertNull(parseCodexAuth("{\"auth_mode\":\"chatgpt\"}"))
        assertNull(parseCodexAuth("{\"auth_mode\":\"chatgpt\",\"tokens\":{\"access_token\":\"only\"}"))
    }

    @Test
    fun windowsAreClassifiedByDurationNotPosition() {
        assertEquals("Weekly", CodexPlanAdapter.classifyWindow(604_800))
        assertEquals("Weekly", CodexPlanAdapter.classifyWindow(604_800_000))
        assertEquals("5-hour", CodexPlanAdapter.classifyWindow(18_000))
        assertNull(CodexPlanAdapter.classifyWindow(3_600))
    }

    @Test
    fun aFiveHourPrimaryAndWeeklySecondaryStillMapCorrectly() {
        val response = """
            {"rate_limit":{"primary_window":{"used_percent":10,"reset_at":1800000000,"limit_window_seconds":18000},"secondary_window":{"used_percent":20,"reset_at":1800003600,"limit_window_seconds":604800}}}
        """.trimIndent()

        val report = adapter.mapToProviderReport(parseCodexUsage(response)!!)

        assertEquals("5-hour", report.windows.first().name)
        assertEquals(90, report.windows.first().remainingPct)
        assertEquals(1_800_003_600_000L, report.resetsAt)
    }

    private val fullTwoWindowFixture = """
        {
          "plan_type": "plus",
          "rate_limit": {
            "primary_window": {"used_percent": 77, "reset_at": 1800003600, "limit_window_seconds": 604800},
            "secondary_window": {"used_percent": 17, "reset_at": 1800000000, "limit_window_seconds": 18000}
          },
          "credits": null,
          "additional_rate_limits": []
        }
    """.trimIndent()

    private val proSingleWindowFixture = """
        {"plan_type":"pro","rate_limit":{"primary_window":{"used_percent":40,"reset_at":1800000000,"limit_window_seconds":604800}}}
    """.trimIndent()

    private val apiKeyAuthFixture = """
        {"auth_mode":"apikey","access_token":"api-key-value","refresh_token":"must-not-be-used","account_id":"acct"}
    """.trimIndent()

    /** Codex 0.17x layout: credentials nested under `tokens` (refresh_token present but never read). */
    private val nestedTokensAuthFixture = """
        {"auth_mode":"chatgpt","tokens":{"id_token":"jwt","access_token":"nested-access","refresh_token":"must-not-be-used","account_id":"nested-account"}}
    """.trimIndent()

    private val missingRequiredFieldFixture = """
        {"rate_limit":{"primary_window":{"used_percent":40,"reset_at":1800000000}}}
    """.trimIndent()
}