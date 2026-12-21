package com.xpanmode.app.patch

import com.xpanmode.app.prototype.CameraThemePolicy

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.view.TextureView
import android.view.View
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max
import kotlin.math.min

/**
 * Samples only the live TextureView content (not the decor tree), then draws a
 * real blurred backdrop into panel bounds. This avoids recursive self-capture.
 * Sampling is downscaled and throttled; all attached panels share one frame.
 */
class FrostedBackdropSampler {
    private val main = Handler(Looper.getMainLooper())
    private var textureRef: WeakReference<TextureView>? = null
    private var frame: Bitmap? = null
    private val attached = WeakHashMap<View, AdaptiveFrostedPanelDrawable>()
    private val blurWorker = Executors.newSingleThreadExecutor { task ->
        Thread(task, "hk62-frosted-blur").apply { isDaemon = true }
    }
    private val processing = AtomicBoolean(false)
    @Volatile private var generation = 0
    private var running = false

    private val sampleTask = object : Runnable {
        override fun run() {
            if (!running) return
            val texture = textureRef?.get()
            if (texture != null && texture.isAvailable && texture.width > 0 && texture.height > 0) {
                try {
                    val targetWidth = min(320, texture.width).coerceAtLeast(96)
                    val targetHeight = (targetWidth.toFloat() * texture.height / texture.width)
                        .toInt().coerceAtLeast(48)
                    val raw = texture.getBitmap(targetWidth, targetHeight)
                    if (raw != null) {
                        if (processing.compareAndSet(false, true)) {
                            val token = generation
                            blurWorker.execute {
                                var blurred: Bitmap? = null
                                try {
                                    blurred = boxBlur(raw, 4)
                                } catch (_: Throwable) {
                                    // A failed blur leaves the previous frame in place.
                                } finally {
                                    if (!raw.isRecycled) raw.recycle()
                                }
                                main.post {
                                    processing.set(false)
                                    val result = blurred
                                    if (result != null && running && generation == token) {
                                        val previous = frame
                                        frame = result
                                        if (previous != null && previous !== result && !previous.isRecycled) previous.recycle()
                                        attached.values.forEach { it.invalidateSelf() }
                                    } else if (result != null && !result.isRecycled) {
                                        result.recycle()
                                    }
                                }
                            }
                        } else if (!raw.isRecycled) {
                            raw.recycle()
                        }
                    }
                } catch (_: Throwable) {
                    // TextureView may be between surface destruction/recreation.
                }
            }
            main.postDelayed(this, 90L)
        }
    }

    fun start(texture: TextureView?) {
        textureRef = texture?.let(::WeakReference)
        if (running) return
        generation++
        running = true
        main.removeCallbacks(sampleTask)
        main.post(sampleTask)
    }

    fun updateTexture(texture: TextureView?) {
        textureRef = texture?.let(::WeakReference)
    }

    fun stop() {
        running = false
        generation++
        main.removeCallbacks(sampleTask)
        textureRef = null
        attached.values.forEach { it.setFrame(null) }
        val old = frame
        frame = null
        if (old != null && !old.isRecycled) old.recycle()
    }

    fun attach(view: View, theme: CameraThemePolicy, radiusPx: Float): Drawable {
        val existing = attached[view]
        if (existing != null && existing.themeKey == theme.key && existing.cornerRadiusPx == radiusPx) {
            existing.invalidateSelf()
            return existing
        }
        val drawable = AdaptiveFrostedPanelDrawable(
            target = view,
            textureProvider = { textureRef?.get() },
            frameProvider = { frame },
            theme = theme,
            cornerRadiusPx = radiusPx
        )
        attached[view] = drawable
        view.background = drawable
        return drawable
    }

    fun restyle(theme: CameraThemePolicy) {
        val targets = attached.keys.toList()
        targets.forEach { target ->
            if (target != null) {
                val old = attached[target]
                val radius = old?.cornerRadiusPx ?: 0f
                attach(target, theme, radius)
            }
        }
    }

    private fun boxBlur(source: Bitmap, radius: Int): Bitmap {
        val width = source.width
        val height = source.height
        val input = IntArray(width * height)
        val horizontal = IntArray(width * height)
        val output = IntArray(width * height)
        source.getPixels(input, 0, width, 0, 0, width, height)
        val span = radius * 2 + 1

        for (y in 0 until height) {
            for (x in 0 until width) {
                var r = 0; var g = 0; var b = 0; var a = 0
                var samples = 0
                for (offset in -radius..radius) {
                    val sx = (x + offset).coerceIn(0, width - 1)
                    val color = input[y * width + sx]
                    r += Color.red(color); g += Color.green(color)
                    b += Color.blue(color); a += Color.alpha(color); samples++
                }
                horizontal[y * width + x] = Color.argb(a / samples, r / samples, g / samples, b / samples)
            }
        }
        for (y in 0 until height) {
            for (x in 0 until width) {
                var r = 0; var g = 0; var b = 0; var a = 0
                for (offset in -radius..radius) {
                    val sy = (y + offset).coerceIn(0, height - 1)
                    val color = horizontal[sy * width + x]
                    r += Color.red(color); g += Color.green(color)
                    b += Color.blue(color); a += Color.alpha(color)
                }
                output[y * width + x] = Color.argb(a / span, r / span, g / span, b / span)
            }
        }
        return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also {
            it.setPixels(output, 0, width, 0, 0, width, height)
        }
    }
}

