package com.angussoftware.fueldashboard.network

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * QwenCloud session awareness (Dec 6 2026, Harry's UX ruling: the app
 * never opens a browser unasked — the tile offers a button, the hub a
 * status line). Facts, verified against the live CLI 1.7.0 / server:
 * - `auth status --format json` → { authenticated, token: { expires_at }, reason }
 * - `login --init-only --format json` → { events: [ { event: "device_code",
 *   verification_url } ] }
 * - `login --complete --format json` → { events: [ { event: "success",
 *   authenticated: true } ] }
 * - access tokens live ~2 days; no refresh grant exists server-side.
 */
class QwenSessionRenewerTest {

    private val hour = 3_600_000L
    private val now = 1_796_520_000_000L // 2026-12-06T01:20:00Z

    // ---- status verdict ----

    @Test
    fun healthyWithMarginAsksForNothing() {
        val s = AuthStatus(true, "2026-12-08T01:28:01Z", null) // ~2 days out
        assertNull(needsReauth(s, nowMs = now))
    }

    @Test
    fun expiringInsideHorizonAsksEarly() {
        // 68 minutes left — inside the 2h horizon: ask before it dies
        val s = AuthStatus(true, "2026-12-06T02:28:01Z", null)
        val n = needsReauth(s, nowMs = now)!!
        assertEquals("Needs re-auth — QwenCloud sign-in expires soon", n.status)
        assertFalse(n.lapsed, "expiring-soon must still allow the usage read")
    }

    @Test
    fun exactlyAtHorizonStillAsks() {
        val s = AuthStatus(true, "2026-12-06T03:20:00Z", null) // exactly 2h
        assertTrue(needsReauth(s, nowMs = now) != null)
    }

    @Test
    fun expiredAsksPlainly() {
        // the live Dec 6 02:30Z shape
        val wire = """{"authenticated":false,"server_verified":false,"reason":"token_expired"}"""
        val s = wire.parseAuthStatus()
        // Assert the shape was really exercised: a parse failure would
        // produce the same verdict via the fail-closed path and hide drift.
        assertEquals("token_expired", s.reason)
        assertFalse(s.authenticated)
        val n = needsReauth(s, nowMs = now)!!
        assertEquals("Needs re-auth — QwenCloud sign-in expired", n.status)
        assertTrue(n.lapsed, "a lapsed session must skip the certain-to-fail usage read")
    }

    @Test
    fun noExpiryInfoIsNotAGuess() {
        // Authenticated but no expires_at: nothing to act on — never a
        // fabricated "expires soon".
        assertNull(needsReauth(AuthStatus(true, null, null), nowMs = now))
    }

    // ---- parsers, live-observed shapes ----

    @Test
    fun authStatusParsesAuthenticatedWithExpiry() {
        val wire = """{"authenticated":true,"server_verified":true,"auth_mode":"device_flow","source":"encrypted_file","user":{"aliyunId":"ab**@mail.angussoftware.com"},"token":{"expires_at":"2026-12-06T01:28:01Z","scopes":["inference:read"]}}"""
        val s = wire.parseAuthStatus()
        assertTrue(s.authenticated)
        assertEquals("2026-12-06T01:28:01Z", s.expiresAt)
        assertEquals(1_796_520_481_000L, s.expiresAtMs())
    }

    @Test
    fun authStatusTolerantOfGarbage() {
        val s = "not json at all".parseAuthStatus()
        assertFalse(s.authenticated)
        assertNull(s.expiresAt)
        assertNull(s.expiresAtMs())
    }

    @Test
    fun unparseableExpiryIsNotNullBomb() {
        assertNull(AuthStatus(true, "tomorrow-ish", null).expiresAtMs())
    }

    @Test
    fun verificationUrlFromInitOnlyEvents() {
        val wire = """{"events":[{"event":"device_code","verification_url":"https://account.qwencloud.com/sso/OIDCAuth?app_type=qwencloud_cli&lang=en&auth_token=abc123"}]}"""
        assertEquals(
            "https://account.qwencloud.com/sso/OIDCAuth?app_type=qwencloud_cli&lang=en&auth_token=abc123",
            wire.parseVerificationUrl(),
        )
    }

