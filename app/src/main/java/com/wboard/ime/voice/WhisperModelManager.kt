package com.wboard.ime.voice

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.wboard.ime.bridge.WBoardRust
import com.wboard.ime.download.VerifiedDownloader
import java.io.File
import java.util.concurrent.Executors

/**
 * Manages on-device quantized Whisper GGML models (from Low/Tiny to Max/Large-v3-Turbo-Q8)
 * stored strictly in private app filesDir and verified by exact byte size and SHA-256.
 */
object WhisperModelManager {

    /**
     * Model variants. All descriptive/download metadata lives in the
     * Rust core (`device.rs`, `ALL_MODEL_VARIANTS`) and is read over
     * JNI; the enum only carries the stable id. A built-in copy of the
     * table is kept solely as a fallback for when the Rust library
     * failed to load.
     */
    enum class ModelVariant(val id: String) {
        TINY_Q5_1("tiny_q5_1"),
        BASE_Q5_1("base_q5_1"),
        SMALL_Q5_1("small_q5_1"),
        MEDIUM_ID_Q5_0("medium_id_q5_0"),
        LARGE_V3_TURBO_Q5_0("large_v3_turbo_q5_0"),
        LARGE_V3_TURBO_Q8_0("large_v3_turbo_q8_0");

        val tierLabel: String get() = meta().tierLabel
        val fileName: String get() = meta().fileName
        val displayName: String get() = meta().displayName
        val specSummary: String get() = meta().specSummary
        val sizeBytes: Long get() = meta().sizeBytes
        val sha256: String get() = meta().sha256
        val url: String
            get() = when (this) {
                MEDIUM_ID_Q5_0 -> MEDIUM_ID_DOWNLOAD_URL
                else -> MODEL_DOWNLOAD_BASE_URL + fileName
            }

        private fun meta(): Meta = metaById[id] ?: FALLBACK_META.getValue(id)

        data class Meta(
            val tierLabel: String,
            val fileName: String,
            val displayName: String,
            val specSummary: String,
            val sizeBytes: Long,
            val sha256: String
        )

        companion object {
            private const val MODEL_DOWNLOAD_BASE_URL =
                "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/"
            private const val MEDIUM_ID_DOWNLOAD_URL =
                "https://huggingface.co/rafdiraf/whisper-medium-id-ggml/resolve/main/ggml-model-medium-id-q5_0.bin"

            fun fromId(id: String?): ModelVariant =
                entries.firstOrNull { it.id == id } ?: SMALL_Q5_1

            private val metaById: Map<String, Meta> by lazy {
                loadMetaFromRust() ?: FALLBACK_META
            }

            private fun loadMetaFromRust(): Map<String, Meta>? {
                if (!WBoardRust.available) return null
                val packed = runCatching { WBoardRust.nativeModelVariants() }.getOrNull()
                    ?: return null
                if (packed.isEmpty()) return null
                val map = LinkedHashMap<String, Meta>()
                for (record in packed.split(WBoardRust.SEP)) {
                    val f = record.split('\u001D')
                    if (f.size != 7) continue
                    val size = f[5].toLongOrNull() ?: continue
                    map[f[0]] = Meta(
                        tierLabel = f[1],
                        fileName = f[2],
                        displayName = f[3],
                        specSummary = f[4],
                        sizeBytes = size,
                        sha256 = f[6]
                    )
                }
                return map.ifEmpty { null }
            }

            private val FALLBACK_META: Map<String, Meta> = mapOf(
                "tiny_q5_1" to Meta(
                    tierLabel = "LOW",
                    fileName = "ggml-tiny-q5_1.bin",
                    displayName = "Whisper Tiny Q5_1 (~31 MB)",
                    specSummary = "Min RAM 3 GB · Paling cepat & ringan, akurasi dasar",
                    sizeBytes = 32_152_673L,
                    sha256 = "818710568da3ca15689e31a743197b520007872ff9576237bda97bd1b469c3d7"
                ),
                "base_q5_1" to Meta(
                    tierLabel = "STANDARD",
                    fileName = "ggml-base-q5_1.bin",
                    displayName = "Whisper Base Q5_1 (~57 MB)",
                    specSummary = "Min RAM 4 GB · Seimbang untuk HP kelas menengah",
                    sizeBytes = 59_707_625L,
                    sha256 = "422f1ae452ade6f30a004d7e5c6a43195e4433bc370bf23fac9cc591f01a8898"
                ),
                "small_q5_1" to Meta(
                    tierLabel = "OPTIMAL",
                    fileName = "ggml-small-q5_1.bin",
                    displayName = "Whisper Small Q5_1 (~181 MB)",
                    specSummary = "Min RAM 6 GB (64-bit) · Sweet-spot terbaik: cepat & akurat ID/gaul",
                    sizeBytes = 190_085_487L,
                    sha256 = "ae85e4a935d7a567bd102fe55afc16bb595bdb618e11b2fc7591bc08120411bb"
                ),
                "medium_id_q5_0" to Meta(
                    tierLabel = "ID FORMAL",
                    fileName = "ggml-model-medium-id-q5_0.bin",
                    displayName = "Whisper Medium ID Q5_0 (~514 MB)",
                    specSummary = "Min RAM 8 GB (64-bit) · Fine-tune Bahasa Indonesia baku (Apache 2.0)",
                    sizeBytes = 539_212_467L,
                    sha256 = "da09c51f05f78a727d37325e2d1ad7b78c20597593215276e820cd7fa1e92e0f"
                ),
                "large_v3_turbo_q5_0" to Meta(
                    tierLabel = "HIGH / TURBO",
                    fileName = "ggml-large-v3-turbo-q5_0.bin",
                    displayName = "Large-v3 Turbo Q5_0 (~547 MB)",
                    specSummary = "Min RAM 8 GB (64-bit) · Akurasi tinggi kelas Large-v3, decoder cepat",
                    sizeBytes = 574_041_195L,
                    sha256 = "394221709cd5ad1f40c46e6031ca61bce88931e6e088c188294c6d5a55ffa7e2"
                ),
                "large_v3_turbo_q8_0" to Meta(
                    tierLabel = "MAX",
                    fileName = "ggml-large-v3-turbo-q8_0.bin",
                    displayName = "Large-v3 Turbo Q8_0 (~834 MB)",
                    specSummary = "Min RAM 12 GB (64-bit Flagship) · Akurasi maksimal Bahasa Indonesia & gaul",
                    sizeBytes = 874_188_075L,
                    sha256 = "317eb69c11673c9de1e1f0d459b253999804ec71ac4c23c17ecf5fbe24e259a1"
                )
            )
        }
    }

