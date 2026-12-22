package com.xpanmode.app.glass

/**
 * Adaptive Frosted Glass 的材质参数集中入口。
 *
 * 依据 Adaptive-Frosted-Glass 仓库的材质原则：
 * - 背景输入、漫射、表面响应、微纹理、边界、清晰内容层必须分开控制；
 * - 透明白色磨砂为主，不用厚重彩色不透明块冒充玻璃；
 * - 折射 / 色散默认关闭，它们是可选实验，不是默认风格；
 * - 颗粒默认极弱且空间稳定，绝不逐帧随机。
 *
 * 这里的数值是第一版可调起点，不是已测量的最佳参数。
 */
data class GlassConfig(
    /** 背景采样宽度。越小漫射越强、成本越低；先用小图放大做柔和漫射。 */
    val backdropSampleWidth: Int = 96,
    /** 背景采样间隔。相机预览是高频动态背景，不能每帧 readback。 */
    val backdropSampleIntervalMs: Long = 160L,
    /** 录像时进一步降低采样频率，优先保护录像管线。 */
    val backdropSampleIntervalRecordingMs: Long = 420L,
    /** 透明白色 Tint 的基础不透明度范围，由背景亮度在区间内平滑映射。 */
    val tintAlphaMin: Float = 0.10f,
    val tintAlphaMax: Float = 0.26f,
    /** 稳定微纹理强度。0 = 关闭；第一版只给一点点，避免脏和闪。 */
    val grainAlpha: Float = 0.028f,
    /** 边缘高光强度。克制，避免塑料描边感。 */
    val rimAlpha: Float = 0.34f,
    val cornerRadiusDp: Float = 28f,
    /** 亮度时间平滑系数，越小越稳、响应越慢。防止表面闪烁跳变。 */
    val luminanceSmoothing: Float = 0.18f,
) {
    init {
        require(backdropSampleWidth in 32..256)
        require(tintAlphaMin in 0f..1f && tintAlphaMax in tintAlphaMin..1f)
        require(grainAlpha in 0f..0.12f)
        require(rimAlpha in 0f..1f)
        require(luminanceSmoothing in 0.01f..1f)
    }
}
