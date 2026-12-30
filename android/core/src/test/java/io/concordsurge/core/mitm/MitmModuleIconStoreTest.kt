package io.concordsurge.core.mitm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.Base64

class MitmModuleIconStoreTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val tinyPng = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
        0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52,
    )

    @Test
    fun acceptsSupportedRasterSignaturesAndRejectsHtmlOrSvg() {
        assertTrue(MitmModuleIconStore.looksLikeSupportedRasterImage(tinyPng))
        assertTrue(MitmModuleIconStore.looksLikeSupportedRasterImage(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte())))
        assertTrue(MitmModuleIconStore.looksLikeSupportedRasterImage("GIF89a......".toByteArray()))
        assertTrue(MitmModuleIconStore.looksLikeSupportedRasterImage("RIFF1234WEBP....".toByteArray()))
        assertTrue(MitmModuleIconStore.looksLikeSupportedRasterImage(byteArrayOf(0x00, 0x00, 0x01, 0x00, 0x01, 0x00)))

        assertFalse(MitmModuleIconStore.looksLikeSupportedRasterImage("<html>404 Not Found</html>".toByteArray()))
        assertFalse(MitmModuleIconStore.looksLikeSupportedRasterImage("<svg xmlns='http://www.w3.org/2000/svg'></svg>".toByteArray()))
        assertFalse(MitmModuleIconStore.looksLikeSupportedRasterImage(ByteArray(0)))
    }

    @Test
    fun cachesDataImageUrisAndRejectsSvgDataUris() {
        val dir = folder.newFolder("icons")
        val pngUri = "data:image/png;base64,${Base64.getEncoder().encodeToString(tinyPng)}"
        val cached = MitmModuleIconStore.ensureDataUriCached(dir, pngUri)
        assertNotNull(cached)
        assertTrue(cached!!.isFile)
        assertEquals(tinyPng.toList(), cached.readBytes().toList())

        val svgUri = "data:image/svg+xml;base64,${Base64.getEncoder().encodeToString("<svg/>".toByteArray())}"
        assertNull(MitmModuleIconStore.ensureDataUriCached(dir, svgUri))
    }

    @Test
    fun savesValidIconsAndPrunesOrphans() {
        val dir = folder.newFolder("icons")
        val keepUrl = "https://example.com/keep.png"
        val orphanUrl = "https://example.com/orphan.png"

        val keepFile = MitmModuleIconStore.saveIfValid(dir, keepUrl, tinyPng)
        val orphanFile = MitmModuleIconStore.saveIfValid(dir, orphanUrl, tinyPng)
        assertNull(MitmModuleIconStore.saveIfValid(dir, "https://example.com/bad.html", "<html>oops</html>".toByteArray()))
        assertNotNull(keepFile)
        assertNotNull(orphanFile)

        MitmModuleIconStore.pruneUnusedIcons(dir, listOf(keepUrl))
        assertTrue(keepFile!!.exists())
        assertFalse(orphanFile!!.exists())
    }
}
