package com.wboard.ime.voice

import java.io.File

/**
 * JNI bridge to whisper.cpp compiled natively into libwboard_whisper.so.
 * Caches the loaded whisper_context across dictation sessions for instant response.
 */
class WhisperEngine {

    private var ctxPtr: Long = 0L
    private var loadedModelPath: String? = null

    @Synchronized
    fun ensureLoaded(modelPath: String): Boolean {
        if (ctxPtr != 0L && loadedModelPath == modelPath) {
            return true
        }
        release()
        val ptr = nativeInit(modelPath)
        if (ptr == 0L) return false
        ctxPtr = ptr
        loadedModelPath = modelPath
        return true
    }

    @Synchronized
    fun transcribeIndonesian(samples: FloatArray): String {
        val ptr = ctxPtr
        if (ptr == 0L || samples.isEmpty()) return ""
        val threads = optimalThreadCount()
        val raw = nativeTranscribe(
            ctxPtr = ptr,
            numThreads = threads,
            audioData = samples,
            language = "id",
            initialPrompt = INDONESIAN_PROMPT
        )
        return WhisperAudioProcessor.sanitizeTranscript(raw)
    }

    @Synchronized
    fun release() {
        if (ctxPtr != 0L) {
            nativeFree(ctxPtr)
            ctxPtr = 0L
            loadedModelPath = null
        }
    }

    private external fun nativeInit(modelPath: String): Long
    private external fun nativeFree(ctxPtr: Long)
    private external fun nativeTranscribe(
        ctxPtr: Long,
        numThreads: Int,
        audioData: FloatArray,
        language: String,
        initialPrompt: String
    ): String

    companion object {
        // Natural prior-transcript example: Whisper treats initial_prompt as
        // preceding spoken text, not an instruction.
        private const val INDONESIAN_PROMPT =
            "Halo, apa kabar? Hari ini kita mau makan siang, terima kasih ya."

        @Volatile
        private var cachedThreadCount: Int = 0

        private fun optimalThreadCount(): Int {
            val cached = cachedThreadCount
            if (cached > 0) return cached
            val computed = runCatching {
                val cpuDir = File("/sys/devices/system/cpu")
                val freqs = cpuDir.listFiles { _, name -> name.matches(Regex("cpu\\d+")) }
                    ?.mapNotNull { dir ->
                        File(dir, "cpufreq/cpuinfo_max_freq")
                            .takeIf { it.isFile }
                            ?.readText()
                            ?.trim()
                            ?.toLongOrNull()
                    }
                    .orEmpty()
                if (freqs.size >= 4) {
                    val maxFreq = freqs.max()
                    val minFreq = freqs.min()
                    if (maxFreq > minFreq) {
                        val threshold = (maxFreq * 85L) / 100L
                        freqs.count { it >= threshold }.coerceIn(2, 6)
                    } else {
                        freqs.size.coerceIn(2, 4)
                    }
                } else {
                    Runtime.getRuntime().availableProcessors().coerceIn(2, 4)
                }
            }.getOrElse {
                Runtime.getRuntime().availableProcessors().coerceIn(2, 4)
            }
            cachedThreadCount = computed
            return computed
        }

        init {
            System.loadLibrary("wboard_whisper")
        }
    }
}
