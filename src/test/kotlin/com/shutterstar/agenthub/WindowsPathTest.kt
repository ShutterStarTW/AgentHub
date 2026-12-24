package com.shutterstar.agenthub

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class WindowsPathTest {
    private val installed = "C:\\Users\\o'brien\\muse"
    private val exists = { directory: String, file: String ->
        (directory == installed && file == "muse.cmd") || (directory == "C:\\npm" && file == "claude.cmd")
    }

    @Test fun `merge keeps the process order and adds only new registry entries`() {
        assertEquals("C:\\a;C:\\b\\;C:\\c", WindowsPath.merge("C:\\a;C:\\b\\", "c:\\A;C:\\b;C:\\c;"))
    }

    @Test fun `a command installed after the IDE started gets its directory prefixed`() {
        assertEquals(
            "\$env:Path += ';C:\\Users\\o''brien\\muse'; ",
            WindowsPath.launchPrefix("muse --resume 1", "C:\\npm", "C:\\npm;$installed", exists),
        )
    }

    @Test fun `duplicate process entries do not hide the new directory`() {
        assertEquals(
            "\$env:Path += ';C:\\Users\\o''brien\\muse'; ",
            WindowsPath.launchPrefix("muse", "C:\\npm;C:\\npm;c:\\NPM\\", "$installed;C:\\npm", exists),
        )
    }

    @Test fun `nothing is prefixed for reachable, unknown or complex commands`() {
        val registry = "C:\\npm;$installed"
        assertEquals("", WindowsPath.launchPrefix("claude", "C:\\npm", registry, exists))
        assertEquals("", WindowsPath.launchPrefix("irm https://example.com | iex", "C:\\npm", registry, exists))
        assertEquals("", WindowsPath.launchPrefix("& 'C:\\x.exe'", "C:\\npm", registry, exists))
        assertEquals("", WindowsPath.launchPrefix("muse", "C:\\npm", "", exists))
    }
}
