package com.angussoftware.fueldashboard.presentation

import com.angussoftware.fueldashboard.model.ProviderConfig
import com.angussoftware.fueldashboard.model.ProviderKind
import com.angussoftware.fueldashboard.model.ProviderReport
import com.angussoftware.fueldashboard.model.ProviderType
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The hub must learn "needs re-auth" from the desktop: the snapshot
 * carries the status and the flag, and a phone hydrating a synced
 * provider from it shows that status instead of a silently empty tile.
 */
class ReauthSnapshotTest {

    private fun report(reauth: Boolean, status: String) = ProviderReport(
        providerId = "qwen",
        displayName = "Qwen Token Plan",
        type = ProviderType.WINDOW_CREDIT,
        available = false,
        rawDisplay = status,
        reauthRequired = reauth,
    )

    private fun state(vararg reports: Pair<String, ProviderReport>) = DashboardState(
        settings = com.angussoftware.fueldashboard.model.MultiProviderSettings(
            providers = listOf(
                ProviderConfig(id = "qwen", kind = ProviderKind.QWEN_TOKEN_PLAN, displayName = "Qwen Token Plan", dormant = true),
            ),
        ),
        providerReports = reports.toMap(),
    )

    @Test
    fun snapshotCarriesReauthStatusAndFlag() {
        val snap: JsonObject = DashboardSnapshot.build(state("qwen" to report(true, "Needs re-auth — QwenCloud sign-in expired")))
        val p = snap["providers"]!!.jsonObject["qwen"]!!.jsonObject
        assertEquals("Needs re-auth — QwenCloud sign-in expired", p["status"]!!.jsonPrimitive.content)
        assertTrue(p["reauth_required"]!!.jsonPrimitive.boolean)
    }

    @Test
    fun snapshotCarriesStatusBesideALiveGaugeWhenExpiringSoon() {
        // The new capability, pinned at the snapshot layer (Uncia UGLY2):
        // a reading that is live AND flagged must reach the phone with both
        // the percentage and the composed status line.
        val soon = ProviderReport(
            providerId = "qwen", displayName = "Qwen Token Plan",
            type = ProviderType.WINDOW_CREDIT, remainingPct = 88, available = true,
            rawDisplay = "tiers:88/100 · Needs re-auth — QwenCloud sign-in expires soon",
            reauthRequired = true,
        )
        val snap: JsonObject = DashboardSnapshot.build(state("qwen" to soon))
        val p = snap["providers"]!!.jsonObject["qwen"]!!.jsonObject
        assertEquals(88, p["remaining_pct"]!!.jsonPrimitive.int)
        assertTrue(p["reauth_required"]!!.jsonPrimitive.boolean)
        assertTrue(p["status"]!!.jsonPrimitive.content.endsWith("expires soon"))
    }

    @Test
    fun snapshotOmitsReauthWhenHealthy() {
        val healthy = ProviderReport(
            providerId = "qwen", displayName = "Qwen Token Plan",
            type = ProviderType.WINDOW_CREDIT, remainingPct = 96, available = true,
        )
        val snap: JsonObject = DashboardSnapshot.build(state("qwen" to healthy))
        val p = snap["providers"]!!.jsonObject["qwen"]!!.jsonObject
        assertNull(p["status"])
        assertNull(p["reauth_required"])
    }

    @Test
    fun fetcherParsesReauthFields() {
        val wire = DashboardSnapshot.build(state("qwen" to report(true, "Needs re-auth — QwenCloud sign-in expired"))).toString()
        val parsed = RemoteDashboardFetcher.parse(wire)!!
        val gauge = parsed.providers.single()
        assertTrue(gauge.reauthRequired)
        assertEquals("Needs re-auth — QwenCloud sign-in expired", gauge.status)
        assertNull(gauge.remainingPct)
    }

    @Test
    fun fetcherDefaultsWhenFieldsAbsent() {
        val wire = DashboardSnapshot.build(state("qwen" to ProviderReport(
            providerId = "qwen", displayName = "Qwen Token Plan",
            type = ProviderType.WINDOW_CREDIT, remainingPct = 50, available = true,
        ))).toString()
        val gauge = RemoteDashboardFetcher.parse(wire)!!.providers.single()
        assertFalse(gauge.reauthRequired)
        assertNull(gauge.status)
        assertEquals(50, gauge.remainingPct)
    }
}
