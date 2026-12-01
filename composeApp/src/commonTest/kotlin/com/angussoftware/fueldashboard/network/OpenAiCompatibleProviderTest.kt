package com.angussoftware.fueldashboard.network

import com.angussoftware.fueldashboard.model.ProviderKind
import com.angussoftware.fueldashboard.model.ProviderConfig
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The OpenAI-compatible provider kind: honest-limits contract.
 *
 * The kind exists for servers that speak the OpenAI wire protocol but
 * have NO billing API and usually NO rate-limit headers. The contract
 * under test: available/up-down always; gauges only when the server
 * actually sends the headers; never invented numbers; and the base URL
 * is required (no default — defaulting to api.openai.com would leak
 * self-hosted keys to OpenAI).
 */
class OpenAiCompatibleProviderTest {

    private val now = 1_800_000_000_000L

    // ── Config contract ──────────────────────────────────────────────

    @Test
    fun noDefaultBaseUrl() {
        val config = ProviderConfig(
            id = "p1", kind = ProviderKind.OPENAI_COMPATIBLE,
            apiKey = "k", serverUrl = "",
        )
        assertEquals("", config.resolvedServerUrl())
    }

    @Test
    fun serverUrlPassesThrough() {
        val config = ProviderConfig(
            id = "p1", kind = ProviderKind.OPENAI_COMPATIBLE,
            apiKey = "k", serverUrl = "http://localhost:8000",
        )
        assertEquals("http://localhost:8000", config.resolvedServerUrl())
    }

    @Test
    fun unconfiguredWithoutUrlOrKey() {
        val neither = ProviderConfig(id = "p1", kind = ProviderKind.OPENAI_COMPATIBLE)
        assertFalse(neither.isConfigured)

        val keyOnly = ProviderConfig(
            id = "p2", kind = ProviderKind.OPENAI_COMPATIBLE, apiKey = "k",
        )
        // A key with no URL would send requests to "" — not a provider yet.
        assertFalse(keyOnly.isConfigured)

        val urlOnly = ProviderConfig(
            id = "p3", kind = ProviderKind.OPENAI_COMPATIBLE,
            serverUrl = "http://localhost:8000",
        )
        assertFalse(urlOnly.isConfigured)

        val both = ProviderConfig(
            id = "p4", kind = ProviderKind.OPENAI_COMPATIBLE,
            apiKey = "k", serverUrl = "http://localhost:8000",
        )
        assertTrue(both.isConfigured)
    }

    // ── Report contract ──────────────────────────────────────────────

    @Test
    fun noHeadersRendersConnectedNoFakeNumbers() {
        // Most compatible servers send no x-ratelimit-* headers: the report
        // must be available with zero gauges, not a missing-rate-limit
        // "error" and not invented percentages.
        val report = OpenAiCompatibleProviderAdapter.rateLimitReport(
            providerId = "p1",
            displayName = "vLLM home",
            headerLookup = { null },
            nowMs = now,
        )
        assertTrue(report.available)
        assertTrue(report.windows.isEmpty())
        assertNull(report.remainingPct)
        assertNull(report.resetsAt)
        assertEquals("connected", report.rawDisplay)
    }

    @Test
    fun rateLimitHeadersBecomeWindows() {
        val report = OpenAiCompatibleProviderAdapter.rateLimitReport(
            providerId = "p1",
            displayName = "vLLM home",
            headerLookup = { name ->
                mapOf(
                    "x-ratelimit-limit-requests" to "200",
                    "x-ratelimit-remaining-requests" to "50",
                    "x-ratelimit-reset-requests" to "30",
                    "x-ratelimit-limit-tokens" to "100000",
                    "x-ratelimit-remaining-tokens" to "25000",
                )[name]
            },
            nowMs = now,
        )
        assertTrue(report.available)
        assertEquals(2, report.windows.size)
        assertEquals(25, report.remainingPct) // 50/200
        assertEquals("Requests/min", report.windows[0].name)
        assertEquals(25, report.windows[1].remainingPct) // 25000/100000
        assertEquals(now + 30_000L, report.resetsAt) // "30" parsed as 30s
        // No rawDisplay duplication: the window rows render the numbers;
        // the universal status line stays blank behind them.
        assertEquals("", report.rawDisplay)
    }

    @Test
    fun partialHeadersRenderOnlyWhatExists() {
        // Requests headers present, tokens absent: one window, not an error.
        val report = OpenAiCompatibleProviderAdapter.rateLimitReport(
            providerId = "p1",
            displayName = "vLLM home",
            headerLookup = { name ->
                mapOf(
                    "x-ratelimit-limit-requests" to "60",
                    "x-ratelimit-remaining-requests" to "60",
                )[name]
            },
            nowMs = now,
        )
        assertTrue(report.available)
        assertEquals(1, report.windows.size)
        assertEquals(100, report.remainingPct)
    }

    @Test
    fun negativeRemainingMeansUnknownNotEmpty() {
        // OpenAI returns -1 ("unknown") on some tiers and LiteLLM forwards
        // it verbatim. A -1 must NOT render as a fabricated 0% (empty-tank)
        // gauge — the exact lie this kind exists to avoid.
        val report = OpenAiCompatibleProviderAdapter.rateLimitReport(
            providerId = "p1",
            displayName = "LiteLLM",
            headerLookup = { name ->
                mapOf(
                    "x-ratelimit-limit-requests" to "200",
                    "x-ratelimit-remaining-requests" to "-1",
                )[name]
            },
            nowMs = now,
        )
        // Requests window dropped (remaining unknown); nothing fake shown.
        assertTrue(report.windows.isEmpty())
        assertNull(report.remainingPct)
        assertEquals("connected", report.rawDisplay)
    }

    @Test
    fun negativeTokensRemainingMeansUnknown() {
        val report = OpenAiCompatibleProviderAdapter.rateLimitReport(
            providerId = "p1",
            displayName = "LiteLLM",
            headerLookup = { name ->
                mapOf(
                    "x-ratelimit-limit-tokens" to "100000",
                    "x-ratelimit-remaining-tokens" to "-1",
                    "x-ratelimit-limit-requests" to "200",
                    "x-ratelimit-remaining-requests" to "50",
                )[name]
            },
            nowMs = now,
        )
        // Tokens window dropped; Requests window survives with real data.
        assertEquals(1, report.windows.size)
        assertEquals("Requests/min", report.windows[0].name)
        assertEquals(25, report.remainingPct)
    }

    @Test
    fun baseUrlsNormalizeTrailingSlashAndV1() {
        val n = OpenAiCompatibleProviderAdapter.Companion::normalizeBaseUrl
        assertEquals("http://localhost:8000", n("http://localhost:8000"))
        assertEquals("http://localhost:8000", n("http://localhost:8000/"))
        assertEquals("http://localhost:8000", n("http://localhost:8000/v1"))
        assertEquals("http://localhost:8000", n("http://localhost:8000/v1/"))
        assertEquals("http://localhost:8000", n("  http://localhost:8000/v1  "))
        // Double /v1 (server really mounted at /v1/v1): one layer only.
        assertEquals("http://localhost:8000/v1", n("http://localhost:8000/v1/v1"))
    }

    // ── Reset parser ─────────────────────────────────────────────────

    @Test
    fun resetParsingCoversCommonShapes() {
        val p = OpenAiCompatibleProviderAdapter.Companion::parseResetSeconds
        assertEquals(20L, p("20"))          // plain seconds
        assertEquals(80L, p("1m20s"))       // OpenAI form
        assertEquals(60L, p("1m"))
        assertNull(p("garbage"))
        assertNull(p("")) // empty → no reset shown
    }
}
