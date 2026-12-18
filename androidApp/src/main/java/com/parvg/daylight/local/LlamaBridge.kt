package com.parvg.daylight.local

import androidx.annotation.Keep

/** Receives reply bytes (UTF-8, possibly split inside a character) as the model produces them. */
@Keep internal fun interface PieceSink {
    /** Return false to stop the generation. */
    fun onPiece(piece: ByteArray): Boolean
}

/** The JNI side of the on-device model (src/main/cpp/daylight_llm.cpp). One loaded model at a time. */
@Keep internal object LlamaBridge {
    const val OK = 0
    const val LIMIT = 1
    const val GRAMMAR = 2
    const val FAILED = 3
    const val CANCELLED = 4

    @Volatile private var ready = false

    /** Loads the native libraries and the CPU backend found in [nativeLibraryDir]. Safe to call more than once. */
    @Synchronized fun init(nativeLibraryDir: String) {
        if (ready) return
        System.loadLibrary("daylight_llm")
        nativeInit(nativeLibraryDir)
        ready = true
    }

    @JvmStatic external fun nativeInit(libDir: String)
    /** A handle for [modelPath] with an [nCtx]-token window, or 0 if it could not be loaded. */
    @JvmStatic external fun nativeLoad(modelPath: String, nCtx: Int, nThreads: Int, repack: Boolean): Long
    @JvmStatic external fun nativeFree(handle: Long)
    /** Asks the generation in progress, if any, to stop as soon as it can. */
    @JvmStatic external fun nativeAbort()
    /** Tokens in [prompt] (add_special = false, parse_special = true), or -1. */
    @JvmStatic external fun nativeCount(handle: Long, prompt: ByteArray): Int
    /** Greedy, grammar-constrained reply to [prompt], streamed to [sink]. Returns one of the status codes above. */
    @JvmStatic external fun nativeGenerate(handle: Long, prompt: ByteArray, grammar: ByteArray, nPredict: Int, sink: PieceSink): Int
}
