package io.concordsurge.ui.mitm

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedWriter
import java.io.File
import java.io.OutputStreamWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Writes HAR 1.2 payloads into `cacheDir/exports/` (declared in `res/xml/update_file_paths.xml`)
 * strictly on [Dispatchers.IO] and launches a system share chooser via `FileProvider` + `ACTION_SEND`.
 */
object HarShareHelper {

    private const val EXPORTS_DIR = "exports"
    private const val MAX_CACHED_EXPORTS = 10

    suspend fun shareHarTextAsync(
        context: Context,
        harJson: String,
        filePrefix: String = "concord-capture",
    ): Result<String> = shareHarStreaming(context, filePrefix) { writer ->
        writer.write(harJson)
    }

    /**
     * Streams a HAR 1.2 payload to disk on [Dispatchers.IO] via [writeTo], then launches the
     * system share chooser on [Dispatchers.Main]. Deletes the partial file if writing fails.
     */
    suspend fun shareHarStreaming(
        context: Context,
        filePrefix: String = "concord-capture",
        writeTo: suspend (BufferedWriter) -> Unit,
    ): Result<String> {
        val fileResult = withContext(Dispatchers.IO) {
            runCatching {
                val dir = File(context.cacheDir, EXPORTS_DIR).apply { mkdirs() }
                pruneOldExports(dir)
                val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
                val safePrefix = filePrefix.replace(Regex("[^a-zA-Z0-9._-]"), "_").ifBlank { "concord" }
                val file = File(dir, "$safePrefix-$stamp.har")
                try {
                    BufferedWriter(OutputStreamWriter(file.outputStream(), Charsets.UTF_8), 32 * 1024).use { writer ->
                        writeTo(writer)
                        writer.flush()
                    }
                } catch (t: Throwable) {
                    runCatching { file.delete() }
                    throw t
                }
                file
            }
        }
        val file = fileResult.getOrElse { return Result.failure(it) }
        return withContext(Dispatchers.Main.immediate) {
            runCatching {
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
        }
    }

    private fun pruneOldExports(dir: File) {
        val files = dir.listFiles()?.sortedByDescending { it.lastModified() } ?: return
        if (files.size > MAX_CACHED_EXPORTS) {
            files.drop(MAX_CACHED_EXPORTS).forEach { runCatching { it.delete() } }
        }
    }
}
