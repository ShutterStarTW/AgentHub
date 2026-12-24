package com.shutterstar.agenthub.environment.skills.discovery

import com.shutterstar.agenthub.environment.discovery.ClaudePlugins
import com.shutterstar.agenthub.environment.discovery.EnvHomeDirectorySupport
import com.shutterstar.agenthub.environment.skills.model.SkillScope
import com.shutterstar.agenthub.projects.model.DiscoveredProject
import com.shutterstar.agenthub.projects.model.ProjectPathResolver
import java.nio.file.Path
import com.shutterstar.agenthub.AgentRuntime

/**
 * Claude Code caches skills synced from the user's Claude.ai account under `skills/synced/<bucket>/`
 * (a mix of Anthropic's own built-in skills - docx, pdf, computer-use, etc. - and the user's own
 * skills mirrored back down) - not something the user created locally, so it's scanned separately
 * and flagged [system][com.shutterstar.agenthub.environment.skills.discovery.SkillSourceRecord.system],
 * distinct from the plain top-level entries in `skills/` (which the main scan below excludes it from,
 * to avoid discovering the same skill twice under two different flags).
 *
 * Deleted skills move to `skills/.trash/<name>/` (Claude Code 2.1.314+) and keep their `SKILL.md`, so the
 * main scan below also excludes that directory - otherwise a trashed skill would resurface as an active one.
 */
class ClaudeSkillProvider(
    private val userHome: Path = AgentRuntime.userHome(),
) : DirectorySkillProvider(
    agentId = "claude",
    userHome = userHome,
    relativeSkillDirectory = Path.of(".claude", "skills"),
    shared = false,
    globalSkillDirectory = EnvHomeDirectorySupport.resolveGuarded("CLAUDE_CONFIG_DIR", userHome, ".claude").resolve("skills"),
) {
    private val scanner = SkillDirectoryScanner()

    override fun discoverGlobal(): List<SkillSourceRecord> {
        val root = resolveGlobalDirectory()
        val own = scanner.discover(
            root = root,
            agentId = agentId,
            scope = SkillScope.GLOBAL,
            shared = false,
            projectName = null,
            excludeDirectoryNames = setOf(SYNCED_DIRECTORY, TRASH_DIRECTORY),
        )
        val synced = scanner.discover(
            root = root.resolve(SYNCED_DIRECTORY),
            agentId = agentId,
            scope = SkillScope.GLOBAL,
            shared = false,
            projectName = null,
            system = true,
        )
        return (own + synced + pluginSkills(projectRoot = null, projectName = null)).distinctBy { it.path }
    }

    /** User-wide plugin installs are global; installs bound to a project are listed with that project. */
    private fun pluginSkills(projectRoot: Path?, projectName: String?): List<SkillSourceRecord> =
        ClaudePlugins.installed(userHome, projectRoot)
            .filter { if (projectRoot == null) it.projectPath == null else it.projectPath == projectRoot }
            .flatMap {
                scanner.discover(
                    root = it.directory.resolve("skills"),
                    agentId = agentId,
                    scope = if (projectRoot == null) SkillScope.GLOBAL else SkillScope.PROJECT,
                    shared = false,
                    projectName = projectName,
                )
            }

    /**
     * Claude Code also loads nested `<subdir>/.claude/skills` (monorepo packages): sessions started in or
     * below that directory load them directly, a session above it loads them once Claude works on files there.
     */
    override fun discoverProject(project: DiscoveredProject): List<SkillSourceRecord> {
        val projectRoot = ProjectPathResolver.resolveExistingRoot(project) ?: return emptyList()
        return (
            scanner.discoverNestedProjectSkills(
                projectRoot = projectRoot,
                ownerDirectoryName = CLAUDE_DIRECTORY,
                agentId = agentId,
                shared = false,
                projectName = project.name,
            ) + pluginSkills(projectRoot, project.name)
            ).distinctBy { it.path }
    }

    private companion object {
        const val CLAUDE_DIRECTORY = ".claude"
        const val SYNCED_DIRECTORY = "synced"
        const val TRASH_DIRECTORY = ".trash"
    }
}
