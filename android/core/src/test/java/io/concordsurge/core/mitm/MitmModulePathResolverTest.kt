package io.concordsurge.core.mitm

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
}
