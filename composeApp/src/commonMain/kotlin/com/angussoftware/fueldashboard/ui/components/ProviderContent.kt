package com.angussoftware.fueldashboard.ui.components

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.FilledTonalButton
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddCard
import androidx.compose.material.icons.filled.AdminPanelSettings
import androidx.compose.material.icons.filled.CardMembership
import androidx.compose.material.icons.filled.CreditCard
import androidx.compose.material.icons.filled.DataUsage
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.foundation.clickable
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.angussoftware.fueldashboard.model.ProviderConfig
import com.angussoftware.fueldashboard.presentation.SwitchRunStatus
import com.angussoftware.fueldashboard.model.ProviderKind
import com.angussoftware.fueldashboard.model.ProviderReport
import com.angussoftware.fueldashboard.model.ProviderType
import com.angussoftware.fueldashboard.util.formatRoot
import com.angussoftware.fueldashboard.model.ReportWindow
import kotlinx.datetime.toLocalDateTime
import com.angussoftware.fueldashboard.util.epochMillis

@Composable
fun ProviderContent(
    config: ProviderConfig,
    report: ProviderReport?,
    error: String?,
    showHelp: Boolean,
    titleStyle: TextStyle,
    contentSpacing: Dp,
    isChecking: Boolean,
    onCheckJunieBalance: (() -> Unit)?,
    boxedCreditBalance: Boolean,
    /** True when Claude Code is currently routed to this provider. */
    isServingClaudeCode: Boolean = false,
    /**
     * True when this provider answered with nothing, but not often enough yet
     * to be called unavailable. Renders as "connecting" rather than a badge.
     */
    isSettling: Boolean = false,
    /** True while this provider's switch command is running. */
    isSwapping: Boolean = false,
    /** Non-null only when a switch command is configured and runnable here. */
    onSwapNow: (() -> Unit)? = null,
    /** Outcome of the last manual swap, or null when there has not been one. */
    switchStatus: SwitchRunStatus? = null,
    /** Retries the swap past a fleet-gate refusal. Null when not offered. */
    onSwapAnyway: (() -> Unit)? = null,
    /** True while this account's login terminal is being opened. */
    isLoggingIn: Boolean = false,
    /** Non-null only for a plan provider on a platform that can open a login. */
    onLogIn: (() -> Unit)? = null,
    /** What came of the last login launch, or null when there has not been one. */
    loginStatus: com.angussoftware.fueldashboard.network.ClaudeLoginLaunch? = null,
    /**
     * When this provider may be polled again after a server asked us to back
     * off, or null when it is not parked.
     */
    rateLimitedUntil: Long? = null,
    /** See [com.angussoftware.fueldashboard.presentation.DashboardState.combinedPlanGauge]. */
    combinedPlanGauge: Boolean = true,
    /** Non-null only where the re-authorize flow can run (the desktop with its CLI). */
    onReauthorize: (() -> Unit)? = null,
    /** True while this provider's re-authorize click waits for the browser approval. */
    isReauthorizing: Boolean = false,
    /** Outcome of the last re-authorize click, or null when there has not been one. */
    reauthResult: String? = null,
) {
    // Combined gauge is a CLAUDE_CODE-specific convention. Codex renders the
    // same two-window rows (5-hour + Weekly) every other WINDOW_CREDIT
    // provider uses, so its card matches the fleet's gauge format.
    val useCombinedGauge = combinedPlanGauge &&
        config.kind == ProviderKind.CLAUDE_CODE &&
        report != null && limitingWindowOf(report) != null

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = androidx.compose.foundation.layout.Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
        ) {
            // One spacing rule for the whole row rather than a spacer before
            // some children and none before others. The row's contents are
            // conditional — the badge and the button each appear only
            // sometimes — so hand-placed spacers gave a different gap
            // depending on which happened to render.
            Row(
                horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(config.resolvedDisplayName(), style = titleStyle, fontWeight = FontWeight.Bold)
                // Which provider Claude Code is actually pointed at. Without
                // this the dashboard shows several gauges and gives no hint
                // which one your sessions are currently burning.
                if (isServingClaudeCode) {
                    Text(
                        "● IN USE",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary,
                    )
                }
                // Inline with the name, because the action belongs to this
                // provider: "switch to this one". Renders nothing unless a
                // command is configured and this platform can run one.
                ProviderSwapButton(
                    hasActivateCommand = config.activateCommand.isNotBlank(),
                isSwapping = isSwapping,
                isActive = isServingClaudeCode,
                onSwapNow = onSwapNow,
                )
                // The step the app cannot take for you. Beside the swap button
                // because both are actions on this one provider, and a login is
                // most often wanted for the account you are about to swap to.
                ClaudeLoginButton(
                    isLoggingIn = isLoggingIn,
                    // An absent or expired token looks exactly like this from
                    // here: polled, answered with nothing usable.
                    needsCredentials = error != null || report?.available != true,
                    onLogIn = onLogIn,
                )
                // Where this provider's usage, billing and keys live, one icon
                // per page. Up here rather than under the gauge: they are about
                // the account, not the reading. Gated by showHelp — navigation
                // is help, not data.
                if (showHelp) ProviderLinkIcons(config.kind)
            }
            if (error != null) {
                Text("\u26A0 Error", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelSmall)
            } else if (report != null && !report.available && !isSettling) {
                // Held back while settling: one empty reading right after
                // start is a moment, not a verdict, and UNAVAILABLE reads as
                // "this provider is broken".
                Text("UNAVAILABLE", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelSmall)
            }
        }

        // A parked provider stops updating, which on its own is
        // indistinguishable from a broken one. Say which it is, and for how
        // long, so waiting looks like waiting.
        rateLimitedUntil?.let { until ->
            val minutes = ((until - epochMillis()) / 60_000).coerceAtLeast(0) + 1
            Spacer(Modifier.height(4.dp))
            Text(
                "Rate limited — retrying in ${minutes}m",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        // Outcome of the last login, placed above every early return below.
        // The card an operator logs in from is usually the one showing an
        // error or still connecting — the states that return early — so down
        // with the swap status it would never be seen when it matters.
        if (loginStatus != null) {
            Spacer(Modifier.height(4.dp))
            ClaudeLoginStatus(loginStatus)
        }

        if (config.kind == ProviderKind.CODEX && report?.available != true) {
            Spacer(Modifier.height(4.dp))
            Text(
                "Sign in with `codex login` to show ChatGPT plan usage.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        if (error != null) {
            Spacer(Modifier.height(4.dp))
            Text(error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            if (config.kind != ProviderKind.JUNIE) return@Column
        }

        if (config.kind == ProviderKind.JUNIE) {
            Spacer(Modifier.height(contentSpacing))
            JunieProviderBalance(report, isChecking, onCheckJunieBalance)
            return@Column
        }

        // No reading yet: either nothing has come back at all, or what came
        // back was empty and has not repeated often enough to be a verdict.
        // Both mean "still waiting", so both spin.
        if (report == null || isSettling) {
            Spacer(Modifier.height(8.dp))
            ProviderConnecting()
            return@Column
        }

        Spacer(Modifier.height(contentSpacing))
        when (report.type) {
            ProviderType.SPEND_BUDGET -> {
                if (report.isPrepaidCreditPool) {
                    PrepaidCreditBalance(report)
                } else report.usedDollars?.let { BudgetBar(it, report.limitDollars, showHelp = showHelp) } ?: if (report.rawDisplay.isBlank()) Text(
                    "No spend data (costs API unavailable — admin key required, or request failed)",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                ) else Unit
                val rateLimitWindows = report.windows.filter { it.name == "Requests/min" || it.name == "Tokens/min" }
                if (rateLimitWindows.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    rateLimitWindows.forEachIndexed { idx, w ->
                        if (idx > 0) Spacer(Modifier.height(10.dp))
                        ProviderWindowRow(w, showHelp)
                    }
                }
                report.windows.firstOrNull { it.name == "Monthly Budget" }?.let {
                    Spacer(Modifier.height(8.dp))
                    ProviderWindowRow(it, showHelp)
                }
            }
            ProviderType.RATE_LIMIT -> report.windows.forEachIndexed { idx, w ->
                if (idx > 0) Spacer(Modifier.height(10.dp))
                ProviderWindowRow(w, showHelp)
            }
            ProviderType.WINDOW_CREDIT -> {
                if (config.kind == ProviderKind.CONNECTED_API) {
                    // Remote Dashboard: show custom text instead of "no usage data"
                    Text(
                        "Connected to remote dashboard",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else if (useCombinedGauge) {
                    LimitingWindowGauge(report)
                } else if (report.windows.isNotEmpty()) {
                    report.windows.forEachIndexed { idx, w ->
                        if (idx > 0) Spacer(Modifier.height(10.dp))
                        ProviderWindowRow(w, showHelp)
                    }
                } else if (report.remainingPct != null) {
                    FuelBar(report.remainingPct, label = "Overall", showHelp = showHelp)
                } else if (report.reauthRequired) {
                    // The one repair the app cannot do alone: a person
                    // approving a page. Where the flow can run, that is a
                    // button; everywhere else, a plain statement that it
                    // is needed — never a browser opened unasked.
                    ReauthorizeControl(
                        status = report.rawDisplay,
                        onReauthorize = onReauthorize,
                        isReauthorizing = isReauthorizing,
                        reauthResult = reauthResult,
                    )
                } else if (!report.available && report.rawDisplay.isNotBlank()) {
                    // Unavailable with a stated reason (CLI missing, poll
                    // failed) — show the reason, not the generic
                    // empty-state that reads as "unlimited".
                    Text(
                        report.rawDisplay,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    Text("No usage data (unlimited or static)", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                // Sign-in about to lapse while the gauge is still live: keep
                // the reading and offer the button beside it, so re-authing
                // early costs no dark gauge.
                if (report.reauthRequired && report.available) {
                    Spacer(Modifier.height(8.dp))
                    ReauthorizeControl(
                        status = "Sign-in expires soon — re-authorize to keep this gauge live",
                        onReauthorize = onReauthorize,
                        isReauthorizing = isReauthorizing,
                        reauthResult = reauthResult,
                    )
                }
                if (report.creditsTotal != null && report.creditsTotal > 0) {
                    Spacer(Modifier.height(12.dp))
                    ProviderCreditBalance(report, showHelp, boxedCreditBalance)
                }
            }
        }

        // Universal status line: adapters put their honest per-surface status
        // in rawDisplay (e.g. Gemini "50 models" status with no
        // rate headers, OpenRouter spend-only "$1.25 today | $74.25 this
        // month"). Without this line those degraded states render as an empty
        // tile with just the provider name.
        // Skipped under the combined gauge: its "used 5h:3% weekly:98%"
        // repeats the gauge in a second notation.
        if (report.rawDisplay.isNotBlank() && !useCombinedGauge) {
            Spacer(Modifier.height(6.dp))
            Text(
                report.rawDisplay,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        // Outcome of the last swap. The button itself lives in the header row;
        // only its result belongs down here with the card's other detail.
        if (switchStatus != null) {
            Spacer(Modifier.height(6.dp))
            ProviderSwapStatus(switchStatus, onOverride = onSwapAnyway)
        }

        // Gemini: Google exposes no quota/usage API for API keys — limits,
        // billing, and spend live only in AI Studio. Point users there.
        if (config.kind == ProviderKind.GEMINI && showHelp) {
            GeminiStudioLinks()
        }

        // Groq/Mistral(regular key): monitoring itself consumes request quota.
        // Gated by showHelp — this is an educational disclaimer about
        // monitoring mechanics, not data.
        if (showHelp && (config.kind == ProviderKind.GROQ || config.kind == ProviderKind.MISTRAL)) {
            Spacer(Modifier.height(4.dp))
            val effectiveSec = maxOf(config.pollIntervalSeconds, 60)
            val cadence = when {
                effectiveSec < 60 -> "$effectiveSec seconds"
                effectiveSec == 60 -> "1 minute"
                effectiveSec < 3600 -> "${effectiveSec / 60} minutes"
                else -> "${effectiveSec / 3600} hour" + if (effectiveSec > 3600) "s" else ""
            }
            val adminNote = if (config.kind == ProviderKind.MISTRAL) " (regular key; admin keys poll the admin API instead)" else ""
            Text(
                "Rate gauges are read from a chat ping every $cadence that counts against your request quota$adminNote.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * Prepaid credit pool display (DeepSeek-style): prominent remaining balance,
 * no spend-of-budget framing. Mirrors ProviderCreditBalance styling but is
 * dollar-denominated.
 */
/**
 * "Click to re-authorize" — shown only when the report says the account's
 * sign-in lapsed and this surface can run the repair. The browser opens
 * on the click and never before: an unasked-for tab is a worse experience
 * than a stale gauge, and the tile already says what is wrong.
 *
 * Where [onReauthorize] is null (a phone mirroring the desktop) the same
 * facts render as a status line, so the hub still reads "needs re-auth".
 */
@Composable
private fun ReauthorizeControl(
    status: String,
    onReauthorize: (() -> Unit)?,
    isReauthorizing: Boolean,
    reauthResult: String?,
) {
    Column(Modifier.fillMaxWidth()) {
        Text(
            status,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (onReauthorize != null) {
            Spacer(Modifier.height(6.dp))
            if (isReauthorizing) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(6.dp))
                    Text("Waiting for approval…", style = MaterialTheme.typography.labelSmall)
                }
            } else {
                CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides Dp.Unspecified) {
                    FilledTonalButton(
                        onClick = onReauthorize,
                        modifier = Modifier.heightIn(min = 28.dp),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
                    ) {
                        Text("Click to re-authorize", style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
            reauthResult?.let { result ->
                Spacer(Modifier.height(4.dp))
                Text(
                    result,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            Spacer(Modifier.height(4.dp))
            Text(
                "Re-authorize from the desktop dashboard",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun PrepaidCreditBalance(report: ProviderReport) {
    val balance = report.limitDollars ?: 0.0
    val low = balance < 1.0
    val containerColor = if (low) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceVariant
    val contentColor = if (low) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurface
    val subColor = if (low) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurfaceVariant
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(containerColor).padding(12.dp),
    ) {
        Text(formatRoot("$%.2f", balance), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = contentColor)
        Text("credit balance", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, color = subColor)
        report.creditsResetAt?.let { resetAt ->
            Spacer(Modifier.height(4.dp))
            val d = kotlinx.datetime.Instant.fromEpochMilliseconds(resetAt)
                .toLocalDateTime(kotlinx.datetime.TimeZone.currentSystemDefault()).date
            Text(
                "renews $d",
                style = MaterialTheme.typography.bodySmall,
                color = subColor,
            )
        }
    }
}

/**
 * One icon per console page — usage, billing, limits, keys — each opening its
 * page directly. The label is the icon's tooltip and content description, so
 * the row stays compact without the icons becoming a guessing game.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ProviderLinkIcons(kind: ProviderKind) {
    val links = providerLinks(kind)
    if (links.isEmpty()) return
    val uriHandler = LocalUriHandler.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        links.forEach { link ->
            TooltipBox(
                positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above),
                tooltip = { PlainTooltip { Text(link.label) } },
                state = rememberTooltipState(),
            ) {
                Icon(
                    imageVector = link.icon,
                    contentDescription = link.label,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .clickable { uriHandler.openUri(link.url) }
                        .padding(4.dp)
                        .size(18.dp),
                )
            }
        }
    }
}

private class ProviderLink(val label: String, val url: String, val icon: ImageVector)

/** All useful console links per provider — usage, billing, limits, keys. */
private fun providerLinks(kind: ProviderKind): List<ProviderLink> = when (kind) {
    // No console to link to — the endpoint is wherever the user runs it.
    ProviderKind.OPENAI_COMPATIBLE -> emptyList()
    ProviderKind.QWEN_TOKEN_PLAN -> listOf(
        ProviderLink("Token Plan usage", "https://home.qwencloud.com/billing/subscription/token-plan-individual", Icons.Default.DataUsage),
    )
    ProviderKind.ZAI -> listOf(
        ProviderLink("Usage gauge", "https://z.ai/manage-apikey/coding-plan/personal/usage", Icons.Default.DataUsage),
        ProviderLink("Billing & credits", "https://z.ai/manage-apikey/billing", Icons.Default.CreditCard),
        ProviderLink("Rate limits", "https://z.ai/manage-apikey/rate-limits", Icons.Default.Speed),
    )
    ProviderKind.LETTA_CLOUD -> listOf(
        ProviderLink("Usage dashboard", "https://platform.letta.com/settings/organization/usage", Icons.Default.DataUsage),
    )
    ProviderKind.OPENAI -> listOf(
        ProviderLink("Credit balance & billing", "https://platform.openai.com/settings/organization/billing", Icons.Default.CreditCard),
        ProviderLink("Usage", "https://platform.openai.com/usage", Icons.Default.DataUsage),
        ProviderLink("API keys", "https://platform.openai.com/api-keys", Icons.Default.Key),
        ProviderLink("Admin keys (for spend tracking)", "https://platform.openai.com/settings/organization/admin-keys", Icons.Default.AdminPanelSettings),
    )
    ProviderKind.ANTHROPIC -> listOf(
        ProviderLink("Billing", "https://console.anthropic.com/settings/billing", Icons.Default.CreditCard),
        ProviderLink("Usage", "https://console.anthropic.com/settings/usage", Icons.Default.DataUsage),
        ProviderLink("API keys", "https://console.anthropic.com/settings/keys", Icons.Default.Key),
    )
    ProviderKind.DEEPSEEK -> listOf(
        ProviderLink("Usage & balance", "https://platform.deepseek.com/usage", Icons.Default.DataUsage),
        ProviderLink("API keys", "https://platform.deepseek.com/api_keys", Icons.Default.Key),
        ProviderLink("Top up", "https://platform.deepseek.com/topup", Icons.Default.AddCard),
    )
    ProviderKind.GROQ -> listOf(
        ProviderLink("Rate limits", "https://console.groq.com/settings/limits", Icons.Default.Speed),
        ProviderLink("API keys", "https://console.groq.com/keys", Icons.Default.Key),
    )
    ProviderKind.MISTRAL -> listOf(
        ProviderLink("Usage", "https://console.mistral.ai/usage", Icons.Default.DataUsage),
        ProviderLink("API keys", "https://console.mistral.ai/api-keys", Icons.Default.Key),
    )
    ProviderKind.OPENROUTER -> listOf(
        ProviderLink("Balance & credits", "https://openrouter.ai/credits", Icons.Default.CreditCard),
        ProviderLink("API keys", "https://openrouter.ai/settings/keys", Icons.Default.Key),
        ProviderLink("Activity log", "https://openrouter.ai/activity", Icons.Default.History),
    )
    ProviderKind.XAI -> listOf(
        ProviderLink("Usage explorer", "https://console.x.ai/team/default/usage", Icons.Default.DataUsage),
        ProviderLink("Billing & credits", "https://console.x.ai/team/default/billing", Icons.Default.CreditCard),
        ProviderLink("API keys", "https://console.x.ai/team/default/api-keys", Icons.Default.Key),
    )
    ProviderKind.QWEN -> listOf(
        ProviderLink("Model Studio console", "https://bailian.console.aliyun.com/", Icons.AutoMirrored.Filled.OpenInNew),
    )
    ProviderKind.TOGETHER -> listOf(
        ProviderLink("Billing", "https://api.together.ai/settings/organization/~current/billing", Icons.Default.CreditCard),
        ProviderLink("API keys", "https://api.together.ai/settings/api-keys", Icons.Default.Key),
    )
    ProviderKind.CLAUDE_CODE -> listOf(
        ProviderLink("Plan usage & limits", "https://claude.ai/settings/usage", Icons.Default.DataUsage),
        ProviderLink("Manage subscription", "https://claude.ai/settings/billing", Icons.Default.CardMembership),
    )
    ProviderKind.CODEX -> listOf(
        ProviderLink("ChatGPT plan", "https://chatgpt.com/", Icons.Default.CardMembership),
    )
    ProviderKind.GEMINI, ProviderKind.JUNIE, ProviderKind.CONNECTED_API -> emptyList()
}

/** Clickable links to the AI Studio pages where Gemini limits/billing live. */
@Composable
private fun GeminiStudioLinks() {
    val uriHandler = LocalUriHandler.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            "Limits, billing & spend live in AI Studio:",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.width(8.dp))
        Text(
            "rate limits",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                textDecoration = TextDecoration.Underline,
                modifier = Modifier.clickable { uriHandler.openUri("https://aistudio.google.com/rate-limit") },
        )
        Text(" · ", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(
            "billing",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                textDecoration = TextDecoration.Underline,
                modifier = Modifier.clickable { uriHandler.openUri("https://aistudio.google.com/billing") },
        )
        Text(" · ", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(
            "usage",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                textDecoration = TextDecoration.Underline,
                modifier = Modifier.clickable { uriHandler.openUri("https://aistudio.google.com/usage") },
        )
    }
}

@Composable
private fun ProviderWindowRow(window: ReportWindow, showHelp: Boolean) {
    Column(modifier = Modifier.fillMaxWidth()) {
        // Fuel bar row
        window.remainingPct?.let { FuelBar(it, compact = true, label = window.name, showHelp = showHelp) } ?: Text(
            "—", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        // Timer row (below fuel bar)
        window.resetsAt?.let { resetTime ->
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                TimerBar(
                    resetsAt = resetTime,
                    windowMs = (window.windowHours * 3_600_000).toLong(),
                    modifier = Modifier.weight(1f),
                )
                if (window.resetEstimated) {
                    Spacer(Modifier.width(4.dp))
                    Icon(
                        imageVector = Icons.Default.Warning,
                contentDescription = "Estimated timer",
                tint = Color(0xFFFFC107),
                modifier = Modifier.size(14.dp),
                    )
                }
            }
            if (window.resetEstimated && showHelp) {
                Text(
                    "Timer estimated — provider did not return a reset value. This may indicate the window resets on next request or a connectivity issue.",
                style = MaterialTheme.typography.labelSmall,
                color = Color(0xFFFFC107),
                modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
    }
}

@Composable
private fun ProviderCreditBalance(report: ProviderReport, showHelp: Boolean, boxed: Boolean) {
    val criticallyLow = report.creditsTotal != null && report.creditsTotal < 1000
    val containerColor = if (criticallyLow) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceVariant
    val contentColor = if (criticallyLow) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurface
    val subColor = if (criticallyLow) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurfaceVariant
    val modifier = if (boxed) {
        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(containerColor).padding(12.dp)
    } else {
        Modifier.fillMaxWidth().padding(12.dp)
    }

    Column(modifier) {
        if (boxed) {
            Text(formatCredits(report.creditsTotal), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = contentColor)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("credits remaining", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, color = subColor)
                if (showHelp) {
                    Spacer(Modifier.width(4.dp))
                    HelpIcon("Your purchased credits.")
                }
            }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(formatCredits(report.creditsTotal), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = contentColor)
                if (showHelp) {
                    Spacer(Modifier.width(4.dp))
                    HelpIcon("Your purchased credits.")
                }
            }
            Text("credits remaining", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, color = subColor)
        }
        if (report.creditsUsed != null && report.creditsLimit != null) {
            Spacer(Modifier.height(6.dp))
            val overLimit = report.creditsUsed > report.creditsLimit
            Text(
                if (overLimit) "${formatCredits(report.creditsUsed)} used (${formatCredits(report.creditsLimit)} included monthly, rest pay-as-you-go)"
                else "${formatCredits(report.creditsUsed)} / ${formatCredits(report.creditsLimit)} used this month",
                style = MaterialTheme.typography.bodyMedium,
                color = subColor,
            )
        }
        report.creditsResetAt?.let { resetAt ->
            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Quota resets ", style = MaterialTheme.typography.bodyMedium, color = subColor)
            }
            TimerBar(
                resetsAt = resetAt,
                windowMs = 2_592_000_000L, // 30 days default
            )
        }
    }
}

/**
 * Formats an integer with thousands separators (e.g., 1234567 → "1,234,567").
 * Pure-Kotlin (no java.text dependency) for commonMain compatibility.
 */
private fun formatCredits(n: Int?): String {
    if (n == null) return "—"
    val s = n.toString()
    return buildString {
        val len = s.length
        for (i in s.indices) {
            if (i > 0 && (len - i) % 3 == 0) append(',')
            append(s[i])
        }
    }
}

/**
 * "Still waiting for a reading" — a spinner rather than a bare line of text,
 * so an empty tile is visibly *pending* instead of looking broken or blank.
 */
@Composable
private fun ProviderConnecting() {
    Row(verticalAlignment = Alignment.CenterVertically) {
        CircularProgressIndicator(
            modifier = Modifier.size(14.dp),
                strokeWidth = 2.dp,
        )
        Spacer(Modifier.width(8.dp))
        Text(
            "Connecting\u2026",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
