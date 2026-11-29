package com.angussoftware.fueldashboard.model

import com.angussoftware.fueldashboard.presentation.DashboardState
import com.angussoftware.fueldashboard.util.epochMillis
import kotlin.math.roundToInt

/**
 * Platform-neutral status summary for persistent surfaces: the Android
 * ongoing notification and the desktop HUD mini-window (future: iOS Live
 * Activity — issue #60).
 *
 * Derivation lives here so every surface shows identical numbers from the
 * same [DashboardState].
 */
data class FuelStatusModel(
    /** One entry per report-bearing provider, in display order. */
    val quotaLines: List<QuotaLine>,
    /** Credit pools (Letta credits, Junie balance) when known. */
    val creditLines: List<CreditLine>,
    val lastUpdated: Long,
) {
    data class QuotaLine(
        val name: String,
        val remainingPct: Int?,
        val resetsAt: Long?,
        val available: Boolean,
        /** Window duration in hours — used for timer gauge bars. */
        val windowHours: Double = 0.0,
    ) {
        /**
         * Time remaining as a percentage of the total window, for timer
         * gauge bars. 100 = window just started, 0 = window about to reset.
         */
        fun timeRemainingPct(now: Long = epochMillis()): Int? {
            if (resetsAt == null || windowHours <= 0.0) return null
            val windowMs = (windowHours * 3_600_000).toLong()
            if (windowMs <= 0) return null
            val remaining = resetsAt - now
            if (remaining <= 0) return 0
            return ((remaining.toDouble() / windowMs) * 100).toInt().coerceIn(0, 100)
        }
    }

    data class CreditLine(
        val name: String,
        val creditsTotal: Int? = null,
        val creditsUsed: Int? = null,
        val junieBalance: Double? = null,
        val dollarBalance: Double? = null,
    )

    val hasAnyData: Boolean get() = quotaLines.isNotEmpty() || creditLines.isNotEmpty()

    /**
     * Collapsed-notification body text: all quota providers joined with
     * separators, plus credit-total and Junie-balance extras. Pure
     * function over the model — rendered by the Android notification
     * and unit-tested on desktop (status-surface renderer).
     */
    fun collapsedBodyText(loadingText: String): String {
        if (!hasAnyData) return loadingText
        return buildString {
            for ((i, line) in quotaLines.withIndex()) {
                if (i > 0) append("  ·  ")
                val pct = line.remainingPct?.let { "$it%" } ?: "—"
                val cd = formatCountdown(line.resetsAt)
                append(if (cd != null) "${line.name} $pct · $cd" else "${line.name} $pct")
            }
            creditLines.firstOrNull { it.creditsTotal != null }?.let {
                append("  ·  ${it.name} ${it.creditsTotal} cr")
            }
            creditLines.firstOrNull { it.junieBalance != null }?.let {
                append("  ·  ${it.name} $${com.angussoftware.fueldashboard.util.formatRoot("%.2f", it.junieBalance!!)}")
            }
        }.ifEmpty { loadingText }
    }

    companion object {
        fun from(state: DashboardState): FuelStatusModel {
            // Order by the user's provider order (Settings list); reports for
            // providers missing from settings (e.g. removed mid-flight) keep
            // alphabetical fallback. Ordering flows to HUD + notification rows.
            val orderIndex = state.settings.providers
                .mapIndexed { i, p -> p.id to i }.toMap()
            val connectedApiIds = state.settings.providers
                .filter { it.kind == ProviderKind.CONNECTED_API }
                .map { it.id }.toSet()
            val reports = state.providerReports.values
                .filter { it.available }
                .sortedWith(
                    compareBy(
                        { orderIndex[it.providerId] ?: Int.MAX_VALUE },
                        { it.displayName.lowercase() },
                    ),
                )

            // Windowed quotas only — credit-only providers have no %/reset and
            // are represented in creditLines instead (no duplicate "—" rows).
            // Remote Dashboard bundle dedup, PER-WINDOW: a CONNECTED_API
            // report bundles the remote server's provider gauges (its
            // windows, each tagged sourceProviderId). A bundle window that
            // has a local named counterpart (dormant-hydrated direct
            // provider rendering its own line) is a duplicate — hide it.
            // Unmatched windows are gauges for providers the server added
            // AFTER this device's last settings sync: they have no local
            // config and would otherwise never display — keep them, labeled
            // with the gauge's own name (window.name is the server-side
            // provider display name). Report-level dedup here would drop
            // those unmatched gauges wholesale (review finding, PR #190:
            // sync z.ai, add Codex server-side → Codex vanished from the
            // phone until the next settings sync).
            val namedProviderIds = reports
                .filter { it.providerId !in connectedApiIds }
                .map { it.providerId }.toSet()
            val quotaLines = reports
                .filter { it.remainingPct != null }
                .flatMap { r ->
                    if (r.providerId in connectedApiIds) {
                        // Unmatched bundle windows are each a DIFFERENT
                        // remote provider's gauge: render one line per
                        // window under the window's own name with its own
                        // numbers — never the report headline's. The
                        // displayName prefix ("Remote Dashboard 5h") is
                        // also wrong here: these are cross-provider gauges.
                        r.windows
                            .filter { w ->
                                w.sourceProviderId !in namedProviderIds &&
                                    w.remainingPct != null
                            }
                            .sortedBy { it.windowHours }
                            .map { w ->
                                QuotaLine(
                                    name = w.name,
                                    remainingPct = w.remainingPct,
                                    resetsAt = w.resetsAt,
                                    available = r.available,
                                    windowHours = w.windowHours,
                                )
                            }
                    } else {
                        quotaLinesFor(r)
                    }
                }

            val creditLines = buildList {
                // ALL credit-pool providers (was firstOrNull only) + prepaid
                // dollar balances (DeepSeek-style) + Junie's special line.
                reports.filter { it.creditsTotal != null }.forEach { r ->
                    add(
                        CreditLine(
                            name = r.displayName,
                            creditsTotal = r.creditsTotal,
                            creditsUsed = r.creditsUsed,
                        ),
                    )
                }
                reports.filter { it.isPrepaidCreditPool && it.limitDollars != null }.forEach { r ->
                    add(CreditLine(name = r.displayName, dollarBalance = r.limitDollars))
                }
                state.junieBalance?.let { bal ->
                    add(CreditLine(name = "Junie", junieBalance = bal))
                }
            }

            return FuelStatusModel(
                quotaLines = quotaLines,
                creditLines = creditLines,
                lastUpdated = state.lastUpdated,
            )
        }

        /**
         * One QuotaLine per gauge window, or a single line for single-window
         * providers. Multi-window plan providers (Codex, Claude Code): one
         * line per window — shorter window first — so the HUD and
         * notification show every gauge, matching the dashboard card.
         * Single-window providers render exactly one line.
         */
        private fun quotaLinesFor(r: ProviderReport): List<QuotaLine> {
            val windows = r.windows
                .filter { it.windowHours > 0.0 && it.remainingPct != null }
                .sortedBy { it.windowHours }
            return if (windows.size > 1) {
                windows.map { w ->
                    QuotaLine(
                        name = "${r.displayName} ${compactWindowLabel(w)}",
                        remainingPct = w.remainingPct,
                        resetsAt = w.resetsAt,
                        available = r.available,
                        windowHours = w.windowHours,
                    )
                }
            } else {
                listOf(
                    QuotaLine(
                        name = r.displayName,
                        remainingPct = r.remainingPct,
                        resetsAt = r.resetsAt,
                        available = r.available,
                        windowHours = r.windowHours,
                    ),
                )
            }
        }

        /**
         * Compact per-window suffix for multi-window HUD lines: "5h", "12h",
         * "7d". Rounds hours to the nearest human unit; anything under an
         * hour shows minutes. Falls back to the window name when the number
         * does not read cleanly.
         */
        private fun compactWindowLabel(window: ReportWindow): String {
            val hours = window.windowHours
            return when {
                hours >= 48.0 -> "${(hours / 24.0).roundToInt()}d"
                hours >= 1.0 -> "${hours.roundToInt()}h"
                hours > 0.0 -> "${(hours * 60.0).roundToInt()}m"
                else -> window.name
            }
        }

        /**
         * "2h 15m", "45m", "3d 4h", "…" — countdown for notification lines.
         */
        fun formatCountdown(resetsAt: Long?, now: Long = epochMillis()): String? {
            if (resetsAt == null) return null
            val ms = resetsAt - now
            if (ms <= 0) return "resetting"
            val minutes = ms / 60_000
            val d = minutes / (24 * 60)
            val h = (minutes % (24 * 60)) / 60
            val m = minutes % 60
            return when {
                d > 0 -> "${d}d ${h}h"
                h > 0 -> "${h}h ${m}m"
                else -> "${m}m"
            }
        }
    }
}
