package com.angussoftware.fueldashboard.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Identifies which provider adapter implementation to use.
 * Stored in settings as a discriminator.
 */
@Serializable
enum class ProviderCategory(val label: String) {
    LLM_PROVIDER("LLM Providers"),
    AGENT_BACKEND("Agent Backend"),
}

enum class ProviderKind(
    val displayName: String,
    val category: ProviderCategory,
    /** True when the provider reads credentials from the desktop filesystem. */
    val desktopOnly: Boolean = false,
) {
    ZAI("z.ai", ProviderCategory.LLM_PROVIDER),
    LETTA_CLOUD("Letta Cloud", ProviderCategory.LLM_PROVIDER),
    OPENAI("OpenAI", ProviderCategory.LLM_PROVIDER),
    ANTHROPIC("Anthropic", ProviderCategory.LLM_PROVIDER),
    DEEPSEEK("DeepSeek", ProviderCategory.LLM_PROVIDER),
    GROQ("Groq", ProviderCategory.LLM_PROVIDER),
    MISTRAL("Mistral AI", ProviderCategory.LLM_PROVIDER),
    OPENROUTER("OpenRouter", ProviderCategory.LLM_PROVIDER),
    GEMINI("Google Gemini", ProviderCategory.LLM_PROVIDER),
    XAI("xAI", ProviderCategory.LLM_PROVIDER),
    QWEN("Qwen (DashScope)", ProviderCategory.LLM_PROVIDER),
    TOGETHER("Together AI", ProviderCategory.LLM_PROVIDER),
    JUNIE("Junie", ProviderCategory.LLM_PROVIDER),
    CLAUDE_CODE("Claude Code (plan)", ProviderCategory.LLM_PROVIDER, desktopOnly = true),
    CODEX("Codex (ChatGPT plan)", ProviderCategory.LLM_PROVIDER, desktopOnly = true),
    OPENAI_COMPATIBLE("OpenAI-compatible", ProviderCategory.LLM_PROVIDER),
    QWEN_TOKEN_PLAN("Qwen Token Plan (console)", ProviderCategory.LLM_PROVIDER, desktopOnly = true),
    CONNECTED_API("Remote Dashboard", ProviderCategory.AGENT_BACKEND),
}

/**
 * Configuration for a single provider instance.
 *
 * Each entry in the settings "providers" list is one of these.
 * Multiple providers can be configured simultaneously — the dashboard shows a section for each.
 */