    private val executor by lazy { Executors.newSingleThreadExecutor() }
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

    fun modelsDir(context: Context): File =
        File(context.applicationContext.filesDir, "whisper-models").apply { mkdirs() }

    fun modelFile(context: Context, variant: ModelVariant): File =
        File(modelsDir(context), variant.fileName)

    fun isModelInstalled(context: Context, variant: ModelVariant): Boolean {
        val f = modelFile(context, variant)
        return f.isFile && f.length() == variant.sizeBytes
    }

    fun activeModelFile(context: Context, preferredId: String?): Pair<ModelVariant, File>? {
        val preferred = ModelVariant.fromId(preferredId)
        if (isModelInstalled(context, preferred)) {
            return preferred to modelFile(context, preferred)
        }
        for (variant in ModelVariant.entries.reversed()) {
            if (isModelInstalled(context, variant)) {
                return variant to modelFile(context, variant)
            }
        }
        return null
    }

    fun deleteModel(context: Context, variant: ModelVariant) {
        val f = modelFile(context, variant)
        if (f.exists()) f.delete()
        val part = File(f.parentFile, "${f.name}.part")
        if (part.exists()) part.delete()
    }

    fun deleteAllModels(context: Context) {
        modelsDir(context).listFiles()?.forEach { it.delete() }
    }

    fun downloadModelAsync(
        context: Context,
        variant: ModelVariant,
        cancelled: () -> Boolean,
        onProgress: (done: Long, total: Long) -> Unit,
        onComplete: (Result<File>) -> Unit
    ) {
        val appCtx = context.applicationContext
        executor.execute {
            val result = runCatching {
                val target = modelFile(appCtx, variant)
                if (isModelInstalled(appCtx, variant)) {
                    mainHandler.post { onProgress(variant.sizeBytes, variant.sizeBytes) }
                    return@runCatching target
                }
                val part = File(target.parentFile, "${target.name}.part").apply { delete() }
                try {
                    VerifiedDownloader.stream(
                        variant.url,
                        "WBoard-model-downloader"
                    ) { input, contentLength ->
                        val total = if (contentLength > 0) contentLength else variant.sizeBytes
                        var done = 0L
                        var lastReport = 0L
                        part.outputStream().use { out ->
                            val buf = ByteArray(64 * 1024)
                            while (true) {
                                if (cancelled()) throw IllegalStateException("Cancelled")
                                val read = input.read(buf)
                                if (read <= 0) break
                                out.write(buf, 0, read)
                                done += read
                                val now = System.currentTimeMillis()
                                if (now - lastReport >= 120 || done == total) {
                                    lastReport = now
                                    val snapDone = done
                                    mainHandler.post { onProgress(snapDone, total) }
                                }
                            }
                        }
                    }
                    if (part.length() != variant.sizeBytes) {
                        throw IllegalStateException(
                            "Incomplete download (${part.length()} / ${variant.sizeBytes} bytes)"
                        )
                    }
                    if (!VerifiedDownloader.sha256Matches(part, variant.sha256)) {
                        throw IllegalStateException("Model SHA-256 verification failed")
                    }
                    if (target.exists()) target.delete()
                    if (!part.renameTo(target)) {
                        throw IllegalStateException("Failed to save Whisper model")
                    }
                    target
                } catch (t: Throwable) {
                    part.delete()
                    throw t
                }
            }
            mainHandler.post { onComplete(result) }
        }
    }
}
