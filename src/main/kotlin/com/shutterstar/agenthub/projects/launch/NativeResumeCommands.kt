package com.shutterstar.agenthub.projects.launch

import com.shutterstar.agenthub.LaunchFlags
import com.shutterstar.agenthub.VersionCompare

/**
 * The shell command that reopens a discovered session in its own agent: no context translation and no cross-agent
 * handoff, the agent's own session store stays authoritative. The id AgentHub records is the one the CLI lists.
 *
 * How each command was verified:
 * - 2026-09-18, installed CLI `--help`: Claude Code, Codex CLI. OpenCode from its CLI docs (opencode.ai/docs/cli,
 *   `-s`/`--session`), not from an installed CLI.
 * - 2026-10-05, installed CLI `--help`: Cline, Copilot CLI, Cursor CLI, Grok Build, Kiro CLI, Qwen Code, Freebuff,
 *   Junie CLI, MiMo Code (an OpenCode fork), Mistral Vibe, Antigravity.
 * - 2026-11-17, installed CLI `--help` and the official docs: Hermes Agent, Pi.
 *
 * Where the id comes from, when it is not obvious:
 * - Antigravity: the `conversations/<id>.db` file name in `~/.gemini/antigravity-cli`
 * - Cursor CLI: the `~/.cursor/chats/<hash>/<chatId>` folder name
 * - Freebuff: the `projects/<name>/chats/<chatId>` folder name
 * - Grok Build: the UUID (the CLI also accepts a title)
 * - Hermes Agent: the CLI restores the recorded working directory
 *
 * Pure Kotlin (no IntelliJ imports) so the session list model can consult it and it can be unit
 * tested standalone.
 */
object NativeResumeCommands {
    /**
     * [command] [subcommand] <supported [flags]> [idArgs] <id>. The flags are launch-time workarounds
     * (same ones as `CodingAgent.launchFlags`) that are only passed when the installed CLI lists them
     * in `--help` — see [LaunchFlags].
     */
    private class Template(
        val command: String,
        val subcommand: String = "",
        val flags: List<String> = emptyList(),
        val idArgs: String = "",
    )

    private val templates: Map<String, Template> = mapOf(
        "antigravity" to Template("agy", idArgs = "--conversation"),
        "claude" to Template("claude", idArgs = "--resume"),
        "cline" to Template("cline", idArgs = "--id"),
        "codex" to Template("codex", subcommand = "resume", flags = listOf("--no-daemon", "--no-alt-screen")),
        "copilot" to Template("copilot", idArgs = "--resume"),
        "cursor" to Template("cursor-agent", idArgs = "--resume"),
        "freebuff" to Template("freebuff", idArgs = "--continue"),
        "grok" to Template("grok", idArgs = "--resume"),
        "hermes" to Template("hermes", idArgs = "--resume"),
        "junie" to Template("junie", idArgs = "--resume --session-id="),
        "kilo" to Template("kilo", idArgs = "--session"),
        "kimi" to Template("kimi", idArgs = "--session"),
        "kiro" to Template("kiro-cli", subcommand = "chat", idArgs = "--resume-id"),
        "mimo" to Template("mimo", idArgs = "--session"),
        "omp" to Template("omp", idArgs = "--resume"),
        "opencode" to Template("opencode", idArgs = "--session"),
        "pi" to Template("pi", idArgs = "--session"),
        "qwen" to Template("qwen", idArgs = "--resume"),
        "vibe" to Template("vibe", idArgs = "--resume"),
    )

    /**
     * Session ids are UUIDs or similar opaque tokens. Anything outside this set is refused rather
     * than quoted: the id is interpolated into a shell line, and a discovered session record is
     * untrusted input. It must start with a letter or digit, so it can never be read as a CLI option.
     */
    private val safeId = Regex("^[A-Za-z0-9][A-Za-z0-9._:-]{0,127}$")

    fun supports(agentId: String): Boolean = agentId in templates

    /** The executable a resumed session runs under (`claude`, `cursor-agent`, ...); null for an agent without resume. */
    fun launchWord(agentId: String): String? = templates[agentId]?.command

    /** Why [command] returns null for this session; null when the session can be resumed. */
    fun unavailableReason(agentId: String, nativeResumeId: String?): String? = when {
        agentId !in templates -> "AgentHub does not know a native resume command for this agent yet"
        nativeResumeId.isNullOrBlank() -> "This session has no resume ID recorded"
        !safeId.matches(nativeResumeId.trim()) -> "This session's resume ID is not in a form AgentHub can pass safely to a command line"
        else -> null
    }

    /**
     * Why the installed CLI cannot open this session, or null. Grok 2.x keeps sessions (`meta.json`) where 1.x does
     * not look. [versionOutput] runs `grok --version` and is only asked for such a session; off the EDT.
     */
    fun versionMismatch(agentId: String, sourcePath: String?, versionOutput: () -> String): String? {
        if (agentId != "grok" || sourcePath?.replace('\\', '/')?.endsWith("/meta.json") != true) return null
        val installed = VersionCompare.parse(versionOutput()) ?: return null
        if (installed.first() >= 2) return null
        return "This session was saved by Grok 2.x, which the installed grok ${installed.joinToString(".")} cannot open. " +
            "Run `grok update`, then `grok update --channel unified`."
    }

    /**
     * The resume command, or null when the agent has no known resume path or the id is unsafe/blank.
     * Without [help] the optional flags are omitted (cheap, non-blocking — enough to test
     * resumability); pass a `--help` source, off the EDT, to get the flags the installed CLI supports.
     */
    fun command(agentId: String, nativeResumeId: String?, help: ((String) -> String)? = null): String? {
        val template = templates[agentId] ?: return null
        val id = nativeResumeId?.trim()?.takeIf(safeId::matches) ?: return null
        val head = if (help == null) {
            listOf(template.command, template.subcommand).filter { it.isNotBlank() }.joinToString(" ")
        } else {
            LaunchFlags.build(template.command, template.flags, template.subcommand, help)
        }
        // A flag written `--name=` (Junie's `--session-id=`) is glued to the id; anything else is `flag id`.
        val tail = if (template.idArgs.endsWith("=")) template.idArgs + id else listOf(template.idArgs, id).filter { it.isNotBlank() }.joinToString(" ")
        return listOf(head, tail).filter { it.isNotBlank() }.joinToString(" ")
    }
}
