package com.shutterstar.agenthub.environment.skills.discovery

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class SkillLinterTest {
    private fun skillMd(vararg frontmatter: String) = "---\n" + frontmatter.joinToString("\n") + "\n---\n# Title\nBody"

    private fun lint(folder: String, content: String) = SkillLinter.lint(folder, content)

    @Test fun `a well-formed skill has nothing to report`() {
        assertTrue(lint("php-review", skillMd("name: php-review", "description: Reviews PHP code.")).isEmpty())
    }

    @Test fun `a folder name that is not lowercase and hyphen-separated is a warning`() {
        val findings = lint("PHP_Review", skillMd("name: PHP_Review", "description: Reviews PHP code."))

        assertEquals(1, findings.size)
        assertEquals(SkillLintSeverity.WARNING, findings.single().severity)
        assertTrue(findings.single().message.contains("\"PHP_Review\" is not lowercase and hyphen-separated"))
    }

    @Test fun `a skill without a closed frontmatter block is a single warning`() {
        val expected = "SKILL.md has no closed frontmatter block"

        assertTrue(lint("humanizer", "# Humanizer\nText").single().message.startsWith(expected))
        assertTrue(lint("humanizer", "---\nname: humanizer\n# never closed").single().message.startsWith(expected))
    }

    @Test fun `a name that differs from the folder name is a warning, a missing one too`() {
        assertEquals(
            listOf("The name \"other-name\" differs from the folder name \"humanizer\"."),
            lint("humanizer", skillMd("name: other-name", "description: d")).map { it.message },
        )
        assertEquals(
            listOf("The frontmatter has no name."),
            lint("humanizer", skillMd("description: d")).map { it.message },
        )
    }

    @Test fun `a missing description is a warning`() {
        assertEquals(
            listOf("The frontmatter has no description."),
            lint("humanizer", skillMd("name: humanizer")).map { it.message },
        )
    }

    @Test fun `the description may be 1024 characters and not more`() {
        val limit = SkillLinter.MAX_DESCRIPTION_LENGTH

        assertTrue(lint("humanizer", skillMd("name: humanizer", "description: " + "a".repeat(limit))).isEmpty())
        assertEquals(
            listOf("The description is ${limit + 1} characters; the specification allows $limit."),
            lint("humanizer", skillMd("name: humanizer", "description: " + "a".repeat(limit + 1))).map { it.message },
        )
    }

    @Test fun `a folded description is measured as the agent reads it`() {
        val content = skillMd("name: humanizer", "description: >", "  " + "a".repeat(600), "  " + "b".repeat(600))

        assertEquals(
            listOf("The description is 1201 characters; the specification allows 1024."),
            lint("humanizer", content).map { it.message },
        )
    }

    @Test fun `keys the specification does not know are a note, the known and nested ones are not`() {
        val content = skillMd(
            "name: humanizer", "description: d", "model: opus", "allowed-tools: Read", "metadata:", "  author: me", "Context: fork",
        )

        val finding = lint("humanizer", content).single()

        assertEquals(SkillLintSeverity.INFO, finding.severity)
        assertEquals("Non-standard frontmatter keys (other agents may ignore them): model, Context.", finding.message)
    }

    @Test fun `a byte order mark and Windows line breaks do not hide the frontmatter`() {
        val content = "﻿---\r\nname: humanizer\r\ndescription: d\r\n---\r\n# Title"

        assertTrue(lint("humanizer", content).isEmpty())
    }

    @Test fun `top level keys come in file order, without nested lines, comments and list items`() {
        val content = skillMd("name: x", "# a comment: not a key", "metadata:", "  author: me", "  tags:", "    - a", "tools:", "- item: y", "description: d")

        assertEquals(listOf("name", "metadata", "tools", "description"), SkillMetadataParser.topLevelKeys(content))
    }

    @Test fun `references that leave the skill folder are reported once each, three at most`() {
        val body = "See [a](../references/a.md) and `../../shared/b.md`, again ../references/a.md, then ../c.md and ..\\scripts\\d.ps1 and ../e.md."

        val note = SkillLinter.portability(skillMd("name: x", "description: d") + body).single()

        assertTrue(note.startsWith("SKILL.md points outside its own folder (../references/a.md, ../../shared/b.md, ../c.md, ...)"))
    }

    @Test fun `references inside the skill folder and addresses are not reported`() {
        val body = "See references/a.md, ./b.md, sub/../c.md, https://example.com/../d and ~/notes.md."

        assertTrue(SkillLinter.portability(skillMd("name: x", "description: d") + body).isEmpty())
    }

    @Test fun `a Windows style reference outside the folder is reported`() {
        val note = SkillLinter.portability(skillMd("name: x", "description: d") + "Run ..\\scripts\\run.ps1 first.").single()

        assertTrue(note.contains("..\\scripts\\run.ps1"))
    }

    @Test fun `keys outside the specification are listed for the copy, the specification keys are not`() {
        val onlyKnown = skillMd("name: x", "description: d", "allowed-tools: Read", "license: MIT")
        val withExtra = skillMd("name: x", "description: d", "model: opus", "context: fork")

        assertTrue(SkillLinter.portability(onlyKnown).isEmpty())
        assertTrue(SkillLinter.portability(withExtra).single().contains("(model, context)"))
    }

    @Test fun `the start of a SKILL md is read, a missing or unreadable one is null`(@TempDir directory: Path) {
        Files.writeString(directory.resolve("SKILL.md"), "---\nname: x\n---\n" + "a".repeat(100_000))

        val content = SkillLinter.readSkillMd(directory)

        assertTrue(content!!.startsWith("---\nname: x"))
        assertTrue(content.length <= 64 * 1024)
        assertNull(SkillLinter.readSkillMd(directory.resolve("missing")))
    }

    @Test fun `there are no top level keys without a closed frontmatter block`() {
        assertNull(SkillMetadataParser.topLevelKeys("# Title"))
        assertNull(SkillMetadataParser.topLevelKeys("---\nname: x\n"))
    }
}
