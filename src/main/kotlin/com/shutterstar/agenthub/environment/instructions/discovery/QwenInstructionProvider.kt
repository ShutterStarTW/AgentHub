package com.shutterstar.agenthub.environment.instructions.discovery

import com.shutterstar.agenthub.environment.discovery.AgentSettingsReader
import com.shutterstar.agenthub.environment.discovery.EnvHomeDirectorySupport
import com.shutterstar.agenthub.environment.instructions.model.InstructionScope
import com.shutterstar.agenthub.environment.instructions.model.InstructionSource
import com.shutterstar.agenthub.environment.instructions.model.InstructionType
import com.shutterstar.agenthub.projects.model.DiscoveredProject
import java.nio.file.Path
import kotlin.io.path.extension
import com.shutterstar.agenthub.AgentRuntime

class QwenInstructionProvider(
    private val homeDirectory: Path = AgentRuntime.userHome(),
) : InstructionProvider {
    override val agentId: String = "qwen"
    private val qwenDirectory = EnvHomeDirectorySupport.resolveGuarded("QWEN_HOME", homeDirectory, ".qwen")

    /** `context.fileName` of the user settings replaces the default context file name. */
    private fun contextNames(): List<String> =
        AgentSettingsReader.strings(qwenDirectory.resolve("settings.json"), "context", "fileName")
            .filter { '/' !in it && '\\' !in it }
            .ifEmpty { listOf("QWEN.md") }

    override fun discoverGlobal(): List<InstructionSource> = contextNames().mapNotNull { name ->
        InstructionFileSupport.source(
            qwenDirectory.resolve(name),
            InstructionScope.GLOBAL,
            agentId,
            InstructionType.AGENT_SPECIFIC,
        )
    } + rules(qwenDirectory.resolve(RULES_DIRECTORY), InstructionScope.GLOBAL, null)

    override fun discoverProject(project: DiscoveredProject): List<InstructionSource> {
        val root = InstructionFileSupport.projectRoot(project) ?: return emptyList()
        val rootDirectory = root.toAbsolutePath().normalize()
        val names = contextNames()
        val files = InstructionFileSupport.scan(root) { scanRoot, file -> isProjectInstruction(scanRoot, file, names) }
            .mapNotNull { path ->
                val isAgentsFile = path.fileName.toString() == "AGENTS.md"
                val type = if (isAgentsFile) InstructionType.AGENTS_MD else InstructionType.AGENT_SPECIFIC
                // Qwen Code searches upward from the working directory to the project root, so a QWEN.md
                // below the root is applied only when Qwen is started in that directory.
                val note = NESTED_NOTE.takeIf {
                    path.fileName.toString() in names && path.toAbsolutePath().normalize().parent != rootDirectory
                }
                InstructionFileSupport.source(path, InstructionScope.PROJECT, agentId, type, project.name, note)
            }
        return files + rules(root.resolve(".qwen").resolve(RULES_DIRECTORY), InstructionScope.PROJECT, project.name)
    }

    /** Path-based context rules: every Markdown file under `<QWEN_HOME>/rules/` and `<project>/.qwen/rules/`, recursively. */
    private fun rules(directory: Path, scope: InstructionScope, projectName: String?): List<InstructionSource> =
        InstructionFileSupport.scan(directory) { _, file -> file.extension.equals("md", ignoreCase = true) }
            .mapNotNull { path -> InstructionFileSupport.source(path, scope, agentId, InstructionType.AGENT_SPECIFIC, projectName) }

    private fun isProjectInstruction(root: Path, file: Path, names: List<String>): Boolean {
        val normalized = file.toAbsolutePath().normalize()
        return file.fileName.toString() == "AGENTS.md" ||
            file.fileName.toString() in names ||
            normalized == root.resolve(".qwen/QWEN.local.md").toAbsolutePath().normalize()
    }

    private companion object {
        const val RULES_DIRECTORY = "rules"
        const val NESTED_NOTE =
            "Loaded only when Qwen Code is started in this directory (it searches from the working directory up to the project root)."
    }
}
