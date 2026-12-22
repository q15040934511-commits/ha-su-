package com.xpanmode.app.glass

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.view.View
import android.widget.FrameLayout
import kotlin.math.roundToInt
import kotlin.random.Random

/**
 * 材质层：一块自适应磨砂玻璃。
 *
 * 绘制顺序严格对应仓库的六层模型：
 * 1. 背景输入：BackdropSampler 给的低分辨率真实预览采样；
 * 2. 漫射：小图放大 + 双线性过滤，柔化高频细节，保留大尺度明暗；
 * 3. 表面响应：Tint 不透明度随平滑后的背景亮度在小区间内映射；
 * 4. 微纹理：预生成的稳定颗粒 tile，不逐帧随机；
 * 5. 边界：顶部弯月高光 + 底部弱反光 + 细轮廓，克制不塑料；
 * 6. 清晰内容：子 View 在 super.onDraw 之后正常绘制，不进模糊链路。
 *
 * 明确不做的事：
 * - 不把 RenderEffect 自模糊叫 backdrop blur；
 * - 不预先模糊一张照片冒充玻璃；
 * - 默认不开折射、色散、液态拉伸。
 *
 * 没有背景帧时降级为半透明表面，优先可读性，不伪造背景细节。
 */
class FrostedGlassView(
    context: Context,
    private val config: GlassConfig = GlassConfig(),
    private val cornerRadiusDp: Float = config.cornerRadiusDp,
) : FrameLayout(context) {

    private val density = resources.displayMetrics.density
    private val cornerRadiusPx = cornerRadiusDp * density

    private var backdrop: Bitmap? = null
    private var previousBackdrop: Bitmap? = null
    private var backdropBlend = 1f
    private var smoothedLuminance = 0.5f

    /** 本控件在预览坐标系中的位置，由外部布局完成后注入。 */
    var backdropOffsetX: Int = 0
    var backdropOffsetY: Int = 0
    var backdropPreviewWidth: Int = 0
    var backdropPreviewHeight: Int = 0

    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        isFilterBitmap = true
        isDither = true
    }
    private val tintPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = density
    }
    private val grainPaint = Paint().apply { alpha = (config.grainAlpha * 255).roundToInt() }
    private val clipPath = Path()
    private val bounds = RectF()
    private val grainTile: Bitmap = makeStableGrainTile()

    init {
        setWillNotDraw(false)
        elevation = 10f * density
        outlineProvider = object : android.view.ViewOutlineProvider() {
            override fun getOutline(view: View, outline: android.graphics.Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, cornerRadiusPx)
            }
        }
        clipToOutline = false
    }

    fun updateBackdrop(frame: BackdropSampler.BackdropFrame) {
        previousBackdrop = backdrop
        backdrop = frame.bitmap
        smoothedLuminance = frame.smoothedLuminance
        // 新旧采样交叉淡化，避免低频采样看起来一跳一跳。
        backdropBlend = 0f
        animateBlendToOne()
        invalidate()
    }

    private fun animateBlendToOne() {
        // 用系统帧回调做短交叉淡化，不另起线程。
        postOnAnimation(object : Runnable {
            override fun run() {
                backdropBlend = (backdropBlend + 0.14f).coerceAtMost(1f)
                invalidate()
                if (backdropBlend < 1f) postOnAnimation(this)
            }
        })
    }

    override fun onDraw(canvas: Canvas) {
        bounds.set(0f, 0f, width.toFloat(), height.toFloat())
        clipPath.reset()
        clipPath.addRoundRect(bounds, cornerRadiusPx, cornerRadiusPx, Path.Direction.CW)

        canvas.save()
        canvas.clipPath(clipPath)
        drawBackdrop(canvas)
        drawTint(canvas)
        drawGrain(canvas)
        canvas.restore()

        drawRim(canvas)
        super.onDraw(canvas)
    }

    private fun drawBackdrop(canvas: Canvas) {
        val current = backdrop
        if (current == null || backdropPreviewWidth <= 0 || backdropPreviewHeight <= 0) {
            // 降级：没有真实背景输入时只给中性半透明表面。
            tintPaint.color = Color.argb(46, 255, 255, 255)
            canvas.drawRect(bounds, tintPaint)
            return
        }
        previousBackdrop?.let { previous ->
            bitmapPaint.alpha = 255
            drawCropped(canvas, previous)
        }
        bitmapPaint.alpha = (backdropBlend * 255).roundToInt().coerceIn(0, 255)
        drawCropped(canvas, current)
        bitmapPaint.alpha = 255
    }

    private fun drawCropped(canvas: Canvas, bitmap: Bitmap) {
        val scaleX = bitmap.width.toFloat() / backdropPreviewWidth
        val scaleY = bitmap.height.toFloat() / backdropPreviewHeight
        val src = Rect(
            (backdropOffsetX * scaleX).roundToInt().coerceIn(0, bitmap.width - 1),
            (backdropOffsetY * scaleY).roundToInt().coerceIn(0, bitmap.height - 1),
            ((backdropOffsetX + width) * scaleX).roundToInt().coerceIn(1, bitmap.width),
            ((backdropOffsetY + height) * scaleY).roundToInt().coerceIn(1, bitmap.height),
        )
        if (src.width() <= 0 || src.height() <= 0) return
        canvas.drawBitmap(bitmap, src, bounds, bitmapPaint)
    }

    private fun drawTint(canvas: Canvas) {
        // 暗背景下适度提高明亮响应，亮背景下收一点，避免白成一片。
        // 映射区间故意很窄，自适应不能盖过材质本身。
        val t = 1f - smoothedLuminance
        val alpha = config.tintAlphaMin +
            (config.tintAlphaMax - config.tintAlphaMin) * t
        tintPaint.shader = LinearGradient(
            0f, 0f, width.toFloat(), height.toFloat(),
            Color.argb((alpha * 255).roundToInt(), 255, 255, 255),
            Color.argb(((alpha * 0.55f) * 255).roundToInt(), 255, 255, 255),
            Shader.TileMode.CLAMP,
        )
        canvas.drawRect(bounds, tintPaint)
        tintPaint.shader = null
    }

    private fun drawGrain(canvas: Canvas) {
        if (config.grainAlpha <= 0f) return
        var y = 0
        while (y < height) {
            var x = 0
            while (x < width) {
                canvas.drawBitmap(grainTile, x.toFloat(), y.toFloat(), grainPaint)
                x += grainTile.width
            }
            y += grainTile.height
        }
    }

    private fun drawRim(canvas: Canvas) {
        // 外轮廓：细、弱。
        rimPaint.shader = null
        rimPaint.color = Color.argb((config.rimAlpha * 0.55f * 255).roundToInt(), 255, 255, 255)
        val inset = rimPaint.strokeWidth / 2f
        canvas.drawRoundRect(
            RectF(inset, inset, width - inset, height - inset),
            cornerRadiusPx, cornerRadiusPx, rimPaint,
        )
        // 顶部弯月高光：只在上沿出现，模拟玻璃上缘受光。
        rimPaint.shader = LinearGradient(
            0f, 0f, 0f, height.toFloat(),
            Color.argb((config.rimAlpha * 255).roundToInt(), 255, 255, 255),
            Color.argb(0, 255, 255, 255),
            Shader.TileMode.CLAMP,
        )
        canvas.drawRoundRect(
            RectF(inset, inset, width - inset, height - inset),
            cornerRadiusPx, cornerRadiusPx, rimPaint,
        )
        rimPaint.shader = null
    }

    private fun makeStableGrainTile(): Bitmap {
        // 固定种子：颗粒空间稳定，不随帧游动。
        val size = 128
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val random = Random(20261221)
        for (y in 0 until size) {
            for (x in 0 until size) {
                val v = 235 + random.nextInt(21)
                bitmap.setPixel(x, y, Color.argb(255, v, v, v))
            }
        }
        return bitmap
    }
}
