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
        val packed = WBoardRust.nativeEvaluateDevice(totalRamGb, cpuCores, is64Bit)
        val fields = packed.split(WBoardRust.SEP)
        val optimalId = fields.getOrElse(0) { ModelVariant.SMALL_Q5_1.id }
        val maxId = fields.getOrElse(1) { ModelVariant.SMALL_Q5_1.id }
        return SpecReport(
            totalRamGb = totalRamGb,
            cpuCores = cpuCores,
            is64Bit = is64Bit,
            optimalModel = ModelVariant.fromId(optimalId),
            maxSupportedModel = ModelVariant.fromId(maxId)
        )
    }
}
