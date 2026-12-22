package com.xpanmode.app.glass

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.TextureView
import kotlin.math.max

/**
 * 背景输入层：只负责取得玻璃后方的真实画面，不决定材质外观。
 *
 * 相机预览在 ha-su- 里是 TextureView。它和 SurfaceView 不同，
 * 内容以纹理参与 View 合成，并且 TextureView 提供 getBitmap()。
 * 但这不等于可以每帧免费捕获：getBitmap 有同步与拷贝成本，
 * 所以这里严格限频、限尺寸，并且只采一小张图供所有玻璃共享，
 * 学的是 Telegram 多玻璃共享一次 capture、区域合并的思路，
 * 不是每个控件各采一次。
 *
 * 证据状态：源码已核对（TextureView API 与仓库结构），
 * 尚未在 iQOO Z9 上测量捕获完整性、延迟和帧时间。
 */
class BackdropSampler(
    private val preview: TextureView,
    private val config: GlassConfig = GlassConfig(),
    private val onFrame: (BackdropFrame) -> Unit,
) {
    data class BackdropFrame(
        /** 整幅预览的低分辨率采样图，玻璃按自身位置裁剪对应区域。 */
        val bitmap: Bitmap,
        /** 全局平均亮度 0..1，已经过时间平滑。 */
        val smoothedLuminance: Float,
        val timestampMs: Long,
    )

    private val handler = Handler(Looper.getMainLooper())
    private var running = false
    private var recording = false
    private var smoothedLuminance = 0.5f
    private var hasLuminance = false

    private val tick = object : Runnable {
        override fun run() {
            if (!running) return
            captureOnce()
            val interval = if (recording) {
                config.backdropSampleIntervalRecordingMs
            } else {
                config.backdropSampleIntervalMs
            }
            handler.postDelayed(this, interval)
        }
    }

    fun start() {
        if (running) return
        running = true
        handler.post(tick)
    }

    fun stop() {
        running = false
        handler.removeCallbacks(tick)
    }

    fun setRecording(value: Boolean) {
        recording = value
    }

    private fun captureOnce() {
        if (!preview.isAvailable || preview.width <= 0 || preview.height <= 0) return
        val sampleWidth = config.backdropSampleWidth
        val sampleHeight = max(
            1,
            (sampleWidth.toFloat() * preview.height / preview.width).toInt(),
        )
        val bitmap = try {
            preview.getBitmap(sampleWidth, sampleHeight)
        } catch (_: Exception) {
            null
        } ?: return

        val luminance = regionLuminance(bitmap)
        smoothedLuminance = if (!hasLuminance) {
            hasLuminance = true
            luminance
        } else {
            // 时间滤波：背景轻微变化时，表面参数不能一帧一跳。
            smoothedLuminance +
                (luminance - smoothedLuminance) * config.luminanceSmoothing
        }
        onFrame(
            BackdropFrame(
                bitmap = bitmap,
                smoothedLuminance = smoothedLuminance.coerceIn(0f, 1f),
                timestampMs = System.currentTimeMillis(),
            ),
        )
    }

    /**
     * 5x5 网格采样取亮度中位附近的值。
     * 这是 Backdrop 示例的低成本基线思路：不用单个中心像素，
     * 避免被一个高光点误导；它不是严格的线性光度测量。
     */
    private fun regionLuminance(bitmap: Bitmap): Float {
        val values = FloatArray(25)
        var index = 0
        for (row in 0 until 5) {
            for (col in 0 until 5) {
                val x = ((col + 0.5f) * bitmap.width / 5f).toInt().coerceAtMost(bitmap.width - 1)
                val y = ((row + 0.5f) * bitmap.height / 5f).toInt().coerceAtMost(bitmap.height - 1)
                val pixel = bitmap.getPixel(x, y)
                val r = (pixel shr 16 and 0xFF) / 255f
                val g = (pixel shr 8 and 0xFF) / 255f
                val b = (pixel and 0xFF) / 255f
                values[index++] = 0.2126f * r + 0.7152f * g + 0.0722f * b
            }
        }
        values.sort()
        // 取中位数，抗局部高光和暗角。
        return values[values.size / 2]
    }
}
