package io.concordsurge.scripting.jni

/**
 * Callback interface invoked synchronously from the QuickJS-NG native sandbox
 * via JNI to perform host actions (HTTP fetch, KV storage, sandboxed FS, Concord status, etc.).
 */
interface ScriptingHostCallback {
    fun invoke(action: String, payloadJson: String): String
}

/**
 * Thin JNI entry point to `libconcord_scripting.so` (QuickJS-NG + Oxc TS/TSX transpiler).
 */
object ScriptingNative {
    @Volatile
    private var loaded: Boolean = false

    @Volatile
    private var loadError: Throwable? = null

    fun ensureLoaded(): Boolean {
        if (loaded) return true
        synchronized(this) {
            if (loaded) return true
            return try {
                System.loadLibrary("concord_scripting")
                loaded = true
                true
            } catch (t: Throwable) {
                loadError = t
                false
            }
        }
    }

    fun getLoadError(): Throwable? = loadError

    @JvmStatic
    external fun nativeTranspile(source: String, isTsx: Boolean): String

    @JvmStatic
    external fun nativeExecute(
        compiledJs: String,
        contextJson: String,
        maxMemoryBytes: Long,
        timeoutMs: Long,
        hostBridge: ScriptingHostCallback?,
    ): String
}
