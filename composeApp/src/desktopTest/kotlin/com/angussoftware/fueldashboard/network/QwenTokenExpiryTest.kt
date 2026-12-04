package com.angussoftware.fueldashboard.network

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Dec 3 2026, live: the CLI's 2-day access token expired while Harry's
 * account was fine — the CLI exited 2 with code TOKEN_EXPIRED and the
 * refresh did not fire. Classification must route TOKEN_EXPIRED to the
 * auth guidance ("run: qwencloud login"), not the generic unavailable
 * state that renders as the useless empty tile.
 */
class QwenTokenExpiryTest {

    @Test
    fun tokenExpiredClassifiesAsAuth() {
        val stdout = """{"error":{"code":"TOKEN_EXPIRED","message":"Token expired. Run: qwencloud login","exit_code":2}}"""
        val e = classifyCliFailure(stdout, "")
        assertTrue(e is QwenCliAuth, "expected QwenCliAuth, got ${e::class.simpleName}: ${e.message}")
        assertTrue(e.message!!.contains("qwencloud login"))
    }

    @Test
    fun tokenExpiredOnStderrClassifiesAsAuth() {
        val e = classifyCliFailure("", """{"error":{"code":"TOKEN_EXPIRED"}}""")
        assertTrue(e is QwenCliAuth)
    }

    @Test
    fun authRequiredStillClassifiesAsAuth() {
        val stdout = """{"error":{"code":"AUTH_REQUIRED","message":"not logged in"}}"""
        val e = classifyCliFailure(stdout, "")
        assertTrue(e is QwenCliAuth)
    }

    @Test
    fun cliOriginalMessagePassesThrough() {
        // Uncia rider Dec 3: the tile should show the CLI's own wording
        // ("Token expired. Run: qwencloud login"), not the synthesized one.
        val stdout = """{"error":{"code":"TOKEN_EXPIRED","message":"Token expired. Run: qwencloud login","exit_code":2}}"""
        val e = classifyCliFailure(stdout, "")
        assertTrue(e is QwenCliAuth)
        assertEquals("Token expired. Run: qwencloud login", e.message)
    }

    @Test
    fun genuineFailureStaysUnavailable() {
        val e = classifyCliFailure("", "node: internal error stack")
        assertTrue(e is QwenCliUnavailable)
    }
}
