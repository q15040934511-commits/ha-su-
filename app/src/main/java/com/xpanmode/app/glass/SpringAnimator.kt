package com.xpanmode.app.glass

import android.view.Choreographer
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * 可中断的弹簧动画：触控反馈立即开始，中途改目标不丢速度。
 *
 * 参考方向是 Android DynamicAnimation / Fluid Interface 的物理模型：
 * 用刚度与阻尼比描述运动，而不是写死时长和贝塞尔曲线。
 * 这里自己实现一个最小积分器，避免为了一个动画给相机工程
 * 新增依赖；如果以后工程引入 androidx.dynamicanimation，
 * 可以把内部实现换成 SpringAnimation，对外接口不变。
 *
 * 流畅的关键不是弹得夸张，而是：
 * - 按下立刻响应；
 * - 改目标时保留当前速度；
 * - 接近目标时自然收住，不来回抖。
 */
class SpringAnimator(
    initialValue: Float,
    private val stiffness: Float = 320f,
    private val dampingRatio: Float = 0.86f,
    private val onUpdate: (Float) -> Unit,
) {
    var value: Float = initialValue
        private set
    private var velocity: Float = 0f
    private var target: Float = initialValue
    private var running = false
    private var lastFrameNanos: Long = 0L
    private val choreographer = Choreographer.getInstance()

    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!running) return
            val dt = if (lastFrameNanos == 0L) {
                1f / 60f
            } else {
                ((frameTimeNanos - lastFrameNanos) / 1_000_000_000f)
                    .coerceIn(0.001f, 0.032f)
            }
            lastFrameNanos = frameTimeNanos
            step(dt)
            onUpdate(value)
            if (isSettled()) {
                value = target
                velocity = 0f
                running = false
                onUpdate(value)
            } else {
                choreographer.postFrameCallback(this)
            }
        }
    }

    /** 改目标时保留速度，这就是可中断。 */
    fun animateTo(newTarget: Float, initialVelocity: Float? = null) {
        target = newTarget
        if (initialVelocity != null) velocity = initialVelocity
        if (!running) {
            running = true
            lastFrameNanos = 0L
            choreographer.postFrameCallback(frameCallback)
        }
    }

    fun snapTo(newValue: Float) {
        cancel()
        value = newValue
        target = newValue
        velocity = 0f
        onUpdate(value)
    }

    fun cancel() {
        running = false
        choreographer.removeFrameCallback(frameCallback)
    }

    private fun step(dt: Float) {
        // 半隐式欧拉积分：先更新速度，再更新位置，稳定性足够做 UI 弹簧。
        val damping = 2f * dampingRatio * sqrt(stiffness)
        val acceleration = -stiffness * (value - target) - damping * velocity
        velocity += acceleration * dt
        value += velocity * dt
    }

    private fun isSettled(): Boolean =
        abs(value - target) < 0.001f && abs(velocity) < 0.01f
}
