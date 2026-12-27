package com.shutterstar.agenthub.usage.cleanup

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class KiroProbeSessionsTest {
    @TempDir
    lateinit var kiroDirectory: Path

    private val system32 = "C:\\Windows\\System32"

    private fun session(
        id: String,
        cwd: String = system32,
        reason: String = "subagent",
        title: String? = null,
        transcript: String = "",
    ) {
        val directory = Files.createDirectories(kiroDirectory.resolve("sessions/cli"))
        val titleJson = title?.let { "\"$it\"" } ?: "null"
        Files.writeString(
            directory.resolve("$id.json"),
            """{"session_id":"$id","cwd":"${cwd.replace("\\", "\\\\")}","title":$titleJson,"session_created_reason":"$reason"}""",
        )
        Files.writeString(directory.resolve("$id.jsonl"), transcript)
    }

    private fun id(digit: Int) = "$digit".repeat(8) + "-1111-1111-1111-" + "$digit".repeat(12)

    @Test
    fun `finds only the empty probe sessions of the IDE directory`() {
        session(id(1))
        session(id(2), cwd = "c:/windows/system32/")
        session(id(3), cwd = "D:\\work")
        session(id(4), reason = "user")
        session(id(5), title = "kept")
        session(id(6), transcript = "{}")
        session("not-a-session-id")

        assertEquals(listOf(id(1), id(2)), KiroProbeSessions.find(kiroDirectory, listOf(system32)))
    }

    @Test
    fun `finds nothing without a session store`() {
        assertEquals(emptyList<String>(), KiroProbeSessions.find(kiroDirectory, listOf(system32)))
    }
}
