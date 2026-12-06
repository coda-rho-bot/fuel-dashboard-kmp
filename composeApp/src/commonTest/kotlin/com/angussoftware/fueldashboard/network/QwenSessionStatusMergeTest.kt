package com.angussoftware.fueldashboard.network

import com.angussoftware.fueldashboard.model.ProviderReport
import com.angussoftware.fueldashboard.model.ProviderType
import com.angussoftware.fueldashboard.model.ReportWindow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * How the session status folds into one reading (PR #199). The property
 * that matters: a sign-in that is merely ABOUT to lapse must not cost the
 * gauge — the button appears beside a live reading, not instead of it.
 */
class QwenSessionStatusMergeTest {

    private fun live() = ProviderReport(
        providerId = "qwen",
        displayName = "Qwen Token Plan",
        type = ProviderType.WINDOW_CREDIT,
        remainingPct = 90,
        available = true,
        windows = listOf(ReportWindow("Monthly", 90, resetsAt = 1L, windowHours = 720.0)),
        rawDisplay = "tiers:90/100",
    )

    private fun unavailable(why: String) = ProviderReport(
        providerId = "qwen",
        displayName = "Qwen Token Plan",
        type = ProviderType.WINDOW_CREDIT,
        available = false,
        rawDisplay = why,
    )

    private fun ProviderReport.merge(status: String?) = withSessionStatus(status)

    @Test
    fun healthyLeavesTheReadingUntouched() {
        assertEquals(live(), live().merge(null))
    }

    @Test
    fun expiringSoonKeepsTheGaugeAndAddsTheButton() {
        val r = live().merge("Needs re-auth — QwenCloud sign-in expires soon")
        assertTrue(r.available)
        assertEquals(90, r.remainingPct)
        assertEquals(1, r.windows.size)
        assertTrue(r.reauthRequired)
        assertTrue(r.rawDisplay.startsWith("tiers:90/100"))
        assertTrue(r.rawDisplay.endsWith("expires soon"))
    }

    @Test
    fun expiredReplacesTheReadingWithTheStatus() {
        val r = unavailable("Token expired. Run: qwencloud login")
            .merge("Needs re-auth — QwenCloud sign-in expired")
        assertFalse(r.available)
        assertTrue(r.reauthRequired)
        assertEquals("Needs re-auth — QwenCloud sign-in expired", r.rawDisplay)
        assertEquals(null, r.remainingPct)
        assertTrue(r.windows.isEmpty())
    }

    @Test
    fun blankRawLineOnALiveReadingGetsJustTheStatus() {
        val r = live().copy(rawDisplay = "").merge("Needs re-auth — QwenCloud sign-in expires soon")
        assertEquals("Needs re-auth — QwenCloud sign-in expires soon", r.rawDisplay)
    }
}
