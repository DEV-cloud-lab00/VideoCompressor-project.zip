package com.videocompressor.app

/** Called from Rust with the percentage (0..100) of the running job. */
fun interface ProgressListener {
    fun onProgress(percent: Int)
}

/**
 * The whole JNI surface. Every function returns JSON produced by the Rust
 * crate in /rust (see jni_bridge.rs), so errors never throw across the boundary.
 */
object NativeBridge {
    init {
        System.loadLibrary("videocompressor_core")
    }

    /** `{source:{..}, plans:[..]}` or `{error:".."}`. [fd] is only borrowed, not closed. */
    @JvmStatic
    external fun nativeProbeAndPlan(fd: Int, size: Long): String

    /** Blocking. Returns `{ok, cancelled, error, out_bytes, codec, encoder, warnings}`. */
    @JvmStatic
    external fun nativeCompress(
        inFd: Int,
        inLen: Long,
        outPath: String,
        planJson: String,
        listener: ProgressListener,
    ): String

    @JvmStatic
    external fun nativeCancel()

    @JvmStatic
    external fun nativeVersion(): String
}
