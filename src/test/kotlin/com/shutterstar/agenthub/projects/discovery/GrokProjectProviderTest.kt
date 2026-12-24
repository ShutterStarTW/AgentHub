package com.shutterstar.agenthub.projects.discovery

import com.shutterstar.agenthub.json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.time.Instant

class GrokProjectProviderTest {
    @TempDir
    lateinit var tempDirectory: Path

    @Test
    fun `discovers summary metadata without reading transcripts`() {
        val project = tempDirectory.resolve("work/grok-project")
        val summary = writeSummary(
            project,
            "session-one",
            """
            {
              "info": {"id":"session-one","cwd":${json(project.toString())}},
              "created_at":"2026-09-01T10:00:00Z",
              "updated_at":"2026-09-01T11:00:00Z",
              "last_active_at":"2026-09-01T12:00:00Z",
              "generated_title":"Grok title",
              "session_summary":"sensitive conversation fixture",
              "future":{"ignored":true}
            }
            """.trimIndent(),
            Instant.parse("2026-09-01T09:00:00Z"),
        )
        Files.writeString(summary.parent.resolve("chat_history.jsonl"), "sensitive transcript fixture")

        val session = GrokProjectProvider(grokDirectory()).discover().single()

        assertEquals("grok", session.agentId)
        assertEquals("session-one", session.sessionId)
        assertEquals(project.toString(), session.rawProjectPath)
        assertEquals(Instant.parse("2026-09-01T10:00:00Z"), session.startedAt)
        assertEquals(Instant.parse("2026-09-01T12:00:00Z"), session.updatedAt)
        assertEquals("Grok title", session.metadata["title"])
        assertEquals(summary.toAbsolutePath().normalize().toString(), session.sourcePath)
        assertFalse(session.toString().contains("sensitive"))
    }

    @Test
    fun `malformed missing empty and future fields do not abort discovery`() {
        val project = tempDirectory.resolve("work/valid")
        val invalidWorkspace = sessionsDirectory().resolve("%GG")
        val broken = invalidWorkspace.resolve("broken").resolve("summary.json")
        Files.createDirectories(broken.parent)
        Files.writeString(broken, "{unfinished")
        writeSummary(tempDirectory.resolve("missing-cwd"), "missing", """{"info":{"id":"missing"},"future":true}""")
        writeSummary(
            project,
            "valid",
            """
            {
              "info": {"id":"valid","cwd":${json(project.toString())},"extra":"ok"},
              "created_at":"not-a-timestamp",
              "generated_title":"Recovered"
            }
            """.trimIndent(),
            Instant.parse("2026-09-02T08:00:00Z"),
        )

        val sessions = GrokProjectProvider(grokDirectory()).discover().associateBy { it.sessionId }

        assertEquals(setOf("missing", "valid"), sessions.keys)
        assertEquals(project.toString(), sessions.getValue("valid").rawProjectPath)
        assertNull(sessions.getValue("valid").startedAt)
        assertEquals(Instant.parse("2026-09-02T08:00:00Z"), sessions.getValue("valid").updatedAt)
        assertEquals("Recovered", sessions.getValue("valid").metadata["title"])
        assertEquals(tempDirectory.resolve("missing-cwd").toString(), sessions.getValue("missing").rawProjectPath)
    }

    @Test
    fun `falls back to encoded workspace directory when summary is missing`() {
        val project = tempDirectory.resolve("work/encoded")
        val sessionDirectory = Files.createDirectories(
            sessionsDirectory().resolve(percentEncode(project.toString())).resolve("folder-id"),
        )
        Files.setLastModifiedTime(sessionDirectory, FileTime.from(Instant.parse("2026-09-03T09:00:00Z")))

        val session = GrokProjectProvider(grokDirectory()).discover().single()

        assertEquals("folder-id", session.sessionId)
        assertEquals(project.toString(), session.rawProjectPath)
        assertEquals(Instant.parse("2026-09-03T09:00:00Z"), session.updatedAt)
    }