@Serializable
data class ProviderConfig(
    val id: String,
    val kind: ProviderKind,
    val apiKey: String = "",
    val serverUrl: String = "",
    val displayName: String = "",
    val monthlyBudgetUsd: Double = 0.0,
    /** How often this provider is polled, in seconds. Default 60. */
    val pollIntervalSeconds: Int = 60,
    /**
     * Display-only: no local polling. Set when this provider was imported
     * via settings sync alongside a Remote Dashboard (CONNECTED_API)
     * provider — the phone would otherwise re-poll every account the
     * desktop already polls 24/7, doubling quota burn against the same
     * accounts. Tiles hydrate from the remote /dashboard snapshot instead.
     * Cleared when the Remote Dashboard is removed or the provider is
     * edited (explicit user intent to poll locally). Defaults false and is
     * omitted from QR sync payloads when false (encodeDefaults=false).
     */
    val dormant: Boolean = false,
    /**
     * Opt-in: the command that makes THIS provider the active one.
     *
     * Direction matters and is the opposite of what it looks like at first
     * glance. This is not "what to run when I run dry" — it is "how to switch
     * TO me". That reading is what lets one field serve both callers:
     *
     *  - the manual button on this provider's card means "swap to this one",
     *    which is simply running this command;
     *  - the automatic trigger, when some OTHER provider runs dry, runs the
     *    command belonging to whichever provider it is moving to.
     *
     * It also matches how such tools are actually invoked — the target is the
     * argument (`my-switch backup`, `my-switch primary`), so the command and
     * the provider it names are naturally paired.
     *
     * Blank (the default) disables it entirely, so no existing install gains
     * behaviour by upgrading. This is the only setting here that can change
     * the state of the machine, so it is never enabled by default, never
     * inferred, and the outcome of every run is recorded in the decision log.
     *
     * Split on whitespace and executed directly, with no shell, so
     * `my-script --provider backup` works while pipes, redirects and globs do
     * not. Point it at a script if you need those. Desktop only.
     */
    val activateCommand: String = "",
    /**
     * Remaining-percent threshold at which work should move OFF this provider.
     * 0 disables.
     *
     * Note the asymmetry with [activateCommand], which is deliberate: this
     * says when to leave, that says how to arrive. When this provider falls
     * below the threshold the trigger runs a *different* provider's
     * [activateCommand] — the healthiest one that reports a known level and
     * has more left than this one. A provider whose level is unknown is never
     * a candidate, so an unreadable gauge cannot be mistaken for a full tank.
     *
     * Guarded by agreement across polls, a fire-once-per-excursion rule, a
     * cooldown and the fleet-idle gate — see
     * [com.angussoftware.fueldashboard.engine.SwitchCommandTrigger].
     */
    val swapAwayBelowPct: Int = 0,
    /**
     * Which Claude Code configuration directory this provider reads, for
     * [ProviderKind.CLAUDE_CODE] only. Blank means `~/.claude` — the single
     * account Claude Code uses when `CLAUDE_CONFIG_DIR` is unset, which is
     * exactly the behaviour every existing install already has.
     *
     * This field is what makes more than one Claude subscription visible at
     * once. Without it every CLAUDE_CODE provider reads the same
     * `~/.claude/.credentials.json`, so a second account renders a duplicate
     * of the first gauge rather than its own.
     *
     * It names a DIRECTORY, not a credentials file, because everything this
     * app reads about an account lives in the same directory and must agree:
     * `.credentials.json` for the token, `sessions/` for the idle gate, and
     * `settings.json` for the routing sensor. Pointing the token at one
     * account while the session registry answered for another is how a swap
     * gets cleared by the wrong fleet.
     *
     * Never accepted from a synced payload — see the strip in
     * `FuelViewModel.applySyncedSettings` and `EmbeddedServer`'s /sync. An
     * imported value is an arbitrary local path whose contents this machine
     * would read and then send as a bearer token, which is the same hazard as
     * an imported `file:` credential reference.
     *
     * Desktop only; mobile has no access to these files either way.
     */
    val claudeConfigDir: String = "",
    /**
     * Which Codex configuration directory this provider reads, for
     * [ProviderKind.CODEX] only. Blank means the default `~/.codex`.
     * Desktop only; the directory is never accepted from settings sync.
     */
    val codexConfigDir: String = "",
) {
    /**
     * Resolved display name: custom name > provider's default.
     */
    fun resolvedDisplayName(): String =
        displayName.ifBlank { "${kind.displayName}" }

    /**
     * Server URL or default per provider kind.
     */
    fun resolvedServerUrl(): String = when (kind) {
        ProviderKind.ZAI -> serverUrl.ifBlank { "https://api.z.ai" }
        ProviderKind.LETTA_CLOUD -> serverUrl.ifBlank { "https://api.letta.com" }
        ProviderKind.OPENAI -> serverUrl.ifBlank { "https://api.openai.com" }
        ProviderKind.ANTHROPIC -> serverUrl.ifBlank { "https://api.anthropic.com" }
        ProviderKind.DEEPSEEK -> serverUrl.ifBlank { "https://api.deepseek.com" }
        ProviderKind.GROQ -> serverUrl.ifBlank { "https://api.groq.com/openai" }
        ProviderKind.MISTRAL -> serverUrl.ifBlank { "https://api.mistral.ai" }
        ProviderKind.OPENROUTER -> serverUrl.ifBlank { "https://openrouter.ai/api" }
        ProviderKind.GEMINI -> serverUrl.ifBlank { "https://generativelanguage.googleapis.com" }
        ProviderKind.XAI -> serverUrl.ifBlank { "https://api.x.ai" }
        ProviderKind.QWEN -> serverUrl.ifBlank { "https://dashscope.aliyuncs.com/api" }
        ProviderKind.TOGETHER -> serverUrl.ifBlank { "https://api.together.xyz" }
        ProviderKind.JUNIE -> ""
        ProviderKind.CLAUDE_CODE -> serverUrl.ifBlank { "https://api.anthropic.com" }
        ProviderKind.CODEX -> serverUrl.ifBlank { "https://chatgpt.com" }
        ProviderKind.QWEN_TOKEN_PLAN -> ""
        ProviderKind.OPENAI_COMPATIBLE -> serverUrl
        ProviderKind.CONNECTED_API -> serverUrl.ifBlank { "http://127.0.0.1:8322" }
    }

    /**
     * True if this config has enough info to poll.
     * Most providers need an API key. CONNECTED_API needs a server URL.
     */
    val isConfigured: Boolean
        get() = when (kind) {
            ProviderKind.OPENAI_COMPATIBLE ->
                // A compatible endpoint is only real once both halves are
                // set: the base URL IS the provider identity (no default
                // exists to fall back on) and the key gates the probe.
                apiKey.isNotBlank() && serverUrl.isNotBlank()
            // Authenticates with the qwencloud CLI's local login — there is
            // no key to paste; the poll itself reports login state.
            ProviderKind.QWEN_TOKEN_PLAN -> true
            ProviderKind.CONNECTED_API -> resolvedServerUrl().isNotBlank()
            ProviderKind.JUNIE -> true
            // Authenticates with the OAuth token Claude Code already stores
            // locally — there is no key to paste, so adding it is enough.
            // A blank claudeConfigDir is not unconfigured: it is the default
            // account at ~/.claude, which is what a single-subscription
            // install has always used.
            ProviderKind.CLAUDE_CODE -> true
            // Authenticates with the Codex CLI's local auth.json; no API key
            // or refresh-token operation belongs to this provider.
            ProviderKind.CODEX -> true
            else -> apiKey.isNotBlank()
        }
}

val ProviderKind.supportsMonthlyBudget: Boolean
    get() = this == ProviderKind.OPENAI || this == ProviderKind.ANTHROPIC || this == ProviderKind.MISTRAL ||
        this == ProviderKind.OPENROUTER || this == ProviderKind.QWEN || this == ProviderKind.TOGETHER

/**
 * Serializable settings wrapper for multi-provider storage.
 *
 * The providers list is serialized as JSON and stored in a single settings key.
 */
@Serializable
data class MultiProviderSettings(
    @SerialName("providers")
    val providers: List<ProviderConfig> = emptyList(),
) {
    val hasConfiguredProvider: Boolean get() = providers.any { it.isConfigured }
    val hasAnyConfig: Boolean get() = hasConfiguredProvider
}
