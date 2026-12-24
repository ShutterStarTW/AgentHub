package com.shutterstar.agenthub

data class CodingAgent(
    val id: String,
    val name: String,
    val command: String,
    val versionArgs: String = "--version",
    val installHint: String,
    val updateHint: String,
    val uninstallHint: String = "",
    /** Windows-specific install command; falls back to [installHint] if blank. */
    val installHintWindows: String = "",
    /** Windows-specific uninstall command; falls back to [uninstallHint] if blank. */
    val uninstallHintWindows: String = "",
    /** Windows-specific update command; falls back to [updateHint] if blank. */
    val updateHintWindows: String = "",
    /**
     * PowerShell step appended after [updateHint] on Windows (native mode) when an update is run
     * from Settings. [updateHint] itself stays a plain `npm update ... <pkg>` command because its
     * last token is parsed as the package name by the outdated-checks.
     */
    val postUpdateHintWindows: String = "",
    /**
     * Where the newest published version is looked up (`npm:pkg`, `pypi:pkg`, `github:owner/repo`).
     * Blank → derived from an npm/pip [updateHint]; agents with neither can't be update-checked.
     * Needed whenever the [updateHint] isn't a package-manager command, or the agent is commonly
     * installed some other way (e.g. Claude Code's native installer).
     */
    val versionSource: String = "",
    /**
     * The native install keeps itself current and its `--version` output is not comparable with the
     * registry package (Junie: product 26.x + build 3579.x vs npm 3110.x). The registry comparison is
     * skipped for it → `?`; an npm-managed copy is still checked through npm's own `outdated` report.
     */
    val selfUpdating: Boolean = false,
    /**
     * The npm/pip package can be newer than the binary that actually runs (Grok's npm launcher prefers an older
     * copy in `~/.grok/bin`), so `<command> --version` is compared even for a package-manager install.
     */
    val versionFromBinary: Boolean = false,
    val provider: String = "",
    val url: String,
    val devUrl: String = "",
    /**
     * Overrides the favicon resource lookup key (file name without extension under
     * `/favicons/`). Use when the [url] host shares a root domain with another agent
     * (e.g. several GitHub-hosted agents collapse to `github.com`) and a distinct
     * brand icon is needed. Falls back to the URL root domain when blank.
     */
    val faviconKey: String = "",
    /** No native Windows install path (WSL-only or unsupported) → hidden from the UI on Windows. */
    val unsupportedOnWindows: Boolean = false,
    /**
     * Optional flags added when the agent is launched interactively (never for detection/version
     * checks), but only if the installed CLI lists them in `--help` — see [LaunchFlags].
     */
    val launchFlags: List<String> = emptyList(),
) {
    // In WSL mode the effective platform is Linux: the plain (Unix) hints apply, which also
    // avoids double-wrapping the `wsl bash -c ...` style installHintWindows entries.
    val platformInstallHint: String get() =
        installCommand(WslSupport.isActive())

    internal fun installCommand(useWsl: Boolean): String =
        if (OsDetector.isWindows() && !useWsl && installHintWindows.isNotBlank()) installHintWindows else installHint

    val resolvedVersionSource: VersionSource? get() =
        VersionSource.parse(versionSource) ?: VersionSource.derive(updateHint)

    val platformUpdateHint: String get() =
        updateCommand(WslSupport.isActive())

    internal fun updateCommand(useWsl: Boolean): String {
        val base = baseUpdateCommand(useWsl)
        return if (OsDetector.isWindows() && !useWsl && postUpdateHintWindows.isNotBlank() && base.isNotBlank()) {
            "$base; $postUpdateHintWindows"
        } else {
            base
        }
    }

    /** [updateCommand] without the post step: the helper scripts read the package name from its last token. */
    internal fun baseUpdateCommand(useWsl: Boolean): String =
        if (OsDetector.isWindows() && !useWsl && updateHintWindows.isNotBlank()) updateHintWindows else updateHint

    val platformUninstallHint: String get() =
        uninstallCommand(WslSupport.isActive())

    internal fun uninstallCommand(useWsl: Boolean): String =
        if (OsDetector.isWindows() && !useWsl && uninstallHintWindows.isNotBlank()) uninstallHintWindows else uninstallHint
}

