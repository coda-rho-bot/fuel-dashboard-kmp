package com.angussoftware.fueldashboard.network

/**
 * QwenCloud session awareness.
 *
 * The CLI's access token lives ~2 days and the auth server offers no
 * refresh grant (verified Dec 6 2026 against the CLI source and the live
 * endpoint), so the only cure for an expiring token is another device-flow
 * login — which needs a human click in a browser. The app never opens one
 * on its own: [qwenSessionStatus] tells the tile when re-auth is needed,
 * and [reauthorizeQwenSession] runs the flow only when the user asks.
 *
 * Non-desktop targets have no CLI: status is null and re-auth is refused.
 */

/**
 * A session that needs the user. [lapsed] means the sign-in is already gone —
 * every usage read is certain to fail until a person re-authorizes — while
 * !lapsed means it is merely about to expire and the gauge can still be read.
 */
internal data class QwenSessionNotice(val status: String, val lapsed: Boolean)

/** Null when the session is healthy; a notice when re-auth is needed. */
internal expect suspend fun qwenSessionStatus(): QwenSessionNotice?

/** Null on success; the failure text otherwise. Runs the full device flow, browser included. */
internal expect suspend fun reauthorizeQwenSession(): String?
