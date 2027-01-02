package io.concordsurge.core.config

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class YamlLanConfigEditorTest {

    @Test
    fun readAndWritePreservesCommentsAndUnrelatedSectionsLosslessly() {
        val yaml = """
            # User comment at top
            mixed-port: 7890
            allow-lan: false
            mode: rule
            proxies:
              - name: HK-01
                type: socks5
                server: 1.2.3.4
                port: 1080
            rules:
              - MATCH,DIRECT
        """.trimIndent() + "\n"

        val initial = YamlLanConfigEditor.read(yaml)
        assertNull(initial.yamlParseError)
        assertFalse(initial.allowLan)
        assertEquals("*", initial.bindAddress)
        assertEquals("", initial.username)
        assertEquals("", initial.password)
        assertEquals(7890, initial.mixedPort)

        val enabled = YamlLanConfigEditor.write(
            yaml = yaml,
            allowLan = true,
            bindAddress = "*",
            username = "alice",
            password = "s3cr3t:value",
        )
        assertTrue(enabled.contains("# User comment at top"))
        assertTrue(enabled.contains("name: HK-01"))
        assertTrue(enabled.contains("MATCH,DIRECT"))

        val parsed = YamlLanConfigEditor.read(enabled)
        assertTrue(parsed.allowLan)
        assertEquals("*", parsed.bindAddress)
        assertEquals("alice", parsed.username)
        assertEquals("s3cr3t:value", parsed.password)
        assertTrue(parsed.hasAuth)

        // Turning off allow-lan and clearing auth removes authentication block cleanly.
        val cleared = YamlLanConfigEditor.write(
            yaml = enabled,
            allowLan = false,
            bindAddress = "*",
            username = "",
            password = "",
        )
        assertFalse(cleared.contains("authentication:"))
        val parsedCleared = YamlLanConfigEditor.read(cleared)
        assertFalse(parsedCleared.allowLan)
        assertFalse(parsedCleared.hasAuth)
        assertEquals("", parsedCleared.username)
    }

    @Test
    fun rejectsPartialCredentialsAndColonInUsername() {
        val yaml = "mixed-port: 7890\nallow-lan: false\n"

        var partialThrew = false
        try {
            YamlLanConfigEditor.write(yaml, allowLan = true, username = "alice", password = "")
        } catch (_: IllegalArgumentException) {
            partialThrew = true
        }
        assertTrue(partialThrew)

        var colonThrew = false
        try {
            YamlLanConfigEditor.write(yaml, allowLan = true, username = "al:ice", password = "pw")
        } catch (_: IllegalArgumentException) {
            colonThrew = true
        }
        assertTrue(colonThrew)
    }

    @Test
    fun preservesMultiAccountListTrailingPasswordSpacesAndUnchangedAuthBlock() {
        val multiYaml = """
            mixed-port: 7890
            allow-lan: false
            # Keep my auth comment
            authentication:
              - "alice:p@ss  "
              - "bob:second-secret"
            proxies: []
            rules:
              - MATCH,DIRECT
        """.trimIndent() + "\n"

        // Reading preserves trailing spaces in password without trimming.
        val parsed = YamlLanConfigEditor.read(multiYaml)
        assertEquals("alice", parsed.username)
        assertEquals("p@ss  ", parsed.password)
        assertEquals(listOf("alice:p@ss  ", "bob:second-secret"), YamlLanConfigEditor.readAuthenticationEntries(multiYaml))

        // Toggling allow-lan without changing credentials preserves authentication block & comments verbatim.
        val toggled = YamlLanConfigEditor.write(
            yaml = multiYaml,
            allowLan = true,
            bindAddress = "*",
            username = parsed.username,
            password = parsed.password,
        )
        assertTrue(toggled.contains("# Keep my auth comment"))
        assertTrue(toggled.contains("alice:p@ss  "))
        assertTrue(toggled.contains("bob:second-secret"))
        assertEquals(listOf("alice:p@ss  ", "bob:second-secret"), YamlLanConfigEditor.readAuthenticationEntries(toggled))

        // Editing primary credentials updates only the first entry and keeps secondary accounts intact.
        val updatedPrimary = YamlLanConfigEditor.write(
            yaml = toggled,
            allowLan = true,
            bindAddress = "*",
            username = "alice2",
            password = "new pass ",
        )
        val afterUpdate = YamlLanConfigEditor.read(updatedPrimary)
        assertEquals("alice2", afterUpdate.username)
        assertEquals("new pass ", afterUpdate.password)
        assertEquals(listOf("alice2:new pass ", "bob:second-secret"), YamlLanConfigEditor.readAuthenticationEntries(updatedPrimary))

        // Clearing primary account leaves remaining secondary account intact.
        val clearedPrimary = YamlLanConfigEditor.write(
            yaml = updatedPrimary,
            allowLan = true,
            bindAddress = "*",
            username = "",
            password = "",
        )
        assertEquals(listOf("bob:second-secret"), YamlLanConfigEditor.readAuthenticationEntries(clearedPrimary))
        assertEquals("bob", YamlLanConfigEditor.read(clearedPrimary).username)
        assertEquals("second-secret", YamlLanConfigEditor.read(clearedPrimary).password)
    }
}
