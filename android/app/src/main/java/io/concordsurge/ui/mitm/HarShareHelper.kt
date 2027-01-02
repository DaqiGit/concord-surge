package io.concordsurge.ui.mitm

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Writes HAR 1.2 payloads into `cacheDir/exports/` (declared in `res/xml/update_file_paths.xml`)
 * and launches a system share chooser via `FileProvider` + `ACTION_SEND`.
 */
object HarShareHelper {

    private const val EXPORTS_DIR = "exports"
    private const val MAX_CACHED_EXPORTS = 10

    fun shareHarText(
        context: Context,
        harJson: String,
        filePrefix: String = "concord-capture",
    ): Result<String> = runCatching {
        val dir = File(context.cacheDir, EXPORTS_DIR).apply { mkdirs() }
        pruneOldExports(dir)
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val safePrefix = filePrefix.replace(Regex("[^a-zA-Z0-9._-]"), "_").ifBlank { "concord" }
        val file = File(dir, "$safePrefix-$stamp.har")
        file.writeText(harJson, Charsets.UTF_8)

        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file,
        )
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "application/json"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, file.name)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(shareIntent, "分享 HAR 文件").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(chooser)
        file.name
    }

    private fun pruneOldExports(dir: File) {
        val files = dir.listFiles()?.sortedByDescending { it.lastModified() } ?: return
        if (files.size > MAX_CACHED_EXPORTS) {
            files.drop(MAX_CACHED_EXPORTS).forEach { runCatching { it.delete() } }
        }
    }
}