object CodingAgents {
    /**
     * Agents enabled by default on a fresh install (in addition to any detected-installed agents).
     * Picked as the 10 most widely used CLI coding agents.
     */
    val defaultActiveIds: List<String> = listOf(
        "claude", "codex", "copilot", "cursor", "aider",
        "grok", "qwen", "goose", "opencode", "cline",
    )

    // On Windows (native mode), hide agents with no native Windows install (WSL-only /
    // unsupported): a binary installed inside WSL is invisible to the Windows-native detection
    // (`where`) and launch. In WSL mode everything runs inside the distro, so the full list applies.
    fun available(): List<CodingAgent> =
        if (OsDetector.isWindows() && !WslSupport.isActive()) all.filterNot { it.unsupportedOnWindows } else all

    /** Agents + companion tools — the full set covered by detection / check / update-all. */
    fun detectable(): List<CodingAgent> = available() + CompanionTools.available()

    /** The built-in agent with [id], or null (companion tools are not agents). */
    fun byId(id: String): CodingAgent? = all.firstOrNull { it.id == id }

    val all: List<CodingAgent> = listOf(
        CodingAgent(
            id = "aider",
            name = "Aider",
            command = "aider",
            installHint = "pip install aider-install && aider-install",
            updateHint = "uv tool upgrade aider-chat || pipx upgrade aider-chat",
            versionSource = "pypi:aider-chat",
            uninstallHint = "uv tool uninstall aider-chat || pipx uninstall aider-chat || pip uninstall -y aider-chat; pip uninstall -y aider-install",
            provider = "Aider AI",
            url = "https://aider.chat",
            devUrl = "https://github.com/Aider-AI/aider",
        ),
        CodingAgent(
            id = "amp",
            name = "Amp",
            command = "amp",
            installHint = "npm install -g @ampcode/cli",
            updateHint = "npm update --quiet --no-fund -g @ampcode/cli",
            uninstallHint = "npm uninstall -g @ampcode/cli",
            provider = "Sourcegraph",
            url = "https://ampcode.com",
        ),
        CodingAgent(
            id = "antigravity",
            name = "Antigravity CLI",
            command = "agy",
            installHint = "curl -fsSL https://antigravity.google/cli/install.sh | bash",
            updateHint = "agy update",
            versionSource = "github:google-antigravity/antigravity-cli",
            uninstallHint = "rm -f ~/.local/bin/agy",
            installHintWindows = "irm https://antigravity.google/cli/install.ps1 | iex",
            uninstallHintWindows = "Remove-Item -Recurse -Force \"\$env:LOCALAPPDATA\\agy\" -ErrorAction SilentlyContinue",
            provider = "Google",
            url = "https://antigravity.google/product/antigravity-cli",
            devUrl = "https://github.com/google-antigravity/antigravity-cli",
        ),
        CodingAgent(
            id = "auggie",
            name = "Auggie",
            command = "auggie",
            installHint = "npm install -g @augmentcode/auggie",
            updateHint = "npm update --quiet --no-fund -g @augmentcode/auggie",
            uninstallHint = "npm uninstall -g @augmentcode/auggie",
            provider = "Augment",
            url = "https://www.augmentcode.com/product/cli",
            devUrl = "https://github.com/augmentcode/auggie",
        ),
        CodingAgent(
            id = "autohand",
            name = "Autohand Code",
            command = "autohand",
            installHint = "npm install -g autohand-cli",
            updateHint = "npm update --quiet --no-fund -g autohand-cli",
            uninstallHint = "npm uninstall -g autohand-cli",
            provider = "Autohand",
            url = "https://autohand.ai/cli/",
            devUrl = "https://github.com/autohandai/code-cli",
        ),
        CodingAgent(
            id = "claude",
            name = "Claude Code",
            command = "claude",
            installHint = "npm install -g @anthropic-ai/claude-code",
            // `claude update` handles both the native installer (the default) and npm-global installs;
            // the version source is explicit because the hint is no longer an npm command.
            updateHint = "claude update",
            versionSource = "npm:@anthropic-ai/claude-code",
            uninstallHint = "npm uninstall -g @anthropic-ai/claude-code",
            provider = "Anthropic",
            url = "https://claude.com/product/claude-code",
            devUrl = "https://github.com/anthropics/claude-code",
        ),
        CodingAgent(
            id = "cline",
            name = "Cline",
            command = "cline",
            installHint = "npm install -g cline",
            updateHint = "npm update --quiet --no-fund -g cline",
            uninstallHint = "npm uninstall -g cline",
            provider = "Cline",
            url = "https://cline.bot/cli",
            devUrl = "https://github.com/cline/cline",
        ),
        CodingAgent(
            id = "codebuddy",
            name = "CodeBuddy",
            command = "codebuddy",
            installHint = "npm install -g @tencent-ai/codebuddy-code",
            updateHint = "npm update --quiet --no-fund -g @tencent-ai/codebuddy-code",
            uninstallHint = "npm uninstall -g @tencent-ai/codebuddy-code",
            provider = "Tencent",
            url = "https://www.codebuddy.ai",
            devUrl = "https://cnb.cool/codebuddy/codebuddy-code",
        ),
        CodingAgent(
            id = "codebuff",
            name = "Codebuff",
            command = "codebuff",
            installHint = "npm install -g codebuff",
            updateHint = "npm update --quiet --no-fund -g codebuff",
            uninstallHint = "npm uninstall -g codebuff",
            provider = "Codebuff",
            url = "https://www.codebuff.com",
            devUrl = "https://github.com/CodebuffAI/codebuff",
        ),
        CodingAgent(
            id = "codewhale",
            name = "CodeWhale",
            command = "codewhale",
            installHint = "npm install -g codewhale",
            updateHint = "npm update --quiet --no-fund -g codewhale",
            uninstallHint = "npm uninstall -g codewhale",
            provider = "CodeWhale",
            url = "https://codewhale.net",
            devUrl = "https://github.com/codewhale-hq/Codewhale",
        ),
        CodingAgent(
            id = "codex",
            name = "Codex CLI",
            command = "codex",
            installHint = "npm install -g @openai/codex",
            updateHint = "npm update --quiet --no-fund -g @openai/codex",
            uninstallHint = "npm uninstall -g @openai/codex",
            provider = "OpenAI",
            url = "https://openai.com/codex",
            devUrl = "https://github.com/openai/codex",
            // The IDE terminal runs inside a host Job Object, so codex >= 0.157 fails to detach its
            // background app-server ("host Job Object prevents daemon detachment"). --no-alt-screen:
            // in alt-screen mode the TUI enables mouse tracking and the IDE terminal's mouse reports
            // leak into the input box as "[MC..." garbage.
            // Verified 2026-10-02 on 0.160.0: without --no-daemon the IDE terminal flickers (many
            // console windows open/close), so it is still needed.
            launchFlags = listOf("--no-daemon", "--no-alt-screen"),
        ),
        CodingAgent(
            id = "commandcode",
            name = "Command Code",
            command = "cmd",
            installHint = "npm install -g command-code",
            updateHint = "npm update --quiet --no-fund -g command-code",
            uninstallHint = "npm uninstall -g command-code",
            provider = "Command Code",
            url = "https://commandcode.ai",
            devUrl = "https://github.com/CommandCodeAI/command-code",
            unsupportedOnWindows = true, // launch command is `cmd`, which collides with Windows cmd.exe
        ),
        CodingAgent(
            id = "continue",
            name = "Continue CLI",
            command = "cn",
            installHint = "npm install -g @continuedev/cli",
            updateHint = "npm update --quiet --no-fund -g @continuedev/cli",
            uninstallHint = "npm uninstall -g @continuedev/cli",
            provider = "Continue",
            url = "https://continue.dev",
            devUrl = "https://github.com/continuedev/continue",
        ),
        CodingAgent(
            id = "copilot",
            name = "Copilot CLI",
            command = "copilot",
            installHint = "npm install -g @github/copilot",
            updateHint = "npm update --quiet --no-fund -g @github/copilot",
            uninstallHint = "npm uninstall -g @github/copilot",
            provider = "GitHub",
            url = "https://github.com/features/copilot/cli",
            devUrl = "https://github.com/github/copilot-cli",
            faviconKey = "copilot",
        ),
        CodingAgent(
            id = "crush",
            name = "Crush",
            command = "crush",
            installHint = "npm install -g @charmland/crush",
            updateHint = "npm update --quiet --no-fund -g @charmland/crush",
            uninstallHint = "npm uninstall -g @charmland/crush",
            provider = "Charm",
            url = "https://charm.land/",
            devUrl = "https://github.com/charmbracelet/crush",
        ),
        CodingAgent(
            id = "cursor",
            name = "Cursor CLI",
            command = "cursor-agent",
            installHint = "curl https://cursor.com/install -fsS | bash",
            updateHint = "cursor-agent update",
            uninstallHint = "rm -f ~/.local/bin/cursor-agent ~/.local/bin/agent && rm -rf ~/.local/share/cursor-agent",
            installHintWindows = "irm 'https://cursor.com/install?win32=true' | iex",
            // Windows installer puts everything under %LOCALAPPDATA%\cursor-agent (not ~/.local/bin like Unix).
            uninstallHintWindows = "Remove-Item -Recurse -Force \"\$env:LOCALAPPDATA\\cursor-agent\" -ErrorAction SilentlyContinue",
            provider = "Cursor",
            url = "https://cursor.com/cli",
        ),
        CodingAgent(
            id = "devin",
            name = "Devin",
            command = "devin",
            installHint = "npm install -g devin",
            updateHint = "npm update --quiet --no-fund -g devin",
            uninstallHint = "npm uninstall -g devin",
            provider = "Cognition",
            url = "https://devin.ai/cli",
        ),
        CodingAgent(
            id = "droid",
            name = "Droid",
            command = "droid",
            installHint = "npm install -g droid",
            updateHint = "npm update --quiet --no-fund -g droid",
            uninstallHint = "npm uninstall -g droid",
            provider = "Factory AI",
            url = "https://factory.com/product/ide",
            devUrl = "https://github.com/Factory-AI/factory",
        ),
        CodingAgent(
            id = "forge",
            name = "ForgeCode",
            command = "forge",
            installHint = "npm install -g forgecode",
            updateHint = "npm update --quiet --no-fund -g forgecode",
            // npm lags behind the releases; an npm-managed copy is still judged by npm's own report.
            versionSource = "github:tailcallhq/forgecode",
            uninstallHint = "npm uninstall -g forgecode",
            provider = "Antinomy",
            url = "https://forgecode.dev",
            devUrl = "https://github.com/tailcallhq/forgecode",
        ),
        CodingAgent(
            id = "freebuff",
            name = "Freebuff",
            command = "freebuff",
            installHint = "npm install -g freebuff",
            updateHint = "npm update --quiet --no-fund -g freebuff",
            uninstallHint = "npm uninstall -g freebuff",
            provider = "Codebuff",
            url = "https://freebuff.com/cli",
            devUrl = "https://github.com/CodebuffAI/freebuff",
        ),
        CodingAgent(
            id = "goose",
            name = "Goose CLI",
            command = "goose",
            installHint = "curl -fsSL https://github.com/aaif-goose/goose/releases/download/stable/download_cli.sh | bash",
            updateHint = "goose update",
            versionSource = "github:aaif-goose/goose",
            uninstallHint = "brew uninstall block-goose-cli 2>/dev/null || rm -f ~/.local/bin/goose",
            // No download_cli.ps1 exists (404); fetch the native Windows CLI zip, extract, and add it to PATH.
            installHintWindows = "Invoke-WebRequest 'https://github.com/aaif-goose/goose/releases/download/stable/goose-x86_64-pc-windows-msvc.zip' -OutFile \"\$env:TEMP\\goose.zip\"; Expand-Archive -Force \"\$env:TEMP\\goose.zip\" \"\$env:LOCALAPPDATA\\goose\"; \$p=[Environment]::GetEnvironmentVariable('Path','User'); if(\$p -notlike '*goose\\goose-package*'){[Environment]::SetEnvironmentVariable('Path',\"\$env:LOCALAPPDATA\\goose\\goose-package;\$p\",'User')}",
            uninstallHintWindows = "Remove-Item -Recurse -Force \"\$env:LOCALAPPDATA\\goose\" -ErrorAction SilentlyContinue",
            provider = "Block",
            url = "https://goose-docs.ai",
            devUrl = "https://github.com/aaif-goose/goose",
        ),
        CodingAgent(
            id = "grok",
            name = "Grok Build",
            command = "grok",
            installHint = "npm install -g @xai-official/grok",
            // Not `npm update`: it leaves a stale ~/.grok/bin binary in charge; `grok update` replaces what runs.
            updateHint = "grok update",
            versionSource = "npm:@xai-official/grok",
            versionFromBinary = true,
            uninstallHint = "npm uninstall -g @xai-official/grok",
            provider = "xAI",
            url = "https://x.ai/build",
            devUrl = "https://github.com/xai-org/grok-build",
        ),
        CodingAgent(
            id = "hermes",
            name = "Hermes Agent",
            command = "hermes",
            installHint = "curl -fsSL https://hermes-agent.nousresearch.com/install.sh | bash",
            updateHint = "hermes update",
            versionSource = "github:NousResearch/hermes-agent",
            uninstallHint = "hermes uninstall",
            installHintWindows = "irm https://hermes-agent.nousresearch.com/install.ps1 | iex",
            provider = "Nous Research",
            url = "https://hermes-agent.nousresearch.com",
            devUrl = "https://github.com/NousResearch/hermes-agent",
        ),
        CodingAgent(
            id = "junie",
            name = "Junie CLI",
            command = "junie",
            installHint = "curl -fsSL https://junie.jetbrains.com/install.sh | bash",
            // Only runs for an npm-managed copy (the native install self-updates and reports `?`).
            updateHint = "npm update --quiet --no-fund -g @jetbrains/junie",
            // The npm step also removes a copy installed with the 1.3.3 npm hint; harmless when absent.
            uninstallHint = "npm uninstall -g @jetbrains/junie; rm -f ~/.local/bin/junie; rm -rf ~/.local/share/junie",
            installHintWindows = "irm https://junie.jetbrains.com/install.ps1 | iex",
            uninstallHintWindows = "npm uninstall -g @jetbrains/junie; Remove-Item -Force \"\$env:USERPROFILE\\.local\\bin\\junie.bat\" -ErrorAction SilentlyContinue; Remove-Item -Recurse -Force \"\$env:USERPROFILE\\.local\\share\\junie\" -ErrorAction SilentlyContinue",
            selfUpdating = true,
            provider = "JetBrains",
            url = "https://junie.jetbrains.com",
            devUrl = "https://github.com/JetBrains/junie",
        ),
        CodingAgent(
            id = "kilo",
            name = "Kilo Code",
            command = "kilo",
            installHint = "npm install -g @kilocode/cli",
            updateHint = "npm update --quiet --no-fund -g @kilocode/cli",
            uninstallHint = "npm uninstall -g @kilocode/cli",
            provider = "Kilo",
            url = "https://kilo.ai",
            devUrl = "https://github.com/Kilo-Org/kilocode",
        ),
        CodingAgent(
            id = "kimi",
            name = "Kimi Code",
            command = "kimi",
            installHint = "npm install -g @moonshot-ai/kimi-code",
            updateHint = "npm update --quiet --no-fund -g @moonshot-ai/kimi-code",
            uninstallHint = "npm uninstall -g @moonshot-ai/kimi-code",
            provider = "Moonshot AI",
            url = "https://www.kimi.com/code",
            devUrl = "https://github.com/MoonshotAI/kimi-code",
        ),
        CodingAgent(
            id = "kiro",
            name = "Kiro CLI",
            command = "kiro-cli",
            installHint = "curl -fsSL https://cli.kiro.dev/install | bash",
            updateHint = "kiro-cli update",
            versionSource = "json:https://prod.download.cli.kiro.dev/stable/latest/manifest.json",
            uninstallHint = "kiro-cli uninstall || rm -f ~/.local/bin/kiro-cli ~/.local/bin/kiro-cli-chat",
            installHintWindows = "irm 'https://cli.kiro.dev/install.ps1' | iex",
            uninstallHintWindows = "kiro-cli uninstall",
            provider = "Kiro",
            url = "https://kiro.dev/cli/",
            devUrl = "https://github.com/kirodotdev/Kiro",
        ),
        CodingAgent(
            id = "kode",
            name = "Kode",
            command = "kode",
            installHint = "npm install -g @shareai-lab/kode",
            updateHint = "npm update --quiet --no-fund -g @shareai-lab/kode",
            uninstallHint = "npm uninstall -g @shareai-lab/kode",
            provider = "shareAI-lab",
            url = "https://www.npmjs.com/package/@shareai-lab/kode",
            devUrl = "https://github.com/shareAI-lab/Kode-CLI",
            faviconKey = "kode",
        ),
        CodingAgent(
            id = "leanctl",
            name = "LeanCTL",
            command = "leanctl",
            installHint = "npm install -g leanctl-bin",
            updateHint = "npm update --quiet --no-fund -g leanctl-bin",
            uninstallHint = "npm uninstall -g leanctl-bin",
            provider = "LeanCTL",
            url = "https://leanctl.com",
            devUrl = "https://github.com/yvgude/lean-ctl",
            unsupportedOnWindows = true, // no native Windows binary (npm/releases ship macOS+Linux only)
        ),
        CodingAgent(
            id = "letta",
            name = "Letta Code",
            command = "letta",
            installHint = "npm install -g @letta-ai/letta-code",
            updateHint = "npm update --quiet --no-fund -g @letta-ai/letta-code",
            uninstallHint = "npm uninstall -g @letta-ai/letta-code",
            provider = "Letta",
            url = "https://docs.letta.com/letta-code",
            devUrl = "https://github.com/letta-ai/letta-code",
        ),
        CodingAgent(
            id = "mimo",
            name = "MiMo Code",
            command = "mimo",
            installHint = "npm install -g @mimo-ai/cli",
            updateHint = "npm update --quiet --no-fund -g @mimo-ai/cli",
            uninstallHint = "npm uninstall -g @mimo-ai/cli",
            provider = "Xiaomi",
            url = "https://mimo.xiaomi.com/mimocode",
            devUrl = "https://github.com/XiaomiMiMo/MiMo-Code",
        ),
        CodingAgent(
            id = "minimax",
            name = "MiniMax Code",
            command = "mcode",
            installHint = "npm install -g @minimax-ai/code",
            updateHint = "npm update --quiet --no-fund -g @minimax-ai/code",
            uninstallHint = "npm uninstall -g @minimax-ai/code",
            provider = "MiniMax",
            url = "https://agent.minimax.io/docs/cli/quick-start",
        ),
        CodingAgent(
            id = "muse",
            name = "Muse Code",
            command = "muse",
            installHint = "curl -fsSL https://dev.meta.ai/install.sh | bash",
            updateHint = "curl -fsSL https://dev.meta.ai/install.sh | bash",
            uninstallHint = "rm -f ~/.local/bin/muse ~/.local/bin/muse-bin-*",
            installHintWindows = "irm https://dev.meta.ai/install.ps1 | iex",
            // No update subcommand: re-running the installer updates.
            updateHintWindows = "irm https://dev.meta.ai/install.ps1 | iex",
            uninstallHintWindows = "Remove-Item -Recurse -Force \"\$env:LOCALAPPDATA\\Programs\\muse\" -ErrorAction SilentlyContinue",
            provider = "Meta",
            url = "https://dev.meta.ai/products/muse-code",
        ),
        CodingAgent(
            id = "omp",
            name = "Oh My Pi",
            command = "omp",
            installHint = "npm install -g @oh-my-pi/pi-coding-agent",
            updateHint = "npm update --quiet --no-fund -g @oh-my-pi/pi-coding-agent",
            uninstallHint = "npm uninstall -g @oh-my-pi/pi-coding-agent",
            provider = "can1357",
            url = "https://omp.sh",
            devUrl = "https://github.com/can1357/oh-my-pi",
        ),
        CodingAgent(
            id = "vibe",
            name = "Mistral Vibe",
            command = "vibe",
            installHint = "pip install mistral-vibe",
            updateHint = "pip install --upgrade mistral-vibe",
            uninstallHint = "pip uninstall -y mistral-vibe",
            provider = "Mistral AI",
            url = "https://mistral.ai/products/vibe",
            devUrl = "https://github.com/mistralai/mistral-vibe",
        ),
        CodingAgent(
            id = "openclaw",
            name = "OpenClaw",
            command = "openclaw",
            // The CLI needs the Gateway service; without it every launch fails with ECONNREFUSED :18789.
            installHint = "npm install -g openclaw && openclaw gateway install && openclaw gateway start",
            updateHint = "npm update --quiet --no-fund -g openclaw",
            // Gateway first: `openclaw` is gone after the npm uninstall, and the login item would be orphaned.
            uninstallHint = "openclaw gateway uninstall && npm uninstall -g openclaw",
            provider = "OpenClaw",
            url = "https://openclaw.ai",
            devUrl = "https://github.com/openclaw/openclaw",
        ),
        CodingAgent(
            id = "opencode",
            name = "OpenCode",
            command = "opencode",
            // Since 2.x the main package is @opencode/cli; opencode-ai is stuck on 1.19.x.
            installHint = "npm install -g @opencode/cli",
            updateHint = "npm update --quiet --no-fund -g @opencode/cli",
            uninstallHint = "npm uninstall -g @opencode/cli",
            // @opencode/cli's postinstall (which downloads the real opencode-win32-x64 binary) is known to
            // silently fail/skip on Windows global npm installs, leaving a placeholder opencode.exe
            // (upstream: sst/opencode#1192, anomalyco/opencode#36737, #29270) - re-run it defensively.
            installHintWindows = "npm install -g @opencode/cli; \$p = \"\$(npm root -g)\\@opencode\\cli\\postinstall.mjs\"; if (Test-Path \$p) { node \$p }",
            // npm update re-extracts the package and leaves the placeholder opencode.exe again.
            // The same step is mirrored in llmbrains.ps1 (Invoke-Update) for "Update all".
            postUpdateHintWindows = "\$p = \"\$(npm root -g)\\@opencode\\cli\\postinstall.mjs\"; if (Test-Path \$p) { node \$p }",
            provider = "SST",
            url = "https://opencode.ai",
            devUrl = "https://github.com/anomalyco/opencode",
        ),
        CodingAgent(
            id = "openhands",
            name = "OpenHands",
            command = "openhands",
            // The CLI is the `openhands` package, not `openhands-ai` (the platform library, which installs no command); it needs Python 3.12 exactly.
            installHint = "uv tool install openhands --python 3.12",
            updateHint = "uv tool upgrade openhands",
            versionSource = "pypi:openhands",
            uninstallHint = "uv tool uninstall openhands",
            provider = "All Hands",
            url = "https://www.openhands.dev/",
            devUrl = "https://github.com/OpenHands/OpenHands",
        ),
        CodingAgent(
            id = "pi",
            name = "Pi",
            command = "pi",
            installHint = "npm install -g @earendil-works/pi-coding-agent",
            updateHint = "npm update --quiet --no-fund -g @earendil-works/pi-coding-agent",
            uninstallHint = "npm uninstall -g @earendil-works/pi-coding-agent",
            provider = "Mario Zechner",
            url = "https://pi.dev",
            devUrl = "https://github.com/earendil-works/pi",
        ),
        CodingAgent(
            id = "qoder",
            name = "Qoder CLI",
            command = "qodercli",
            installHint = "npm install -g @qoder-ai/qodercli",
            updateHint = "npm update --quiet --no-fund -g @qoder-ai/qodercli",
            uninstallHint = "npm uninstall -g @qoder-ai/qodercli",
            provider = "Qoder AI",
            url = "https://qoder.com",
            devUrl = "https://github.com/QoderAI",
        ),
        CodingAgent(
            id = "qwen",
            name = "Qwen Code",
            command = "qwen",
            installHint = "npm install -g @qwen-code/qwen-code@latest",
            updateHint = "npm update --quiet --no-fund -g @qwen-code/qwen-code",
            uninstallHint = "npm uninstall -g @qwen-code/qwen-code",
            provider = "Alibaba",
            url = "https://qwen.ai/qwencode",
            devUrl = "https://github.com/QwenLM/qwen-code",
        ),
        CodingAgent(
            id = "vtcode",
            name = "VT Code",
            command = "vtcode",
            installHint = "npm install -g @vinhnx/vtcode --registry=https://npm.pkg.github.com",
            updateHint = "npm update --quiet --no-fund -g @vinhnx/vtcode --registry=https://npm.pkg.github.com",
            uninstallHint = "npm uninstall -g @vinhnx/vtcode --registry=https://npm.pkg.github.com",
            provider = "vinhnx",
            url = "https://vinhnx.github.io/",
            devUrl = "https://github.com/vinhnx/VTCode",
        ),
    )

}
