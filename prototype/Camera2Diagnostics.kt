package com.xpanmode.app.prototype

import android.content.Context
import android.graphics.SurfaceTexture
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraMetadata
import android.os.Build
import android.util.Size
import java.util.Locale

/**
 * Builds a text diagnostic report from the device's public Camera2 metadata.
 *
 * This report does not open a camera and does not change any camera setting.
 * It is intended to be copied from the target phone before deciding whether
 * 60 FPS preview and specific recording stream combinations are realistic.
 */
object Camera2Diagnostics {
    fun createReport(context: Context): String {
        val manager = context.getSystemService(Context.CAMERA_SERVICE)
            as android.hardware.camera2.CameraManager
        val out = StringBuilder()

        out.appendLine("设备：${Build.MANUFACTURER} ${Build.MODEL}")
        out.appendLine("Android API：${Build.VERSION.SDK_INT}")
        out.appendLine("相机数量：${manager.cameraIdList.size}")
        out.appendLine()

        for (id in manager.cameraIdList) {
            out.appendLine("========== Camera ID $id ==========")
            val c = try {
                manager.getCameraCharacteristics(id)
            } catch (t: Throwable) {
                out.appendLine("读取失败：${t.message}")
                out.appendLine()
                continue
            }

            val facing = when (c.get(CameraCharacteristics.LENS_FACING)) {
                CameraCharacteristics.LENS_FACING_BACK -> "后置"
                CameraCharacteristics.LENS_FACING_FRONT -> "前置"
                CameraCharacteristics.LENS_FACING_EXTERNAL -> "外接"
                else -> "未知"
            }
            out.appendLine("方向：$facing")
            out.appendLine("硬件级别：${c.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL)}")
            out.appendLine("传感器方向：${c.get(CameraCharacteristics.SENSOR_ORIENTATION)}")
            out.appendLine("逻辑多摄：${c.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)
                ?.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA) == true}")
            out.appendLine("物理镜头 ID：${c.physicalCameraIds.joinToString().ifBlank { "无" }}")

            val fpsRanges = c.get(
                CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES
            ).orEmpty()
            out.appendLine("AE FPS 范围：${fpsRanges.joinToString { "[${it.lower},${it.upper}]" }.ifBlank { "未公开" }}")
            val sessionKeys = try { c.getAvailableSessionKeys() } catch (_: Exception) { null }
            val fpsIsSessionKey = sessionKeys?.contains(
                android.hardware.camera2.CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE
            ) == true
            out.appendLine("AE FPS 是否为 Session Key：$fpsIsSessionKey")

            val map = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            if (map == null) {
                out.appendLine("StreamConfigurationMap：未公开")
                out.appendLine()
                continue
            }

            out.appendLine("预览 SurfaceTexture 尺寸（前 12 项）：")
            val previewSizes = map.getOutputSizes(SurfaceTexture::class.java)
                ?.sortedByDescending { it.width.toLong() * it.height }
                .orEmpty()
                .take(12)
            if (previewSizes.isEmpty()) {
                out.appendLine("  无")
            } else {
                previewSizes.forEach { size ->
                    val minNs = safeMinDuration(map, size)
                    val fps = if (minNs > 0L) {
                        String.format(Locale.US, "%.2f", 1_000_000_000.0 / minNs)
                    } else {
                        "未知"
                    }
                    out.appendLine("  ${size.width}x${size.height} · minFrame=${minNs}ns · 理论上限=${fps} FPS")
                }
            }

            out.appendLine("JPEG 输出尺寸（前 6 项）：")
            val jpegSizes = map.getOutputSizes(ImageFormat.JPEG)
                ?.sortedByDescending { it.width.toLong() * it.height }
                .orEmpty()
                .take(6)
            jpegSizes.forEach { size ->
                val minNs = try { map.getOutputMinFrameDuration(ImageFormat.JPEG, size) } catch (_: Exception) { 0L }
                val stallNs = try { map.getOutputStallDuration(ImageFormat.JPEG, size) } catch (_: Exception) { 0L }
                out.appendLine("  ${size.width}x${size.height} · minFrame=${minNs}ns · stall=${stallNs}ns")
            }

            val hasRaw = c.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)
                ?.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_RAW) == true
            out.appendLine("RAW 能力：$hasRaw")
            if (hasRaw) {
                val rawSizes = map.getOutputSizes(ImageFormat.RAW_SENSOR)
                    ?.sortedByDescending { it.width.toLong() * it.height }
                    .orEmpty()
                    .take(4)
                rawSizes.forEach { size ->
                    val minNs = try { map.getOutputMinFrameDuration(ImageFormat.RAW_SENSOR, size) } catch (_: Exception) { 0L }
                    out.appendLine("  RAW ${size.width}x${size.height} · minFrame=${minNs}ns")
                }
            }
            out.appendLine()
        }

        out.appendLine("========== 视频编码器 ==========")
        listOf(
            Triple(1920, 1080, 30),
            Triple(1920, 1080, 60),
            Triple(3840, 2160, 30)
        ).forEach { (w, h, fps) ->
            val encoders = VideoEncoderCapabilities.findAvcEncoders(w, h, fps)
            out.appendLine("${w}x${h}@${fps}: ${if (encoders.isEmpty()) "无匹配 AVC 编码器" else encoders.joinToString { "${it.name} (硬件加速=${it.hardwareAccelerated})" }}")
        }
        return out.toString()
    }

    private fun safeMinDuration(
        map: android.hardware.camera2.params.StreamConfigurationMap,
        size: Size
    ): Long = try {
        map.getOutputMinFrameDuration(SurfaceTexture::class.java, size)
    } catch (_: Exception) {
        0L
    }
}
