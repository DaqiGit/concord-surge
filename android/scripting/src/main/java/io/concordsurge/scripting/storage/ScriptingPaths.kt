package io.concordsurge.scripting.storage

import android.content.Context
import java.io.File

/**
 * Convenience accessor for the module's on-disk scripting directories (`filesDir/scripting/`).
 */
object ScriptingPaths {
    fun rootDir(context: Context): File = File(context.filesDir, "scripting").apply { mkdirs() }

    fun repository(context: Context): ScriptRepository =
        ScriptRepository(rootDir(context)).apply { ensureBuiltInsInstalled() }

    fun widgetInstances(context: Context): WidgetInstanceStore =
        WidgetInstanceStore(rootDir(context))

    fun imageCache(context: Context): WidgetImageCache =
        WidgetImageCache(File(context.cacheDir, "scripting").apply { mkdirs() })
}
