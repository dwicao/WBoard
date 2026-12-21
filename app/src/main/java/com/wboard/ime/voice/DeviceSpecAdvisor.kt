package com.wboard.ime.voice

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import com.wboard.ime.bridge.WBoardRust
import com.wboard.ime.voice.WhisperModelManager.ModelVariant

/**
 * Shell facade over the Rust device advisor (`device.rs`): this layer only
 * gathers RAM/cores/ABI from Android; the model-tier recommendation rules
 * run in Rust.
 */
object DeviceSpecAdvisor {

    data class SpecReport(
        val totalRamGb: Float,
        val cpuCores: Int,
        val is64Bit: Boolean,
        val optimalModel: ModelVariant,
        val maxSupportedModel: ModelVariant
    )

    fun inspect(context: Context): SpecReport {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        am?.getMemoryInfo(memInfo)
        val ramGb = memInfo.totalMem / (1024f * 1024f * 1024f)
        val cores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
        val is64Bit = Build.SUPPORTED_64_BIT_ABIS.isNotEmpty()
        return evaluate(ramGb, cores, is64Bit)
    }

    fun evaluate(totalRamGb: Float, cpuCores: Int, is64Bit: Boolean): SpecReport {
        if (WBoardRust.available) {
            val packed = runCatching {
                WBoardRust.nativeEvaluateDevice(totalRamGb, cpuCores, is64Bit)
            }.getOrDefault("")
            val fields = packed.split(WBoardRust.SEP)
            if (fields.size >= 2) {
                return SpecReport(
                    totalRamGb = totalRamGb,
                    cpuCores = cpuCores,
                    is64Bit = is64Bit,
                    optimalModel = ModelVariant.fromId(fields[0]),
                    maxSupportedModel = ModelVariant.fromId(fields[1])
                )
            }
        }
        // Fallback tiers mirroring device.rs, for when the Rust
        // library failed to load.
        val (optimal, max) = when {
            !is64Bit || totalRamGb < 3.5f ->
                ModelVariant.TINY_Q5_1 to ModelVariant.BASE_Q5_1
            totalRamGb < 5.5f ->
                ModelVariant.BASE_Q5_1 to ModelVariant.SMALL_Q5_1
            totalRamGb < 10.5f ->
                ModelVariant.SMALL_Q5_1 to ModelVariant.LARGE_V3_TURBO_Q5_0
            else ->
                ModelVariant.SMALL_Q5_1 to ModelVariant.LARGE_V3_TURBO_Q8_0
        }
        return SpecReport(
            totalRamGb = totalRamGb,
            cpuCores = cpuCores,
            is64Bit = is64Bit,
            optimalModel = optimal,
            maxSupportedModel = max
        )
    }
}
