package com.shutterstar.agenthub.environment.skills.discovery

import java.nio.file.Files
import java.nio.file.Path

internal enum class SkillLintSeverity { WARNING, INFO }

internal data class SkillLintFinding(val severity: SkillLintSeverity, val message: String)

/**
 * Format notes for one skill: its folder name and `SKILL.md` frontmatter against the Agent Skills specification.
 * Read-only, and only information: an agent may use keys the specification does not know, so nothing here blocks
 * a skill.
 */
internal object SkillLinter {
    const val MAX_DESCRIPTION_LENGTH = 1024
    private const val MAX_SKILL_FILE_BYTES = 64 * 1024

    private val SPECIFICATION_KEYS = setOf("name", "description", "license", "compatibility", "metadata", "allowed-tools")
    private val FOLDER_NAME = Regex("[a-z0-9]+(-[a-z0-9]+)*")
    private val OUTSIDE_REFERENCE = Regex("""(?<![\w.~/\\])\.\.[/\\][^\s)`'"\]>,;]+""")

    fun lint(folderName: String, skillMd: String): List<SkillLintFinding> = buildList {
        if (!FOLDER_NAME.matches(folderName)) {
            add(warning("The folder name \"$folderName\" is not lowercase and hyphen-separated."))
        }
        val keys = SkillMetadataParser.topLevelKeys(skillMd)
        if (keys == null) {
            add(warning("SKILL.md has no closed frontmatter block (--- ... ---), so agents cannot read its name and description."))
            return@buildList
        }
        val metadata = SkillMetadataParser.parse(skillMd)
        val name = metadata.name
        when {
            name == null -> add(warning("The frontmatter has no name."))
            name != folderName -> add(warning("The name \"$name\" differs from the folder name \"$folderName\"."))
        }
        val description = metadata.description
        when {
            description == null -> add(warning("The frontmatter has no description."))
            description.length > MAX_DESCRIPTION_LENGTH ->
                add(warning("The description is ${description.length} characters; the specification allows $MAX_DESCRIPTION_LENGTH."))
        }
        val unknown = keys.nonStandard()
        if (unknown.isNotEmpty()) {
            add(SkillLintFinding(SkillLintSeverity.INFO, "Non-standard frontmatter keys (other agents may ignore them): ${unknown.joinToString(", ")}."))
        }
    }

    /**
     * What a copy of the skill in another agent's folder, or a link to it, can lose: references that leave the skill's own
     * folder (from the new location the same path leads somewhere else) and frontmatter keys another agent may not know.
     */
    fun portability(skillMd: String): List<String> = buildList {
        val outside = OUTSIDE_REFERENCE.findAll(skillMd).map { it.value }.distinct().toList()
        if (outside.isNotEmpty()) {
            val shown = outside.take(3).joinToString(", ") + if (outside.size > 3) ", ..." else ""
            add("SKILL.md points outside its own folder ($shown); from another folder the same path leads somewhere else.")
        }
        val unknown = SkillMetadataParser.topLevelKeys(skillMd).orEmpty().nonStandard()
        if (unknown.isNotEmpty()) {
            add("The frontmatter uses keys outside the Agent Skills specification (${unknown.joinToString(", ")}); an agent that does not know them ignores them.")
        }
    }

    /** The start of the `SKILL.md` in [directory] (the frontmatter is at the top, so a bounded read is enough); null when it cannot be read. */
    fun readSkillMd(directory: Path): String? = runCatching {
        val file = directory.resolve("SKILL.md")
        if (Files.isRegularFile(file)) Files.newInputStream(file).use { String(it.readNBytes(MAX_SKILL_FILE_BYTES), Charsets.UTF_8) } else null
    }.getOrNull()

    private fun List<String>.nonStandard(): List<String> =
        distinctBy { it.lowercase() }.filterNot { it.lowercase() in SPECIFICATION_KEYS }

    private fun warning(message: String) = SkillLintFinding(SkillLintSeverity.WARNING, message)
}