    @Test
    fun `discovers Grok 2 sessions from agent-host metadata, prompt history and usage`() {
        val project = tempDirectory.resolve("work/unified")
        val meta = writeHostSession(
            "host-session",
            """{"schemaVersion":1,"sessionId":"host-session","origin":"host-native","createdAtMs":1798117595563,"updatedAtMs":1798117599054,"isArchived":false,"workspacePaths":[${json(project.toString())}]}""",
        )
        Files.writeString(
            meta.parent.resolve("usage.json"),
            """
            {"sessionId":"host-session","session":{"inputTokens":14127,"outputTokens":32,"cachedReadTokens":6784,"cacheCreationTokens":0,
             "reasoningTokens":31,"totalTokens":14159,"modelCalls":1,"modelUsage":{"grok-4.7":{"inputTokens":14127}}},"turns":[]}
            """.trimIndent(),
        )
        Files.writeString(meta.parent.resolve("grok-session-tally"), """{"toolCalls":3,"compactions":0}""")
        writePromptHistory(
            project,
            """{"session_id":"host-session","prompt":"git status","is_bash":true}""",
            """{"session_id":"other","prompt":"Unrelated","is_bash":false}""",
            """{"session_id":"host-session","prompt":"Fix the parser","is_bash":false}""",
            """{"session_id":"host-session","prompt":"Add a test","is_bash":false}""",
        )

        val session = GrokProjectProvider(grokDirectory()).discover().single()

        assertEquals("host-session", session.sessionId)
        assertEquals(project.toString(), session.rawProjectPath)
        assertEquals(Instant.ofEpochMilli(1798117595563), session.startedAt)
        assertEquals(Instant.ofEpochMilli(1798117599054), session.updatedAt)
        assertEquals("Fix the parser", session.metadata["firstMessage"])
        assertEquals("2", session.metadata["messageCount"])
        assertNull(session.metadata["archivedAt"])
        assertEquals(meta.toAbsolutePath().normalize().toString(), session.sourcePath)
        assertEquals("7343", session.statistics["inputTokens"])
        assertEquals("6784", session.statistics["cachedTokens"])
        assertEquals("32", session.statistics["outputTokens"])
        assertEquals("14159", session.statistics["totalTokens"])
        assertEquals("1", session.statistics["modelCalls"])
        assertEquals("3", session.statistics["toolCalls"])
        assertEquals("grok-4.7", session.statistics["models"])
    }

    @Test
    fun `lists Grok 1 and Grok 2 sessions together and marks archived ones`() {
        val project = tempDirectory.resolve("work/mixed")
        writeSummary(project, "old", summary("old", project, "2026-09-01T10:00:00Z"))
        writeHostSession(
            "new",
            """{"sessionId":"new","updatedAtMs":1798117599054,"isArchived":true,"workspacePaths":[${json(project.toString())}]}""",
        )
        writeHostSession("no-workspace", """{"sessionId":"no-workspace","workspacePaths":[]}""")
        writeHostSession("broken", "{unfinished")

        val sessions = GrokProjectProvider(grokDirectory()).discover().associateBy { it.sessionId }

        assertEquals(setOf("old", "new"), sessions.keys)
        assertEquals(Instant.ofEpochMilli(1798117599054).toString(), sessions.getValue("new").metadata["archivedAt"])
    }

    @Test
    fun `discovers Grok 2 sessions when no Grok 1 session tree exists`() {
        val project = tempDirectory.resolve("work/fresh")
        writeHostSession("only", """{"sessionId":"only","workspacePaths":[${json(project.toString())}]}""")
        val provider = GrokProjectProvider(grokDirectory())

        assertTrue(provider.isAvailable())
        assertEquals("only", provider.discover().single().sessionId)
    }

    private fun writeHostSession(sessionId: String, meta: String): Path {
        val file = grokDirectory().resolve("agent-host/sessions").resolve(sessionId).resolve("meta.json")
        Files.createDirectories(file.parent)
        Files.writeString(file, meta)
        return file
    }

    private fun writePromptHistory(project: Path, vararg lines: String) {
        val file = sessionsDirectory().resolve(percentEncode(project.toString())).resolve("prompt_history.jsonl")
        Files.createDirectories(file.parent)
        Files.writeString(file, lines.joinToString("\n", postfix = "\n"))
    }

    private fun grokDirectory(): Path = tempDirectory.resolve(".grok")

    private fun sessionsDirectory(): Path = grokDirectory().resolve("sessions")

    private fun writeSummary(
        project: Path,
        sessionId: String,
        contents: String,
        modifiedAt: Instant = Instant.parse("2026-09-01T10:00:00Z"),
    ): Path {
        val file = sessionsDirectory()
            .resolve(percentEncode(project.toString()))
            .resolve(sessionId)
            .resolve("summary.json")
        Files.createDirectories(file.parent)
        Files.writeString(file, contents)
        Files.setLastModifiedTime(file, FileTime.from(modifiedAt))
        return file
    }

    private fun summary(sessionId: String, project: Path, timestamp: String): String =
        """{"info":{"id":${json(sessionId)},"cwd":${json(project.toString())}},"created_at":${json(timestamp)},"last_active_at":${json(timestamp)}}"""

    private fun percentEncode(value: String): String {
        val builder = StringBuilder()
        value.toByteArray(StandardCharsets.UTF_8).forEach { raw ->
            val unsigned = raw.toInt() and 0xFF
            val character = unsigned.toChar()
            if (character.isLetterOrDigit() || character == '.' || character == '-' || character == '_') {
                builder.append(character)
            } else {
                builder.append('%')
                builder.append(unsigned.toString(16).uppercase().padStart(2, '0'))
            }
        }
        return builder.toString()
    }
}
