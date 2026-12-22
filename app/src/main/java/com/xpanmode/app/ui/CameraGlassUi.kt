package com.xpanmode.app.ui

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.xpanmode.app.glass.BackdropSampler
import com.xpanmode.app.glass.FrostedGlassView
import com.xpanmode.app.glass.GlassConfig
import com.xpanmode.app.glass.SpringAnimator

/**
 * Hassle Kam 相机玻璃 UI 层。
 *
 * 只做界面与动画，不碰 Camera2 生命周期、拍照管线和录像管线。
 * 原 MainActivity 的四个动作原样保留：
 * 拍照、开始/停止录像、JPEG/RAW 切换、切换镜头。
 * 变化的是组织方式：预览铺满，控件以自适应磨砂玻璃浮在画面上，
 * 模式指示器、快门、设置面板全部用可中断弹簧驱动。
 */
class CameraGlassUi(
    private val context: Context,
    private val preview: TextureView,
    private val callbacks: Callbacks,
    private val config: GlassConfig = GlassConfig(),
) {
    interface Callbacks {
        fun onCapture()
        fun onToggleRecording()
        fun onToggleFormat()
        fun onSwitchCamera()
        fun onModeChanged(videoMode: Boolean)
    }

    val root: FrameLayout = FrameLayout(context)
    private val density = context.resources.displayMetrics.density
    private fun dp(value: Int): Int = (value * density).toInt()

    private val glassViews = mutableListOf<FrostedGlassView>()
    private lateinit var statusText: TextView
    private lateinit var formatSegment: SegmentedControl
    private lateinit var modeSegment: SegmentedControl
    private lateinit var shutterCore: View
    private lateinit var sheet: FrostedGlassView
    private lateinit var sheetFormatText: TextView
    private var videoMode = false
    private var recording = false
    private var controlsEnabled = true

    private val sampler = BackdropSampler(preview, config) { frame ->
        glassViews.forEach { it.updateBackdrop(frame) }
        // 可读性优先：背景很亮时文字转深色，靠平滑亮度避免跳变。
        val dark = frame.smoothedLuminance > 0.78f
        statusText.setTextColor(if (dark) Color.rgb(36, 51, 47) else Color.WHITE)
    }

    init {
        build()
    }

    fun startBackdrop() = sampler.start()
    fun stopBackdrop() = sampler.stop()

    fun setStatus(text: String) {
        statusText.text = text
    }

    fun setFormatLabel(isRaw: Boolean) {
        formatSegment.select(if (isRaw) 1 else 0, animate = true)
        sheetFormatText.text = if (isRaw) "RAW / DNG" else "JPEG"
    }

    fun setRecording(value: Boolean) {
        recording = value
        sampler.setRecording(value)
        animateShutterCore()
    }

    fun setControlsEnabled(enabled: Boolean) {
        controlsEnabled = enabled
        root.alpha = if (enabled) 1f else 0.55f
    }

    private fun build() {
        root.setBackgroundColor(Color.BLACK)
        root.addView(
            preview,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )
        root.addView(buildTopBar(), topBarParams())
        root.addView(buildBottomDock(), bottomDockParams())
        sheet = buildSheet()
        root.addView(sheet, sheetParams())
        root.viewTreeObserver.addOnGlobalLayoutListener { syncBackdropOffsets() }
    }

    private fun glass(radiusDp: Float = config.cornerRadiusDp): FrostedGlassView =
        FrostedGlassView(context, config, radiusDp).also { glassViews += it }

    private fun buildTopBar(): View {
        val bar = glass(999f)
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), 0, dp(8), 0)
        }
        statusText = TextView(context).apply {
            text = "等待相机预览…"
            textSize = 14f
            setTextColor(Color.WHITE)
            setShadowLayer(8f, 0f, 1f, Color.argb(70, 0, 0, 0))
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        row.addView(statusText, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        formatSegment = SegmentedControl(context, listOf("JPEG", "RAW")) {
            if (controlsEnabled) callbacks.onToggleFormat()
        }
        row.addView(formatSegment.view)
        val settings = TextView(context).apply {
            text = "设置"
            textSize = 13f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(10), dp(12), dp(10))
            setOnClickListener { showSheet(true) }
        }
        row.addView(settings)
        bar.addView(row, FrameLayout.LayoutParams(-1, -1))
        return bar
    }

    private fun buildBottomDock(): View {
        val dock = glass(34f)
        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(18), dp(14), dp(18), dp(18))
        }
        modeSegment = SegmentedControl(context, listOf("照片", "录像")) { index ->
            videoMode = index == 1
            animateShutterCore()
            callbacks.onModeChanged(videoMode)
        }
        column.addView(modeSegment.view)

        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(14), 0, 0)
        }
        row.addView(glassButton("最近", 52) { /* 最近照片入口，接入相册时再填 */ }, LinearLayout.LayoutParams(dp(52), dp(52)))
        row.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
        row.addView(buildShutter(), LinearLayout.LayoutParams(dp(84), dp(84)))
        row.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
        row.addView(glassButton("切换", 52) {
            if (controlsEnabled) callbacks.onSwitchCamera()
        }, LinearLayout.LayoutParams(dp(52), dp(52)))
        column.addView(
            row,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )
        dock.addView(column, FrameLayout.LayoutParams(-1, -2))
        return dock
    }

    private fun buildShutter(): View {
        val outer = glass(999f)
        shutterCore = View(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.WHITE)
            }
        }
        outer.addView(
            shutterCore,
            FrameLayout.LayoutParams(dp(64), dp(64), Gravity.CENTER),
        )
        val scaleSpring = SpringAnimator(1f, stiffness = 420f, dampingRatio = 0.72f) {
            outer.scaleX = it
            outer.scaleY = it
        }
        outer.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> scaleSpring.animateTo(0.92f)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                    scaleSpring.animateTo(1f)
            }
            false
        }
        outer.setOnClickListener {
            if (!controlsEnabled && !recording) return@setOnClickListener
            if (videoMode) callbacks.onToggleRecording() else callbacks.onCapture()
        }
        outer.layoutParams = LinearLayout.LayoutParams(dp(84), dp(84))
        return outer
    }

    private fun animateShutterCore() {
        val targetSize = if (recording) dp(34) else dp(64)
        val startSize = shutterCore.width.takeIf { it > 0 } ?: dp(64)
        val spring = SpringAnimator(startSize.toFloat(), stiffness = 300f, dampingRatio = 0.84f) { value ->
            val size = value.toInt().coerceAtLeast(dp(24))
            shutterCore.layoutParams = FrameLayout.LayoutParams(size, size, Gravity.CENTER)
            val drawable = shutterCore.background as? GradientDrawable
            drawable?.cornerRadius = if (recording) dp(11).toFloat() else size / 2f
            drawable?.setColor(if (recording) Color.rgb(255, 90, 82) else Color.WHITE)
        }
        spring.animateTo(targetSize.toFloat())
    }

    private fun buildSheet(): FrostedGlassView {
        val panel = glass(30f)
        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(18))
        }
        column.addView(TextView(context).apply {
            text = "相机设置"
            textSize = 16f
            setTextColor(Color.WHITE)
        })
        sheetFormatText = TextView(context).apply {
            text = "JPEG"
            textSize = 13f
            setTextColor(Color.WHITE)
            setPadding(0, dp(12), 0, dp(4))
        }
        column.addView(sheetFormatText)
        column.addView(TextView(context).apply {
            text = "录像规格 · 1080p60 · AAC"
            textSize = 13f
            setTextColor(Color.WHITE)
            setPadding(0, dp(4), 0, dp(14))
        })
        val close = TextView(context).apply {
            text = "完成"
            gravity = Gravity.CENTER
            textSize = 14f
            setTextColor(Color.WHITE)
            setPadding(0, dp(12), 0, dp(12))
            setOnClickListener { showSheet(false) }
        }
        column.addView(close)
        panel.addView(column, FrameLayout.LayoutParams(-1, -2))
        panel.translationY = dp(420).toFloat()
        panel.alpha = 0f
        return panel
    }

    private val sheetSpring by lazy {
        SpringAnimator(dp(420).toFloat(), stiffness = 260f, dampingRatio = 0.88f) {
            sheet.translationY = it
            sheet.alpha = 1f - (it / dp(420)).coerceIn(0f, 1f)
        }
    }

    private fun showSheet(show: Boolean) {
        sheetSpring.animateTo(if (show) 0f else dp(420).toFloat())
    }

    private fun glassButton(label: String, sizeDp: Int, action: () -> Unit): View {
        val button = glass(999f)
        val text = TextView(context).apply {
            text = label
            textSize = 12f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
        }
        button.addView(text, FrameLayout.LayoutParams(-1, -1))
        button.setOnClickListener { action() }
        button.layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
        return button
    }

    private fun syncBackdropOffsets() {
        if (preview.width <= 0 || preview.height <= 0) return
        val previewLocation = IntArray(2)
        preview.getLocationInWindow(previewLocation)
        glassViews.forEach { glass ->
            val location = IntArray(2)
            glass.getLocationInWindow(location)
            glass.backdropOffsetX = location[0] - previewLocation[0]
            glass.backdropOffsetY = location[1] - previewLocation[1]
            glass.backdropPreviewWidth = preview.width
            glass.backdropPreviewHeight = preview.height
        }
    }

    private fun topBarParams() = FrameLayout.LayoutParams(-1, dp(54), Gravity.TOP).apply {
        setMargins(dp(16), dp(16), dp(16), 0)
    }

    private fun bottomDockParams() = FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply {
        setMargins(dp(16), 0, dp(16), dp(18))
    }

    private fun sheetParams() = FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply {
        setMargins(dp(14), 0, dp(14), dp(14))
    }

    /**
     * 分段控件：指示器用弹簧滑动，文字保持清晰，不进模糊层。
     */
    private inner class SegmentedControl(
        context: Context,
        labels: List<String>,
        private val onSelect: (Int) -> Unit,
    ) {
        val view: FrameLayout = FrameLayout(context)
        private val indicator = View(context).apply {
            background = GradientDrawable().apply {
                cornerRadius = dp(999).toFloat()
                setColor(Color.argb(225, 255, 255, 255))
            }
        }
        private val buttons = mutableListOf<TextView>()
        private var selected = 0
        private val indicatorSpring = SpringAnimator(0f, stiffness = 340f, dampingRatio = 0.86f) {
            indicator.translationX = it
        }

        init {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(dp(4), dp(4), dp(4), dp(4))
            }
            labels.forEachIndexed { index, label ->
                val button = TextView(context).apply {
                    text = label
                    textSize = 13f
                    gravity = Gravity.CENTER
                    setPadding(dp(18), dp(8), dp(18), dp(8))
                    setOnClickListener { select(index, animate = true); onSelect(index) }
                }
                buttons += button
                row.addView(button)
            }
            view.addView(indicator, FrameLayout.LayoutParams(dp(64), dp(34), Gravity.CENTER_VERTICAL))
            view.addView(row)
            view.post { select(0, animate = false) }
        }

        fun select(index: Int, animate: Boolean) {
            selected = index
            buttons.forEachIndexed { i, button ->
                button.setTextColor(
                    if (i == selected) Color.rgb(41, 65, 60) else Color.WHITE,
                )
            }
            val button = buttons.getOrNull(index)
            if (button != null && button.width > 0) {
                indicator.layoutParams = FrameLayout.LayoutParams(
                    button.width, dp(34), Gravity.CENTER_VERTICAL
                )
            }
            val target = button?.left?.toFloat() ?: 0f
            if (animate) indicatorSpring.animateTo(target) else indicatorSpring.snapTo(target)
        }
    }
}
