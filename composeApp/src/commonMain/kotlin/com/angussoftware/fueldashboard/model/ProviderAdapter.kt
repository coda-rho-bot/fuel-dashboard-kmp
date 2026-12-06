package com.angussoftware.fueldashboard.model

/**
 * Type of fuel/quota model a provider uses.
 *
 * - [WINDOW_CREDIT]: Refilling tank that depletes during use and refills on a timer (z.ai, Letta Cloud).
 * - [SPEND_BUDGET]: Monthly dollar budget (OpenAI, Anthropic).
 * - [RATE_LIMIT]: Requests-per-minute throttle (OpenAI, Anthropic).
 */
enum class ProviderType {
    WINDOW_CREDIT,
    SPEND_BUDGET,
    RATE_LIMIT,
}

/**
 * Immutable report returned by a [ProviderAdapter] after polling its provider's API.
 *
 * Designed to accommodate all [ProviderType]s:
 * - [WINDOW_CREDIT]: uses [remainingPct], [resetsAt], [windowHours]
 * - [SPEND_BUDGET]: uses [usedDollars], [limitDollars]
 * - [RATE_LIMIT]: uses [remainingPct] (percentage of rate budget remaining)
 */
data class ProviderReport(
    val providerId: String,
    val displayName: String,
    val type: ProviderType,
    val remainingPct: Int? = null,
    val resetsAt: Long? = null,
    val windowHours: Double = 0.0,
    /** True when the top-level resetsAt was computed from a fallback. */
    val resetEstimated: Boolean = false,
    val usedDollars: Double? = null,
    val limitDollars: Double? = null,
    val available: Boolean = true,
    val windows: List<ReportWindow> = emptyList(),
    val rawDisplay: String = "",
    // Credit-based tracking (Letta Cloud, etc.)
    val creditsUsed: Int? = null,
    val creditsLimit: Int? = null,
    /**
     * True when limitDollars holds a PREPAID CREDIT BALANCE (DeepSeek, not a
     * monthly spend limit). The UI renders a "credit remaining" display
     * instead of the used-of-budget spend bar.
     */
    val isPrepaidCreditPool: Boolean = false,
    val creditsTotal: Int? = null,
    val creditsLow: Boolean = false,
    val creditsResetAt: Long? = null, // when monthly quota refreshes (epoch ms)
    /** Provider-specific secondary information, such as Junie's license tier. */
    val detail: String? = null,
    /**
     * Name of the window the headline was taken from, when the provider gates
     * work on several at once and the headline is whichever is closest to
     * empty. Null when there is only one window to choose from.
     */
    val limitingWindow: String? = null,
    /**
     * True when this provider's account sign-in has lapsed and only the
     * user can restore it (a browser approval). The dashboard shows a
     * re-authorize button; surfaces without that ability show the status.
     */
    val reauthRequired: Boolean = false,
)

/**
 * A single quota window within a provider report.
 * Some providers (z.ai, Letta Cloud) have multiple windows (e.g. 5h token + session).
 */
data class ReportWindow(
    val name: String,
    val remainingPct: Int?,
    val resetsAt: Long?,
    val windowHours: Double,
    /** True when resetsAt was computed from a fallback (API didn't return the real value). */
    val resetEstimated: Boolean = false,
    /**
     * Provider ID this window's gauge belongs to, when known. Set on
     * CONNECTED_API bundle windows built from the remote /dashboard
     * snapshot (the gauge's provider id on the server) — used by
     * FuelStatusModel to hide bundle gauges that have a named local
     * counterpart (dormant-hydrated) while keeping unmatched ones
     * (providers added on the server after the phone's last sync).
     * Null for direct-provider windows (the report's providerId is the id).
     */
    val sourceProviderId: String? = null,
)

/**
 * One adapter per provider. Each adapter knows how to authenticate and poll its specific API.
 *
 * The ViewModel manages a list of active [ProviderAdapter]s and polls them all.
 * The dashboard renders one section per adapter.
 */
interface ProviderAdapter {
    val providerId: String
    val displayName: String
    val providerType: ProviderType

    /**
     * Polls the provider's API and returns a [ProviderReport].
     * Throws on network/auth errors — the caller handles exceptions.
     */
    suspend fun poll(): ProviderReport

    /** Releases HTTP client resources. */
    fun close()
}


/**
 * A provider whose account sign-in can be restored by the user from inside
 * the app. The UI offers a re-authorize button when the report says
 * [ProviderReport.reauthRequired]; the click runs [reauthorize] and the
 * result is surfaced by the caller. Null = success; otherwise the failure.
 */
interface Reauthorizable {
    suspend fun reauthorize(): String?
}
