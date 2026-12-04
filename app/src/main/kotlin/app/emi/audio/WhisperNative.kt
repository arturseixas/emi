package app.emi.audio

/** Ponte JNI para o whisper.cpp (libemi_whisper.so, compilada no app). */
object WhisperNative {
    init { System.loadLibrary("emi_whisper") }

    @JvmStatic external fun nativeInit(path: String): Long
    @JvmStatic external fun nativeTranscribe(ptr: Long, samples: FloatArray, language: String, threads: Int): Array<String>
    @JvmStatic external fun nativeCancel(ptr: Long)
    @JvmStatic external fun nativeProgress(ptr: Long): Int
    @JvmStatic external fun nativeFree(ptr: Long)
}