/** Drawable backing for both right-side camera panels and new settings cards. */
private class AdaptiveFrostedPanelDrawable(
    target: View,
    private val textureProvider: () -> TextureView?,
    private val frameProvider: () -> Bitmap?,
    private val theme: CameraThemePolicy,
    val cornerRadiusPx: Float
) : Drawable() {
    private val targetRef = WeakReference(target)
    val themeKey: String get() = theme.key
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val imagePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val tintPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val edgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f
    }
    private val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var alpha = 255

    override fun draw(canvas: Canvas) {
        val bounds = bounds
        if (bounds.isEmpty) return
        val rect = RectF(bounds)
        val clipPath = android.graphics.Path().apply {
            addRoundRect(rect, cornerRadiusPx, cornerRadiusPx, android.graphics.Path.Direction.CW)
        }
        val clipSave = canvas.save()
        canvas.clipPath(clipPath)
        val base = if (theme.dark) 0xFF101215.toInt() else 0xFFE8EBEE.toInt()
        fillPaint.color = base
        canvas.drawRoundRect(rect, cornerRadiusPx, cornerRadiusPx, fillPaint)

        val texture = textureProvider()
        val bitmap = frameProvider()
        val target = targetRef.get()
        if (texture != null && bitmap != null && !bitmap.isRecycled &&
            target != null && texture.width > 0 && texture.height > 0
        ) {
            val textureLocation = IntArray(2)
            val targetLocation = IntArray(2)
            texture.getLocationOnScreen(textureLocation)
            target.getLocationOnScreen(targetLocation)
            val intersection = Rect(
                max(textureLocation[0], targetLocation[0]),
                max(textureLocation[1], targetLocation[1]),
                min(textureLocation[0] + texture.width, targetLocation[0] + target.width),
                min(textureLocation[1] + texture.height, targetLocation[1] + target.height)
            )
            if (intersection.width() > 0 && intersection.height() > 0) {
                val sx = bitmap.width.toFloat() / texture.width
                val sy = bitmap.height.toFloat() / texture.height
                val source = Rect(
                    ((intersection.left - textureLocation[0]) * sx).toInt().coerceIn(0, bitmap.width - 1),
                    ((intersection.top - textureLocation[1]) * sy).toInt().coerceIn(0, bitmap.height - 1),
                    ((intersection.right - textureLocation[0]) * sx).toInt().coerceIn(1, bitmap.width),
                    ((intersection.bottom - textureLocation[1]) * sy).toInt().coerceIn(1, bitmap.height)
                )
                val destination = RectF(
                    bounds.left.toFloat() + (intersection.left - targetLocation[0]).toFloat(),
                    bounds.top.toFloat() + (intersection.top - targetLocation[1]).toFloat(),
                    bounds.left.toFloat() + (intersection.right - targetLocation[0]).toFloat(),
                    bounds.top.toFloat() + (intersection.bottom - targetLocation[1]).toFloat()
                )
                val save = canvas.save()
                canvas.clipRect(rect)
                canvas.drawBitmap(bitmap, source, destination, imagePaint)
                canvas.restoreToCount(save)
            }
        }

        tintPaint.color = theme.surfaceTint
        tintPaint.alpha = (Color.alpha(theme.surfaceTint) * alpha / 255)
        canvas.drawRoundRect(rect, cornerRadiusPx, cornerRadiusPx, tintPaint)

        if (!theme.minimal) {
            sheenPaint.shader = LinearGradient(
                rect.left, rect.top, rect.left, rect.top + rect.height() * 0.65f,
                intArrayOf(0x2AFFFFFF, 0x06FFFFFF, 0x00000000),
                floatArrayOf(0f, 0.42f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawRoundRect(rect, cornerRadiusPx, cornerRadiusPx, sheenPaint)
            sheenPaint.shader = null
        }

        if (Color.alpha(theme.edgeColor) > 0) {
            edgePaint.color = theme.edgeColor
            edgePaint.alpha = Color.alpha(theme.edgeColor) * alpha / 255
            canvas.drawRoundRect(
                RectF(rect.left + 0.5f, rect.top + 0.5f, rect.right - 0.5f, rect.bottom - 0.5f),
                cornerRadiusPx, cornerRadiusPx, edgePaint
            )
        }
        canvas.restoreToCount(clipSave)
    }

    fun setFrame(@Suppress("UNUSED_PARAMETER") bitmap: Bitmap?) = invalidateSelf()

    override fun setAlpha(value: Int) { alpha = value.coerceIn(0, 255); invalidateSelf() }
    override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) { tintPaint.colorFilter = colorFilter; invalidateSelf() }
    @Suppress("DEPRECATION")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
