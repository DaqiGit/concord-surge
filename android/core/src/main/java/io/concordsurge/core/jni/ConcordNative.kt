package io.concordsurge.core.jni

/**
 * Callback receiver for outgoing JSON-RPC 2.0 frames from Concord's Rust core.
 * Invoked from Concord worker threads; implementations must not block.
 */
interface ConcordFrameReceiver {
    fun onFrame(frame: ByteArray): Boolean
    fun onClosed()
}

/**
 * Android VpnService platform callbacks invoked by Concord's Rust core.
 */
interface ConcordPlatformHost {
    fun protect(fd: Int): Boolean
    fun resolveUid(protocol: Int, source: String, target: String): Int
    fun resolvePackage(uid: Int): String
}

/**
 * Abstraction over the native C ABI so RPC logic can be unit-tested on the JVM.
 */
interface ConcordTransport {
    fun start(): Int
    fun setPlatformHost(host: ConcordPlatformHost?): Int
    fun openCallback(receiver: ConcordFrameReceiver): Long
    fun send(session: Long, data: ByteArray): Int
    fun close(session: Long)

    /**
     * Transfers ownership of [fd] to Concord. Concord closes it in every case, including when this
     * returns 0, so callers must not touch [fd] afterwards.
     */
    fun adoptFd(fd: Int): Long
}

/**
 * JNI bindings to `libconcord_jni.so` (which dynamically links `libconcord.so`).
 */
object ConcordNative : ConcordTransport {
    @Volatile
    private var loaded = false

    /**
     * Blocks concurrent callers until both libraries are really loaded, and stays retryable when a
     * load fails, so no thread can reach a native method early with an `UnsatisfiedLinkError`.
     */
    fun ensureLoaded() {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            System.loadLibrary("concord")
            System.loadLibrary("concord_jni")
            loaded = true
        }
    }

    override fun start(): Int {
        ensureLoaded()
        return nativeStart()
    }

    override fun setPlatformHost(host: ConcordPlatformHost?): Int {
        ensureLoaded()
        return nativeSetPlatformHost(host)
    }

    override fun openCallback(receiver: ConcordFrameReceiver): Long {
        ensureLoaded()
        return nativeOpenCallback(receiver)
    }

    override fun send(session: Long, data: ByteArray): Int {
        ensureLoaded()
        return nativeSend(session, data)
    }

    override fun close(session: Long) {
        ensureLoaded()
        nativeClose(session)
    }

    override fun adoptFd(fd: Int): Long {
        ensureLoaded()
        return nativeAdoptFd(fd)
    }

    @JvmStatic
    external fun nativeStart(): Int

    @JvmStatic
    external fun nativeSetPlatformHost(host: ConcordPlatformHost?): Int

    @JvmStatic
    external fun nativeOpenCallback(receiver: ConcordFrameReceiver): Long

    @JvmStatic
    external fun nativeSend(session: Long, data: ByteArray): Int

    @JvmStatic
    external fun nativeClose(session: Long)

    @JvmStatic
    external fun nativeAdoptFd(fd: Int): Long
}