    @Test
    fun verificationUrlFallbackScanWhenShapeChanges() {
        val text = """Open the URL to authorize.
{"events":[{"event":"something_new","url":"https://account.qwencloud.com/sso/OIDCAuth?auth_token=xyz"}]}"""
        assertEquals("https://account.qwencloud.com/sso/OIDCAuth?auth_token=xyz", text.parseVerificationUrl())
    }

    @Test
    fun verificationUrlNullWhenAbsent() {
        assertNull("""{"events":[]}""".parseVerificationUrl())
    }

    // ---- the exit that matters: only the QwenCloud account page may open ----

    @Test
    fun safeBrowseAcceptsTheAccountHost() {
        val u = "https://account.qwencloud.com/sso/OIDCAuth?auth_token=abc"
        assertEquals(u, u.safeBrowseUrl())
    }

    @Test
    fun safeBrowseRefusesOtherHosts() {
        assertNull("https://evil.example.com/sso/OIDCAuth?auth_token=abc".safeBrowseUrl())
        assertNull("https://account.qwencloud.com.evil.example.com/sso".safeBrowseUrl())
    }

    @Test
    fun safeBrowseRefusesCleartextAndUserInfoTricks() {
        assertNull("http://account.qwencloud.com/sso".safeBrowseUrl())
        assertNull("https://account.qwencloud.com@evil.example.com/sso".safeBrowseUrl())
    }

    @Test
    fun safeBrowseRefusesNonWebSchemes() {
        assertNull("file:///etc/passwd".safeBrowseUrl())
        assertNull("javascript:alert(1)".safeBrowseUrl())
    }

    // ---- completion is parsed, not sniffed ----

    @Test
    fun completeSuccessParsedFromEvents() {
        val wire = """{"events":[{"event":"success","authenticated":true,"user":{"aliyunId":"ab**@mail.angussoftware.com"}}]}"""
        assertTrue(wire.parseCompleteSuccess())
    }

    @Test
    fun completeNotFooledByTheWordInAString() {
        // A pending/failed output that merely mentions the word must not
        // read as success (Uncia: no substring sniffing).
        val wire = """{"events":[{"event":"pending","message":"waiting — authenticated: true is what we hope for"}]}"""
        assertFalse(wire.parseCompleteSuccess())
    }

    @Test
    fun completeFailureShapeIsNotSuccess() {
        assertFalse("""{"error":{"code":"AUTH_REQUIRED","message":"denied"}}""".parseCompleteSuccess())
        assertFalse("".parseCompleteSuccess())
    }

    // ---- resolved-path cache (Uncia UGLY: ~11k shells/day resident) ----

    private fun fakeCli(): java.io.File {
        val f = java.io.File.createTempFile("fake-qwencloud", ".sh")
        f.writeText("#!/bin/sh\nexit 0\n")
        f.setExecutable(true)
        return f
    }

    @Test
    fun cacheResolvesOnceWhileTheBinaryIsExecutable() {
        invalidateQwenCliCache()
        val f = fakeCli()
        var resolves = 0
        val a = resolveQwenCliCached { resolves++; f }
        val b = resolveQwenCliCached { resolves++; f }
        org.junit.Assert.assertSame(f, a)
        org.junit.Assert.assertSame(f, b)
        assertEquals(1, resolves)
        f.delete()
    }

    @Test
    fun vanishedBinaryForcesAResolve() {
        invalidateQwenCliCache()
        val f = fakeCli()
        var resolves = 0
        resolveQwenCliCached { resolves++; f }
        f.delete()
        val g = fakeCli()
        val again = resolveQwenCliCached { resolves++; g }
        org.junit.Assert.assertSame(g, again)
        assertEquals(2, resolves)
        g.delete()
    }

    @Test
    fun invalidationForcesAResolve() {
        invalidateQwenCliCache()
        val f = fakeCli()
        var resolves = 0
        resolveQwenCliCached { resolves++; f }
        invalidateQwenCliCache()
        resolveQwenCliCached { resolves++; f }
        assertEquals(2, resolves)
        f.delete()
    }

    @Test
    fun nullResolutionIsNotCachedAsAHit() {
        invalidateQwenCliCache()
        var resolves = 0
        assertNull(resolveQwenCliCached { resolves++; null })
        assertNull(resolveQwenCliCached { resolves++; null })
        // a missing CLI is re-looked-up, so installing it is picked up
        assertEquals(2, resolves)
    }
}
