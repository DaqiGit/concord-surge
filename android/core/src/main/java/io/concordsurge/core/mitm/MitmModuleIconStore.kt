package io.concordsurge.core.mitm

import io.concordsurge.core.config.writeAtomically
import java.io.File
import java.security.MessageDigest
import java.util.Base64

/**
 * Shared on-disk icon cache for MITM modules, accessed by both `:core` (on module install/update)
 * and `:app` (for lazy fetch and decoding into Compose `ImageBitmap`).
 */
object MitmModuleIconStore {
    const val MAX_ICON_BYTES = 2 * 1024 * 1024 // 2 MiB
    const val ICON_CONNECT_TIMEOUT_MS = 8_000
    const val ICON_READ_TIMEOUT_MS = 12_000
    private val WHITESPACE_REGEX = Regex("""\s+""")
    private val HEX_LOWER = charArrayOf('0', '1', '2', '3', '4', '5', '6', '7', '8', '9', 'a', 'b', 'c', 'd', 'e', 'f')

    fun iconsDirIn(filesDir: File): File = File(filesDir, "concord/mitm/icons")

    fun iconFileForSource(iconsDir: File, iconSource: String): File =
        File(iconsDir, "${sha256Hex(iconSource.trim())}.img")

    fun isDataImageUri(iconSource: String): Boolean =
        iconSource.trim().startsWith("data:image/", ignoreCase = true)

    fun isHttpUrl(iconSource: String): Boolean {
        val trimmed = iconSource.trim()
        return trimmed.startsWith("https://", ignoreCase = true) ||
            trimmed.startsWith("http://", ignoreCase = true)
    }

    /**
     * Validates that [bytes] begins with a raster image format header natively decodable by
     * Android (`BitmapFactory` / `ImageDecoder`), rejecting HTML error pages, JSON, and SVGs.
     */
    fun looksLikeSupportedRasterImage(bytes: ByteArray): Boolean {
        if (bytes.size < 4 || bytes.size > MAX_ICON_BYTES) return false
        // PNG: 89 50 4E 47 0D 0A 1A 0A
        if (bytes.size >= 8 &&
            bytes[0] == 0x89.toByte() &&
            bytes[1] == 0x50.toByte() &&
            bytes[2] == 0x4E.toByte() &&
            bytes[3] == 0x47.toByte() &&
            bytes[4] == 0x0D.toByte() &&
            bytes[5] == 0x0A.toByte() &&
            bytes[6] == 0x1A.toByte() &&
            bytes[7] == 0x0A.toByte()
        ) {
            return true
        }
        // JPEG: FF D8 FF
        if (bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() && bytes[2] == 0xFF.toByte()) {
            return true
        }
        // GIF87a / GIF89a
        if (bytes.size >= 6 &&
            bytes[0] == 'G'.code.toByte() &&
            bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() &&
            bytes[3] == '8'.code.toByte() &&
            (bytes[4] == '7'.code.toByte() || bytes[4] == '9'.code.toByte()) &&
            bytes[5] == 'a'.code.toByte()
        ) {
            return true
        }
        // WebP: RIFF....WEBP
        if (bytes.size >= 12 &&
            bytes[0] == 'R'.code.toByte() &&
            bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() &&
            bytes[3] == 'F'.code.toByte() &&
            bytes[8] == 'W'.code.toByte() &&
            bytes[9] == 'E'.code.toByte() &&
            bytes[10] == 'B'.code.toByte() &&
            bytes[11] == 'P'.code.toByte()
        ) {
            return true
        }
        // BMP: BM
        if (bytes[0] == 'B'.code.toByte() && bytes[1] == 'M'.code.toByte()) {
            return true
        }
        // ICO: 00 00 01 00
        if (bytes[0] == 0x00.toByte() &&
            bytes[1] == 0x00.toByte() &&
            bytes[2] == 0x01.toByte() &&
            bytes[3] == 0x00.toByte()
        ) {
            return true
        }
        // HEIF / AVIF (ISO Base Media): ....ftyp
        if (bytes.size >= 12 &&
            bytes[4] == 'f'.code.toByte() &&
            bytes[5] == 't'.code.toByte() &&
            bytes[6] == 'y'.code.toByte() &&
            bytes[7] == 'p'.code.toByte()
        ) {
            return true
        }
        return false
    }

    /**
     * Decodes a `data:image/...;base64,...` URI into raw bytes if valid and within size limits.
     */
    fun decodeDataImageUri(dataUri: String): ByteArray? {
        val trimmed = dataUri.trim()
        if (!trimmed.startsWith("data:image/", ignoreCase = true)) return null
        val commaIdx = trimmed.indexOf(',')
        if (commaIdx <= 0) return null
        val header = trimmed.substring(0, commaIdx).lowercase()
        if (!header.contains(";base64")) return null
        if (header.startsWith("data:image/svg+xml")) return null
        val payload = trimmed.substring(commaIdx + 1).replace(WHITESPACE_REGEX, "")
        if (payload.isEmpty()) return null
        val bytes = runCatching { Base64.getDecoder().decode(payload) }.getOrNull() ?: return null
        return bytes.takeIf(::looksLikeSupportedRasterImage)
    }

    /**
     * Atomically writes [bytes] for [iconSource] if it passes raster format validation.
     * Returns the written file or `null` if invalid.
     */
    fun saveIfValid(iconsDir: File, iconSource: String, bytes: ByteArray): File? {
        if (iconSource.isBlank() || !looksLikeSupportedRasterImage(bytes)) return null
        iconsDir.mkdirs()
        val target = iconFileForSource(iconsDir, iconSource)
        target.writeAtomically(bytes)
        return target
    }

    /**
     * Ensures a `data:image/...;base64,...` URI is cached on disk and returns its file path,
     * or `null` if invalid.
     */
    fun ensureDataUriCached(iconsDir: File, dataUri: String): File? {
        val target = iconFileForSource(iconsDir, dataUri)
        if (target.isFile && target.length() > 0L) return target
        val bytes = decodeDataImageUri(dataUri) ?: return null
        iconsDir.mkdirs()
        target.writeAtomically(bytes)
        return target
    }

    /**
     * Deletes cached icon files in [iconsDir] that are no longer referenced by [activeIconSources].
     */
    fun pruneUnusedIcons(iconsDir: File, activeIconSources: Collection<String>) {
        if (!iconsDir.isDirectory) return
        val keepNames = activeIconSources
            .mapNotNull { src -> src.trim().takeIf { it.isNotEmpty() }?.let { "${sha256Hex(it)}.img" } }
            .toHashSet()
        iconsDir.listFiles()?.forEach { file ->
            if (file.isFile && file.name.endsWith(".img") && file.name !in keepNames) {
                runCatching { file.delete() }
            }
        }
    }

    private fun sha256Hex(text: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        val chars = CharArray(digest.size * 2)
        for (i in digest.indices) {
            val v = digest[i].toInt() and 0xFF
            chars[i * 2] = HEX_LOWER[v ushr 4]
            chars[i * 2 + 1] = HEX_LOWER[v and 0x0F]
        }
        return String(chars)
    }
}
