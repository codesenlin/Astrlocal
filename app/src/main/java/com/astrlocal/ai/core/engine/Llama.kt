package com.astrlocal.ai.core.engine

/** JNI surface for the in-process llama.cpp build (see cpp/native-lib.cpp). */
internal object Llama {

    init {
        System.loadLibrary("astrl")
    }

    external fun nativeLoadModel(path: String, nCtx: Int, nThreads: Int, nBatch: Int): Long
    external fun nativeFreeModel(handle: Long)
    external fun nativeStop(handle: Long)
    external fun nativeInfo(handle: Long): String
    external fun nativeLoadProgress(): Float
    external fun nativeVersion(): String
    external fun nativeGgmlCpuCount(): Int

    external fun nativeGenerate(
        handle: Long,
        roles: Array<String>,
        contents: Array<String>,
        maxTokens: Int,
        temperature: Float,
        topP: Float,
        topK: Int,
        repeatPenalty: Float,
        seed: Int,
        callback: TokenSink
    ): String

    /** Kotlin side of the token stream; returning false aborts generation. */
    class TokenSink(private val onPiece: (String) -> Boolean) {
        @Suppress("unused")
        fun onToken(piece: String): Boolean = onPiece(piece)
    }
}
