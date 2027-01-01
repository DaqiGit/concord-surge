package io.concordsurge.core.mitm

import io.concordsurge.core.config.YamlConfigEditor
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.nio.file.Files

class MitmModulePathResolverTest {

    private fun withTempMitmDir(block: (File) -> Unit) {
        val root = Files.createTempDirectory("concord-mitm-path-test").toFile()
        try {
            block(root)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun allowsValidModulesIncludingChineseSpacesAndSubdirectories() = withTempMitmDir { mitmDir ->
        val cases = listOf(
            "modules/adblock.sgmodule",
            "modules/去广告 模块 2027.sgmodule",
            "modules/nested/dir/My Module (v2).sgmodule",
        )
        val modulesRoot = File(mitmDir, "modules").apply { mkdirs() }.canonicalFile
        for (rel in cases) {
            val resolved = MitmModulePathResolver.resolveModuleFiles(mitmDir, rel)
            assertTrue(resolved.moduleFile.path.startsWith(modulesRoot.path + File.separator))
            assertEquals("${resolved.moduleFile.path}.url", resolved.urlSidecar.path)
            assertEquals("${resolved.moduleFile.path}.customname", resolved.customNameSidecar.path)
            assertNotNull(MitmModulePathResolver.resolveModuleFilesOrNull(mitmDir, rel))
        }
    }

    @Test
    fun rejectsTraversalAbsoluteNullBackslashAndRootDirectoryWithoutTouchingOutsideFiles() = withTempMitmDir { mitmDir ->
        val outsideSecret = File(mitmDir, "ca.key").apply { writeText("SECRET-KEY") }
        val outsideSibling = File(mitmDir.parentFile, "outside-secret.txt").apply { writeText("OUTSIDE") }
        try {
            val maliciousPaths = listOf(
                "",
                "   ",
                "modules",
                "modules/",
                "modules/.",
                "modules/..",
                "modules/../ca.key",
                "modules/sub/../../ca.key",
                "modules/../../${outsideSibling.name}",
                "ca.key",
                outsideSecret.absolutePath,
                "/etc/passwd",
                "modules/foo\\..\\..\\ca.key",
                "modules/foo\u0000.sgmodule",
            )
            for (bad in maliciousPaths) {
                try {
                    MitmModulePathResolver.resolveModuleFiles(mitmDir, bad)
                    fail("Expected SecurityException for malicious path: $bad")
                } catch (_: SecurityException) {
                    // expected
                }
                assertNull("resolveModuleFilesOrNull must reject: $bad", MitmModulePathResolver.resolveModuleFilesOrNull(mitmDir, bad))
            }
            // Outside files remain untouched.
            assertEquals("SECRET-KEY", outsideSecret.readText())
            assertEquals("OUTSIDE", outsideSibling.readText())
        } finally {
            outsideSibling.delete()
        }
    }

    @Test
    fun rejectsSymlinkEscapeOnModuleDirectoryFileAndUrlSidecar() = withTempMitmDir { mitmDir ->
        val outsideDir = Files.createTempDirectory("concord-outside-dir").toFile()
        val outsideTarget = File(outsideDir, "victim.txt").apply { writeText("DO-NOT-TOUCH") }
        val modulesDir = File(mitmDir, "modules").apply { mkdirs() }
        try {
            // 1. Directory symlink inside modules/ pointing outside.
            val linkDir = File(modulesDir, "escape-dir")
            Files.createSymbolicLink(linkDir.toPath(), outsideDir.toPath())
            try {
                MitmModulePathResolver.resolveModuleFiles(mitmDir, "modules/escape-dir/victim.txt")
                fail("Expected SecurityException for directory symlink escape")
            } catch (_: SecurityException) {
                // expected
            }

            // 2. Direct file symlink inside modules/ pointing to outside file.
            val linkFile = File(modulesDir, "linked.sgmodule")
            Files.createSymbolicLink(linkFile.toPath(), outsideTarget.toPath())
            try {
                MitmModulePathResolver.resolveModuleFiles(mitmDir, "modules/linked.sgmodule")
                fail("Expected SecurityException for file symlink escape")
            } catch (_: SecurityException) {
                // expected
            }

            // 3. Legitimate module file with a symlinked .url sidecar pointing outside.
            val normalFile = File(modulesDir, "normal.sgmodule").apply { writeText("#!name=ok\n") }
            val evilUrlSidecar = File(modulesDir, "normal.sgmodule.url")
            Files.createSymbolicLink(evilUrlSidecar.toPath(), outsideTarget.toPath())
            try {
                MitmModulePathResolver.resolveModuleFiles(mitmDir, "modules/normal.sgmodule")
                fail("Expected SecurityException for symlinked .url sidecar escape")
            } catch (_: SecurityException) {
                // expected
            }

            assertTrue(normalFile.exists())
            assertEquals("DO-NOT-TOUCH", outsideTarget.readText())
            assertFalse(MitmModulePathResolver.resolveModuleFilesOrNull(mitmDir, "modules/normal.sgmodule") != null)
        } finally {
            outsideDir.deleteRecursively()
        }
    }

    @Test
    fun deleteModuleWithInvalidPathRemovesYamlEntryWithoutTouchingAnyFile() = withTempMitmDir { mitmDir ->
        val outsideSecret = File(mitmDir, "ca.key").apply { writeText("KEEP-CA-KEY") }
        val outsideUrl = File(mitmDir, "ca.key.url").apply { writeText("https://example.test/ca.key") }
        val modulesDir = File(mitmDir, "modules").apply { mkdirs() }
        val validFile = File(modulesDir, "good.sgmodule").apply { writeText("#!name=Good\n") }

        var yaml = """
            mitm:
              modules:
                - name: Good
                  path: modules/good.sgmodule
                  enabled: true
                - name: EvilTraversal
                  path: modules/../ca.key
                  enabled: true
        """.trimIndent() + "\n"

        val result = runBlocking {
            MitmModulePathResolver.executeModuleDeletion(
                mitmDir = mitmDir,
                name = "EvilTraversal",
                label = "EvilTraversal",
                existingPath = "modules/../ca.key",
            ) { edit ->
                yaml = edit(yaml)
            }
        }

        assertTrue(result.ok)
        assertTrue("Result must explain no file was deleted: ${result.message}", result.message.contains("未删除任何文件"))

        val remaining = YamlConfigEditor.parseMitmModules(yaml)
        assertEquals(listOf("Good"), remaining.map { it.name })
        assertTrue("External target must remain untouched", outsideSecret.exists())
        assertEquals("KEEP-CA-KEY", outsideSecret.readText())
        assertTrue("External sidecar must remain untouched", outsideUrl.exists())
        assertTrue("Unrelated valid module must remain untouched", validFile.exists())
    }

    @Test
    fun deleteModuleWithValidPathRemovesYamlEntryAndModuleFiles() = withTempMitmDir { mitmDir ->
        val modulesDir = File(mitmDir, "modules").apply { mkdirs() }
        val moduleFile = File(modulesDir, "good.sgmodule").apply { writeText("#!name=Good\n") }
        val urlSidecar = File(modulesDir, "good.sgmodule.url").apply { writeText("https://example.test/good.sgmodule") }
        val customSidecar = File(modulesDir, "good.sgmodule.customname").apply { writeText("1") }

        var yaml = """
            mitm:
              modules:
                - name: Good
                  path: modules/good.sgmodule
                  enabled: true
        """.trimIndent() + "\n"

        val result = runBlocking {
            MitmModulePathResolver.executeModuleDeletion(
                mitmDir = mitmDir,
                name = "Good",
                label = "Good",
                existingPath = "modules/good.sgmodule",
            ) { edit ->
                yaml = edit(yaml)
            }
        }

        assertTrue(result.ok)
        assertEquals("已删除模块「Good」", result.message)
        assertTrue(YamlConfigEditor.parseMitmModules(yaml).isEmpty())
        assertFalse(moduleFile.exists())
        assertFalse(urlSidecar.exists())
        assertFalse(customSidecar.exists())
    }

    @Test
    fun rejectsSymlinkedModulesRootPointingOutsideMitmDir() = withTempMitmDir { mitmDir ->
        val outsideDir = Files.createTempDirectory("concord-outside-modules-root").toFile()
        val outsideVictim = File(outsideDir, "victim.sgmodule").apply { writeText("#!name=Outside\n") }
        try {
            val modulesSymlink = File(mitmDir, "modules")
            Files.createSymbolicLink(modulesSymlink.toPath(), outsideDir.toPath())

            try {
                MitmModulePathResolver.resolveModuleFiles(mitmDir, "modules/victim.sgmodule")
                fail("Expected SecurityException when mitm/modules itself symlinks outside mitmDir")
            } catch (_: SecurityException) {
                // expected
            }
            assertNull(MitmModulePathResolver.resolveModuleFilesOrNull(mitmDir, "modules/victim.sgmodule"))
            assertTrue(outsideVictim.exists())
            assertEquals("#!name=Outside\n", outsideVictim.readText())
        } finally {
            outsideDir.deleteRecursively()
        }
    }
}
