package com.xpanmode.app.patch

import android.Manifest
import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CaptureRequest
import android.net.Uri
import android.media.MediaCodec
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.os.SystemClock
import android.util.Log
import android.util.Range
import android.util.Size
import android.view.Gravity
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.xpanmode.app.prototype.VideoMediaStorePublisher
import com.xpanmode.app.prototype.VideoRecordingController
import com.xpanmode.app.prototype.VideoEncoderCapabilities
import com.xpanmode.app.prototype.CameraFpsPolicy
import com.xpanmode.app.prototype.VideoControlPolicy
import com.xpanmode.app.prototype.CameraThemePolicy
import java.io.File
import java.lang.ref.WeakReference
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.WeakHashMap
import java.util.concurrent.Executor
import java.util.concurrent.Executors

/**
 * Adds video capture to the original Hassle Kam 6.2 Activity at runtime.
 * It does not replace MainActivity, CameraLayout, CameraController, or the
 * original photo pipeline. Reflection is deliberately limited to the known
 * 6.2 fields verified against the supplied APK.
 */
class VideoPatchApplication : Application(), Application.ActivityLifecycleCallbacks {

    companion object {
        private const val REQUEST_AUDIO = 0x4D2
        private const val PREFS = "hk_video_patch"
        private const val KEY_VIDEO_MODE = "video_mode"
        private const val KEY_VIDEO_PROFILE = "video_profile"
        private const val KEY_VIDEO_EIS = "video_eis"
        private const val KEY_INSTANT_CAPTURE = "instant_capture"
        private const val KEY_CAMERA_THEME = "camera_theme"
        private const val MODE_TAG = "hk62.video.mode.card"
        private const val PROFILE_TAG = "hk62.video.profile.card"
        private const val MOMENT_TAG = "hk62.photo.moment.card"
        private const val THEME_TAG = "hk62.camera.theme.card"

        @Volatile private var instance: VideoPatchApplication? = null

        /** Called before the original Controller returns because its photo Session is closed. */
        @JvmStatic
        fun onOriginalCameraControlsChanged(cameraController: Any) {
            instance?.onOriginalCameraControlsChangedInternal(cameraController)
        }

        /** Called after the original focusAt() has queued its AF/AE region update. */
        @JvmStatic
        fun onOriginalTapFocusRequested(cameraController: Any) {
            instance?.onOriginalTapFocusRequestedInternal(cameraController)
        }

        /** Called after Hassle Kam applies its original negative filter to the frozen preview. */
        @JvmStatic
        fun captureInstantFrame(activity: Activity) {
            instance?.captureInstantFrameInternal(activity)
        }

        /** Called after PhotoProcessor creates the normal MediaStore entry. */
        @JvmStatic
        fun replaceInstantPhoto(activity: Activity, saved: Any?) {
            instance?.replaceInstantPhotoInternal(activity, saved)
        }

        /** Called by the small smali hook inserted in MainActivity's permission callback. */
        @JvmStatic
        fun onAudioPermissionResult(activity: Activity, grantResults: IntArray) {
            val app = instance ?: return
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                app.beginRecording(activity)
            } else {
                Toast.makeText(activity, "未获得麦克风权限，录像未启动。", Toast.LENGTH_LONG).show()
            }
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private var currentActivity: WeakReference<Activity>? = null
    private var watchRunnable: Runnable? = null
    private val hookedViews = WeakHashMap<View, Boolean>()
    @Volatile private var activeController: VideoRecordingController? = null
    @Volatile private var activeOriginalCameraController: Any? = null
    @Volatile private var ownerActivity: WeakReference<Activity>? = null
    private val warnedPreview60 = WeakHashMap<Activity, Boolean>()
    private var recordingShutter: WeakReference<View>? = null
    private var originalShutterForeground: Drawable? = null
    private var originalShutterAlpha = 1f
    private val pendingInstantFrames = WeakHashMap<Activity, Bitmap>()
    private val glassSampler = FrostedBackdropSampler()
    private val originalPreviewBufferSizes = WeakHashMap<TextureView, Size>()
    private val originalFrameVisibility = WeakHashMap<View, Int>()
    private var appliedThemeKey: String? = null
    @Volatile private var lastTorchState: Int? = null
    @Volatile private var lastMeasuredFps = 0.0
    @Volatile private var lastEisState: Boolean? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        registerActivityLifecycleCallbacks(this)
    }

    override fun onActivityResumed(activity: Activity) {
        if (!isTargetActivity(activity)) return
        currentActivity = WeakReference(activity)
        startWatching(activity)
    }

    override fun onActivityPaused(activity: Activity) {
        if (currentActivity?.get() === activity) {
            watchRunnable?.let(main::removeCallbacks)
            watchRunnable = null
            currentActivity = null
        }
        glassSampler.stop()
        appliedThemeKey = null
        // MainActivity closes its Camera2 device in onPause(). Cancel the patch
        // session too, so codec/audio resources are not left running in background.
        val controller = activeController
        if (ownerActivity?.get() === activity && controller != null &&
            controller.state != VideoRecordingController.State.IDLE &&
            controller.state != VideoRecordingController.State.STOPPING
        ) {
            controller.cancel()
        }
    }

    override fun onActivityDestroyed(activity: Activity) {
        if (currentActivity?.get() === activity) currentActivity = null
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
    override fun onActivityStarted(activity: Activity) {}
    override fun onActivityStopped(activity: Activity) {}
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}

    private fun onOriginalCameraControlsChangedInternal(cameraController: Any) {
        if (activeOriginalCameraController !== cameraController) return
        activeController?.updateOriginalControls()
    }

    private fun onOriginalTapFocusRequestedInternal(cameraController: Any) {
        if (activeOriginalCameraController !== cameraController) return
        activeController?.triggerOriginalTapFocus()
    }

    private fun isTargetActivity(activity: Activity): Boolean =
        activity.javaClass.name == "com.xpanmode.app.MainActivity"

    private fun startWatching(activity: Activity) {
        watchRunnable?.let(main::removeCallbacks)
        val task = object : Runnable {
            override fun run() {
                if (activity.isFinishing || currentActivity?.get() !== activity) return
                attachOriginalControls(activity)
                injectModeSelector(activity)
                injectVideoProfileSelector(activity)
                injectMomentCaptureCard(activity)
                injectThemeSelector(activity)
                val texture = readField(activity, "ui")?.let { invokeNoArg(it, "getTexture") } as? TextureView
                glassSampler.updateTexture(texture)
                glassSampler.start(texture)
                applyCameraTheme(activity)
                enforcePreview60(activity)
                main.postDelayed(this, 320L)
            }
        }
        watchRunnable = task
        main.post(task)
    }

    /** Request a fixed 60fps repeating preview whenever the original photo session is active. */
    private fun enforcePreview60(activity: Activity) {
        if (activeController != null || activity.isFinishing) return
        val camera = readField(activity, "cam") ?: return
        val chars = readField(camera, "chars") as? CameraCharacteristics ?: return
        val cameraHandler = readField(camera, "handler") as? Handler ?: return
        val session = readField(camera, "session") as? CameraCaptureSession ?: return
        val builder = readField(camera, "previewBuilder") as? CaptureRequest.Builder ?: return
        val callback = readField(camera, "repeatCb") as? CameraCaptureSession.CaptureCallback ?: return

        val ranges = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
            ?.toList().orEmpty()
        val preview60 = ranges.firstOrNull { it.lower == 60 && it.upper == 60 }
        if (preview60 == null) {
            if (warnedPreview60.put(activity, true) == null) {
                Log.w("HK62Camera", "No preview FPS range reaching 60 was advertised: $ranges")
            }
            return
        }

        val current = try { builder.get(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE) }
        catch (_: Throwable) { null }
        if (current == preview60) return

        cameraHandler.post {
            if (activeController != null || activity.isFinishing) return@post
            try {
                builder.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, preview60)
                session.setRepeatingRequest(builder.build(), callback, cameraHandler)
            } catch (t: Throwable) {
                Log.w("HK62Camera", "Preview FPS request not accepted: $preview60", t)
            }
        }
    }

    private fun attachOriginalControls(activity: Activity) {
        val ui = readField(activity, "ui") ?: return
        val shutter = invokeNoArg(ui, "getShutter") as? View ?: return
        if (hookedViews.put(shutter, true) == null) {
            shutter.setOnTouchListener { view, event ->
                if (!isVideoMode(activity)) {
                    false // Photo mode is delegated to Hassle Kam's original click listener.
                } else {
                    when (event.actionMasked) {
                        MotionEvent.ACTION_DOWN -> {
                            view.isPressed = true
                            view.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
                        }
                        MotionEvent.ACTION_UP -> {
                            view.isPressed = false
                            toggleRecording(activity)
                        }
                        MotionEvent.ACTION_CANCEL -> view.isPressed = false
                    }
                    true
                }
            }
        }

        val gear = invokeNoArg(ui, "getGear") as? View ?: return
        if (hookedViews.put(gear, true) == null) {
            gear.setOnTouchListener { _, event ->
                val state = activeController?.state
                val recording = state == VideoRecordingController.State.PREPARING ||
                    state == VideoRecordingController.State.RECORDING ||
                    state == VideoRecordingController.State.STOPPING
                if (recording) {
                    if (event.actionMasked == MotionEvent.ACTION_UP) {
                        Toast.makeText(activity, "请先停止录像，再打开设置。", Toast.LENGTH_SHORT).show()
                    }
                    true
                } else {
                    false
                }
            }
        }
    }

    private fun injectModeSelector(activity: Activity) {
        val settings = readField(activity, "settings") as? ViewGroup ?: return
        if (settings.visibility != View.VISIBLE) return
        val scroll = findDescendant(settings) { it is ScrollView } as? ScrollView ?: return
        val column = findContentColumn(scroll) ?: return
        if (column.findViewWithTag<View>(MODE_TAG) == null) {
            val card = buildModeCard(activity).apply { tag = MODE_TAG }
            val lp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(activity, 10) }
            column.addView(card, minOf(2, column.childCount), lp)
        }
    }

    private fun injectVideoProfileSelector(activity: Activity) {
        val settings = readField(activity, "settings") as? ViewGroup ?: return
        if (settings.visibility != View.VISIBLE) return
        val scroll = findDescendant(settings) { it is ScrollView } as? ScrollView ?: return
        val column = findContentColumn(scroll) ?: return
        if (column.findViewWithTag<View>(PROFILE_TAG) != null) return
        val card = buildVideoProfileCard(activity).apply { tag = PROFILE_TAG }
        val lp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(activity, 10) }
        column.addView(card, minOf(3, column.childCount), lp)
    }

    private fun injectMomentCaptureCard(activity: Activity) {
        val settings = readField(activity, "settings") as? ViewGroup ?: return
        if (settings.visibility != View.VISIBLE) return
        val scroll = findDescendant(settings) { it is ScrollView } as? ScrollView ?: return
        val column = findContentColumn(scroll) ?: return
        if (column.findViewWithTag<View>(MOMENT_TAG) != null) return
        val card = buildMomentCaptureCard(activity).apply { tag = MOMENT_TAG }
        val lp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(activity, 10) }
        column.addView(card, minOf(4, column.childCount), lp)
    }

    private fun buildMomentCaptureCard(activity: Activity): View {
        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(activity, 15), dp(activity, 13), dp(activity, 15), dp(activity, 13))
        }
        val title = TextView(activity).apply {
            text = "显影瞬间捕获"
            textSize = 14f
            setTextColor(Color.WHITE)
            typeface = android.graphics.Typeface.DEFAULT_BOLD
        }
        val hint = TextView(activity).apply {
            text = "保存快门冻结时原版反相滤镜处理后的画面，替换普通成片，不额外生成第二张。"
            textSize = 11.5f
            setTextColor(0xFF9C9CA4.toInt())
            setPadding(0, dp(activity, 3), 0, dp(activity, 10))
        }
        val toggle = TextView(activity).apply {
            gravity = Gravity.CENTER
            textSize = 13f
            setPadding(dp(activity, 12), dp(activity, 11), dp(activity, 12), dp(activity, 11))
            isClickable = true
            isFocusable = true
        }
        fun refresh() {
            val enabled = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_INSTANT_CAPTURE, false)
            val theme = selectedTheme(activity)
            toggle.text = if (enabled) "显影瞬间捕获：开启" else "显影瞬间捕获：关闭"
            toggle.setTextColor(if (enabled) theme.primaryText else theme.secondaryText)
            toggle.background = rounded(
                if (enabled) theme.accent else if (theme.dark) 0xFF24272B.toInt() else 0xE2FFFFFF.toInt(),
                dp(activity, 11),
                theme.edgeColor
            )
        }
        toggle.setOnClickListener {
            val prefs = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            prefs.edit().putBoolean(
                KEY_INSTANT_CAPTURE,
                !prefs.getBoolean(KEY_INSTANT_CAPTURE, false)
            ).apply()
            refresh()
        }
        refresh()
        card.addView(title)
        card.addView(hint)
        card.addView(toggle)
        return card
    }

    private fun findContentColumn(scroll: ScrollView): LinearLayout? {
        val child = if (scroll.childCount > 0) scroll.getChildAt(0) else return null
        return findDescendant(child) {
            it is LinearLayout && it.orientation == LinearLayout.VERTICAL && it.childCount >= 3
        } as? LinearLayout
    }

    private fun findDescendant(root: View, predicate: (View) -> Boolean): View? {
        if (predicate(root)) return root
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                val found = findDescendant(root.getChildAt(i), predicate)
                if (found != null) return found
            }
        }
        return null
    }

    private fun buildModeCard(activity: Activity): View {
        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(activity, 15), dp(activity, 13), dp(activity, 15), dp(activity, 13))
        }
        val title = TextView(activity).apply {
            text = "拍摄模式"
            textSize = 14f
            setTextColor(Color.WHITE)
            typeface = android.graphics.Typeface.DEFAULT_BOLD
        }
        val hint = TextView(activity).apply {
            text = "选择照片或录像；录像使用原来的快门开始和停止。"
            textSize = 11.5f
            setTextColor(0xFF9C9CA4.toInt())
            setPadding(0, dp(activity, 3), 0, dp(activity, 10))
        }
        val selector = buildAnimatedSelector(
            activity = activity,
            labels = listOf("照片", "录像"),
            selectedIndex = if (isVideoMode(activity)) 1 else 0
        ) { index ->
            setVideoMode(activity, index == 1)
        }
        card.addView(title)
        card.addView(hint)
        card.addView(selector)
        return card
    }

    private fun buildVideoProfileCard(activity: Activity): View {
        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(activity, 15), dp(activity, 13), dp(activity, 15), dp(activity, 13))
        }
        val title = TextView(activity).apply {
            text = "录像规格"
            textSize = 14f
            setTextColor(Color.WHITE)
            typeface = android.graphics.Typeface.DEFAULT_BOLD
        }
        val hint = TextView(activity).apply {
            text = "默认 1080p · 60fps；4K · 30fps 优先保留细节。"
            textSize = 11.5f
            setTextColor(0xFF9C9CA4.toInt())
            setPadding(0, dp(activity, 3), 0, dp(activity, 10))
        }
        val selected = selectedVideoPreset(activity)
        val selector = buildAnimatedSelector(
            activity = activity,
            labels = listOf("4K · 30fps", "1080p · 60fps"),
            selectedIndex = if (selected == VideoPreset.UHD_4K_30) 0 else 1
        ) { index ->
            val preset = if (index == 0) VideoPreset.UHD_4K_30 else VideoPreset.FHD_1080_60
            activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY_VIDEO_PROFILE, preset.key).apply()
        }
        val eisToggle = TextView(activity).apply {
            gravity = Gravity.CENTER
            textSize = 12.5f
            setPadding(dp(activity, 12), dp(activity, 10), dp(activity, 12), dp(activity, 10))
            isClickable = true
            isFocusable = true
            setOnClickListener {
                val prefs = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                val enabled = !prefs.getBoolean(KEY_VIDEO_EIS, false)
                prefs.edit().putBoolean(KEY_VIDEO_EIS, enabled).apply()
                refreshEisText(this, enabled)
            }
        }
        refreshEisText(eisToggle, activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_VIDEO_EIS, false))
        card.addView(title)
        card.addView(hint)
        card.addView(selector)
        card.addView(eisToggle)
        return card
    }

    private fun refreshEisText(view: TextView, enabled: Boolean) {
        val theme = selectedTheme(view.context as Activity)
        view.text = if (enabled) "电子防抖 EIS：开启（设备支持时生效）" else "电子防抖 EIS：关闭"
        view.setTextColor(if (enabled) theme.primaryText else theme.secondaryText)
        view.background = rounded(
            if (enabled) theme.accent else if (theme.dark) 0xFF24272B.toInt() else 0xE2FFFFFF.toInt(),
            dp(view.context, 10), theme.edgeColor
        )
    }

    /**
     * Segmented control with a restrained sliding indicator. The easing has a
     * short glide and a controlled settle; it deliberately avoids a large bounce.
     */
    private fun buildAnimatedSelector(
        activity: Activity,
        labels: List<String>,
        selectedIndex: Int,
        onSelected: (Int) -> Unit
    ): View {
        val theme = selectedTheme(activity)
        val track = FrameLayout(activity).apply {
            background = rounded(
                if (theme.dark) 0xA8202327.toInt() else 0xA8FFFFFF.toInt(),
                dp(activity, 11), theme.edgeColor
            )
            clipToOutline = true
        }
        val indicator = View(activity).apply {
            background = rounded(theme.accent, dp(activity, 9))
        }
        track.addView(indicator, FrameLayout.LayoutParams(1, dp(activity, 42), Gravity.TOP or Gravity.LEFT))

        val buttons = ArrayList<TextView>()
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        labels.forEachIndexed { index, label ->
            val button = TextView(activity).apply {
                text = label
                gravity = Gravity.CENTER
                textSize = 13f
                setPadding(dp(activity, 4), dp(activity, 11), dp(activity, 4), dp(activity, 11))
                isClickable = true
                isFocusable = true
            }
            button.setOnClickListener {
                moveSelector(track, indicator, buttons, index, true, activity)
                onSelected(index)
            }
            buttons += button
            row.addView(button, LinearLayout.LayoutParams(0, dp(activity, 42), 1f))
        }
        track.addView(row, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        track.post {
            moveSelector(track, indicator, buttons, selectedIndex, false, activity)
        }
        return track
    }

    private fun moveSelector(
        track: FrameLayout,
        indicator: View,
        buttons: List<TextView>,
        index: Int,
        animate: Boolean,
        activity: Activity
    ) {
        if (track.width <= 0 || buttons.isEmpty()) {
            track.post { moveSelector(track, indicator, buttons, index, false, activity) }
            return
        }
        val slot = track.width.toFloat() / buttons.size
        val lp = indicator.layoutParams as FrameLayout.LayoutParams
        lp.width = slot.toInt().coerceAtLeast(1)
        lp.height = track.height.coerceAtLeast(dp(activity, 42))
        indicator.layoutParams = lp
        val target = slot * index
        indicator.animate().cancel()
        if (animate) {
            indicator.scaleX = 0.985f
            indicator.animate()
                .translationX(target)
                .scaleX(1f)
                .setDuration(340L)
                .setInterpolator(ElasticSettleInterpolator())
                .start()
        } else {
            indicator.translationX = target
            indicator.scaleX = 1f
        }
        buttons.forEachIndexed { i, button ->
            val theme = selectedTheme(activity)
            button.setTextColor(if (i == index) theme.primaryText else theme.secondaryText)
            button.typeface = if (i == index) {
                android.graphics.Typeface.DEFAULT_BOLD
            } else {
                android.graphics.Typeface.DEFAULT
            }
        }
    }

    private class ElasticSettleInterpolator : android.view.animation.Interpolator {
        override fun getInterpolation(input: Float): Float {
            val t = input.coerceIn(0f, 1f)
            val end = 1f - kotlin.math.exp(-7.5f) * kotlin.math.cos(10f)
            val value = 1f - kotlin.math.exp(-7.5f * t) * kotlin.math.cos(10f * t)
            return value / end
        }
    }

    private fun rounded(color: Int, radius: Int, stroke: Int = 0): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = radius.toFloat()
            if (stroke != 0) setStroke(dp(applicationContext, 1), stroke)
        }

    private fun toggleRecording(activity: Activity) {
        val controller = activeController
        when (controller?.state) {
            VideoRecordingController.State.RECORDING -> controller.stop()
            VideoRecordingController.State.PREPARING,
            VideoRecordingController.State.STOPPING -> {
                Toast.makeText(activity, "相机正在处理，请稍候。", Toast.LENGTH_SHORT).show()
            }
            VideoRecordingController.State.ERROR -> {
                Toast.makeText(activity, "录像资源仍在清理，暂时不能重新开始。", Toast.LENGTH_LONG).show()
            }
            else -> {
                if (activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                    activity.requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQUEST_AUDIO)
                } else {
                    beginRecording(activity)
                }
            }
        }
    }

    private enum class VideoPreset(
        val key: String,
        val width: Int,
        val height: Int,
        val fps: Int,
        val desiredBitRate: Int,
        val displayName: String
    ) {
        UHD_4K_30("4k30", 3840, 2160, 30, 45_000_000, "4K 30fps"),
        FHD_1080_60("1080p60", 1920, 1080, 60, 20_000_000, "1080p 60fps")
    }

    private fun selectedVideoPreset(activity: Activity): VideoPreset {
        val key = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_VIDEO_PROFILE, VideoPreset.FHD_1080_60.key)
        return VideoPreset.values().firstOrNull { it.key == key }
            ?: VideoPreset.FHD_1080_60
    }

    private data class Profile(
        val size: Size,
        val previewSize: Size,
        val fps: Int,
        val range: Range<Int>,
        val bitRate: Int,
        val highSpeed: Boolean
    )

    /**
     * Standard profiles require a fixed normal Camera2 AE range.
     * Preview and encoder stream durations are checked independently; a codec
     * capability alone does not prove the combined camera session can sustain.
     */
    private fun chooseProfile(chars: CameraCharacteristics, preset: VideoPreset): Profile? {
        val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return null
        val requestedSize = Size(preset.width, preset.height)
        val standardSizes = try {
            map.getOutputSizes(MediaCodec::class.java)?.toList().orEmpty()
        } catch (_: Throwable) {
            emptyList()
        }
        val size = standardSizes.firstOrNull { it == requestedSize } ?: return null

        val normalRanges = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
            ?.toList().orEmpty()
        val exactRange = normalRanges.firstOrNull {
            it.lower == preset.fps && it.upper == preset.fps
        }
        val selectedRange = when {
            exactRange != null -> exactRange
            preset.fps >= 60 -> null
            else -> normalRanges
                .filter { it.lower <= preset.fps && it.upper == preset.fps }
                .maxByOrNull { it.lower }
        } ?: return null
        if (preset.fps >= 60 &&
            !VideoControlPolicy.hasExactFpsRange(
                normalRanges.map { it.lower to it.upper },
                preset.fps
            )
        ) return null
        if (preset.fps < 60 &&
            !VideoControlPolicy.hasRangeCappedAt(
                normalRanges.map { it.lower to it.upper },
                preset.fps
            )
        ) return null

        val encoderDurationNs = try {
            map.getOutputMinFrameDuration(MediaCodec::class.java, size)
        } catch (_: Throwable) {
            0L
        }
        if (!VideoControlPolicy.frameDurationSupports(preset.fps, encoderDurationNs)) {
            Log.w(
                "HK62Camera",
                "Encoder output duration is unknown or exceeds the target frame budget: " +
                    encoderDurationNs + "ns for " + preset.fps + "fps"
            )
            return null
        }

        val previewSelection = CameraFpsPolicy.choose(
            characteristics = chars,
            targetAspectRatio = preset.width.toFloat() / preset.height.toFloat(),
            targetFps = preset.fps,
            maxWidth = minOf(1920, preset.width),
            maxHeight = minOf(1440, preset.height),
            requireExactRange = preset.fps >= 60,
            requireKnownDuration = true
        )
        val previewSize = previewSelection.size ?: run {
            Log.w("HK62Camera", "No compatible preview stream: " + previewSelection.reason)
            return null
        }
        val previewDurationNs = previewSelection.minimumFrameDurationNs ?: return null
        if (!VideoControlPolicy.frameDurationSupports(
                preset.fps,
                previewDurationNs,
                encoderDurationNs
            )
        ) return null

        val encoders = try {
            VideoEncoderCapabilities.findAvcEncoders(size.width, size.height, preset.fps)
        } catch (_: Throwable) {
            emptyList()
        }
        val encoder = encoders.firstOrNull { it.hardwareAccelerated }
            ?: encoders.firstOrNull()
            ?: return null

        return Profile(
            size = size,
            previewSize = previewSize,
            fps = preset.fps,
            range = selectedRange,
            bitRate = preset.desiredBitRate.coerceIn(encoder.minBitRate, encoder.maxBitRate),
            highSpeed = false
        )
    }

    private fun beginRecording(activity: Activity) {
        if (activeController != null && activeController?.state != VideoRecordingController.State.IDLE) return
        if (activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            activity.requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQUEST_AUDIO)
            return
        }

        val camera = readField(activity, "cam") ?: run {
            Toast.makeText(activity, "未能取得原相机控制器。", Toast.LENGTH_LONG).show()
            return
        }
        val device = readField(camera, "device") as? CameraDevice
        val chars = readField(camera, "chars") as? CameraCharacteristics
        val cameraHandler = readField(camera, "handler") as? Handler
        val previewSurface = readField(camera, "previewSurface") as? Surface
        val physicalId = readField(camera, "physicalId") as? String
        val oldSession = readField(camera, "session") as? CameraCaptureSession

        if (device == null || chars == null || cameraHandler == null || previewSurface == null || oldSession == null) {
            Toast.makeText(activity, "取景画面尚未准备完成，请稍后再按快门。", Toast.LENGTH_LONG).show()
            return
        }

        val preset = selectedVideoPreset(activity)
        val profile = chooseProfile(chars, preset)
        if (profile == null) {
            Toast.makeText(
                activity,
                "当前镜头或编码器未公开支持所选的 ${preset.displayName} 固定帧率组合；未自动降级。",
                Toast.LENGTH_LONG
            ).show()
            return
        }

        val sensor = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 0
        val rotation = displayRotation(activity)
        val displayDegrees = rotation * 90
        val facing = chars.get(CameraCharacteristics.LENS_FACING)
        val orientationHint = if (facing == CameraCharacteristics.LENS_FACING_FRONT) {
            (sensor + displayDegrees) % 360
        } else {
            (sensor - displayDegrees + 360) % 360
        }

        val callbackExecutor = Executor { command -> main.post(command) }
        lastMeasuredFps = 0.0
        lastEisState = null
        val eisRequested = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_VIDEO_EIS, false)
        val output = File(activity.cacheDir, "HK_VIDEO_${System.currentTimeMillis()}.mp4")

        cameraHandler.post {
            try { oldSession.stopRepeating() } catch (_: Throwable) {}
            try { oldSession.abortCaptures() } catch (_: Throwable) {}
            try { oldSession.close() } catch (_: Throwable) {}

            cameraHandler.postDelayed({
                if (activity.isFinishing) return@postDelayed
                val texture = readField(activity, "ui")?.let { invokeNoArg(it, "getTexture") } as? TextureView
                val surfaceTexture = texture?.surfaceTexture
                if (surfaceTexture == null) {
                    Toast.makeText(activity, "录像预览 Surface 尚未准备好。", Toast.LENGTH_LONG).show()
                    restoreOriginalPhotoCamera(activity)
                    return@postDelayed
                }
                try {
                    val originalSize = readField(camera, "previewSize") as? Size
                    if (originalSize != null) originalPreviewBufferSizes[texture] = originalSize
                    surfaceTexture.setDefaultBufferSize(
                        profile.previewSize.width,
                        profile.previewSize.height
                    )
                } catch (t: Throwable) {
                    Toast.makeText(activity, "无法设置录像预览尺寸：${t.message}", Toast.LENGTH_LONG).show()
                    restoreOriginalPhotoCamera(activity)
                    return@postDelayed
                }
                val controller = VideoRecordingController(
                    context = activity,
                    cameraDevice = device,
                    originalCameraController = camera,
                    characteristics = chars,
                    previewSurface = previewSurface,
                    cameraHandler = cameraHandler,
                    callbackExecutor = callbackExecutor,
                    fpsRange = profile.range,
                    width = profile.size.width,
                    height = profile.size.height,
                    fps = profile.fps,
                    bitRate = profile.bitRate,
                    orientationHint = orientationHint,
                    physicalCameraId = physicalId,
                    highSpeed = profile.highSpeed,
                    stabilizationEnabled = eisRequested && !profile.highSpeed
                )
                activeOriginalCameraController = camera
                activeController = controller
                ownerActivity = WeakReference(activity)
                val accepted = controller.start(output, object : VideoRecordingController.Listener {
                    override fun onStateChanged(state: VideoRecordingController.State) {
                        when (state) {
                            VideoRecordingController.State.PREPARING ->
                                showRecordingIndicator(activity, preparing = true)
                            VideoRecordingController.State.RECORDING ->
                                showRecordingIndicator(activity, preparing = false)
                            VideoRecordingController.State.STOPPING ->
                                showRecordingIndicator(activity, preparing = true)
                            VideoRecordingController.State.IDLE,
                            VideoRecordingController.State.ERROR ->
                                hideRecordingIndicator(activity)
                        }
                    }

                    override fun onStats(stats: com.xpanmode.app.prototype.CameraPreviewFpsMonitor.Stats) {
                        lastMeasuredFps = stats.measuredFps
                    }

                    override fun onStabilizationState(enabled: Boolean?) {
                        lastEisState = enabled
                    }

                    override fun onFlashState(state: Int?) {
                        lastTorchState = state
                        Log.i("HK62Camera", "Video flash capture state=" + state)
                    }

                    override fun onFrameFailure(reason: Int) {
                        Toast.makeText(activity, "录像帧暂时不稳定。", Toast.LENGTH_SHORT).show()
                    }

                    override fun onSaved(file: File) {
                        controller.dispose()
                        activeController = null
                        activeOriginalCameraController = null
                        ownerActivity = null
                        hideRecordingIndicator(activity)
                        restoreOriginalPhotoCamera(activity)
                        io.execute {
                            try {
                                val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                                VideoMediaStorePublisher.publish(activity, file, "HassleKam_${stamp}.mp4")
                                main.post {
                                    val fpsText = if (lastMeasuredFps > 0.0) String.format(Locale.US, "%.1f", lastMeasuredFps) else "未知"
                                    val encoded = controller.lastEncodedVideoStats
                                    val encodedFpsText = encoded?.effectiveFps
                                        ?.let { String.format(Locale.US, "%.1f", it) } ?: "未知"
                                                    val encodedFramesText = encoded?.sampleCount?.toString() ?: "0"
                                    val fileStats = controller.lastFileVideoStats
                                    val fileFpsText = fileStats?.averageFps
                                        ?.let { String.format(Locale.US, "%.1f", it) } ?: "未解析"
                                    val fileFramesText = fileStats?.frameSamples?.toString() ?: "未知"
                                    val eisText = when {
                                        profile.highSpeed && eisRequested -> "高帧率路径未启用 EIS"
                                        lastEisState == true -> "EIS 已确认开启"
                                        lastEisState == false -> "EIS 未生效"
                                        eisRequested -> "EIS 状态未返回"
                                        else -> "EIS 关闭"
                                    }
                                    Toast.makeText(
                                        activity,
                                        "录像已保存；Camera2约${fpsText}fps；编码器约${encodedFpsText}fps（${encodedFramesText}帧）；MP4文件解析约${fileFpsText}fps（${fileFramesText}帧）；${eisText}。",
                                        Toast.LENGTH_LONG
                                    ).show()
                                }
                            } catch (t: Throwable) {
                                main.post {
                                    Toast.makeText(activity, "录像文件已生成，但保存到相册失败：${t.message}", Toast.LENGTH_LONG).show()
                                }
                            } finally {
                                try { file.delete() } catch (_: Throwable) {}
                            }
                        }
                    }

                    override fun onError(message: String, cause: Throwable?) {
                        hideRecordingIndicator(activity)
                        if (controller.state == VideoRecordingController.State.IDLE) {
                            try { controller.dispose() } catch (_: Throwable) {}
                            activeController = null
                            activeOriginalCameraController = null
                            ownerActivity = null
                            restoreOriginalPhotoCamera(activity)
                        } else {
                            controller.retryCleanup()
                            main.postDelayed({
                                if (controller.state == VideoRecordingController.State.IDLE) {
                                    try { controller.dispose() } catch (_: Throwable) {}
                                    activeController = null
                                    activeOriginalCameraController = null
                                    ownerActivity = null
                                    restoreOriginalPhotoCamera(activity)
                                }
                            }, 1800L)
                        }
                        Toast.makeText(activity, "录像未能完成：$message", Toast.LENGTH_LONG).show()
                    }
                })
                if (!accepted) {
                    try { controller.dispose() } catch (_: Throwable) {}
                    activeController = null
                    activeOriginalCameraController = null
                    ownerActivity = null
                    Toast.makeText(activity, "录像启动请求未被接受，请重新尝试。", Toast.LENGTH_LONG).show()
                    restoreOriginalPhotoCamera(activity)
                }
            }, 650L)
        }
    }

    private fun restoreOriginalPhotoCamera(activity: Activity) {
        if (activity.isFinishing || currentActivity?.get() !== activity) return
        main.postDelayed({
            try {
                val texture = readField(activity, "ui")?.let { invokeNoArg(it, "getTexture") } as? TextureView
                val originalSize = if (texture != null) originalPreviewBufferSizes.remove(texture) else null
                if (texture?.surfaceTexture != null && originalSize != null) {
                    texture.surfaceTexture?.setDefaultBufferSize(originalSize.width, originalSize.height)
                }
                val method = activity.javaClass.getDeclaredMethod("maybeOpen")
                method.isAccessible = true
                method.invoke(activity)
            } catch (t: Throwable) {
                Toast.makeText(activity, "录像已结束，但原拍照预览恢复失败：${t.message}", Toast.LENGTH_LONG).show()
            }
        }, 240L)
    }

    private fun injectThemeSelector(activity: Activity) {
        val settings = readField(activity, "settings") as? ViewGroup ?: return
        if (settings.visibility != View.VISIBLE) return
        val scroll = findDescendant(settings) { it is ScrollView } as? ScrollView ?: return
        val column = findContentColumn(scroll) ?: return
        if (column.findViewWithTag<View>(THEME_TAG) != null) return
        val card = buildThemeSelectorCard(activity).apply { tag = THEME_TAG }
        val lp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(activity, 4); bottomMargin = dp(activity, 12) }
        column.addView(card, lp)
    }

    private fun selectedTheme(activity: Activity): CameraThemePolicy {
        val saved = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_CAMERA_THEME, null)
        val fallback = if ((activity.resources.configuration.uiMode and
                android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES
        ) CameraThemePolicy.BLACK_COMPLEX.key else CameraThemePolicy.WHITE_COMPLEX.key
        return CameraThemePolicy.fromKey(saved ?: fallback)
    }

    private fun buildThemeSelectorCard(activity: Activity): View {
        val theme = selectedTheme(activity)
        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(activity, 15), dp(activity, 13), dp(activity, 15), dp(activity, 13))
        }
        val title = TextView(activity).apply {
            text = "外观主题"
            textSize = 14f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
        }
        val hint = TextView(activity).apply {
            text = "四种外观共用原按钮位置与图标；选择后立即应用。"
            textSize = 11.5f
            setPadding(0, dp(activity, 3), 0, dp(activity, 10))
        }
        card.addView(title)
        card.addView(hint)
        val themes = listOf(
            CameraThemePolicy.BLACK_COMPLEX,
            CameraThemePolicy.WHITE_COMPLEX,
            CameraThemePolicy.MINIMAL_BLACK,
            CameraThemePolicy.BORDERLESS
        )
        themes.chunked(2).forEach { pair ->
            val row = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
            pair.forEachIndexed { index, option ->
                val button = TextView(activity).apply {
                    tag = "hk62.theme.option." + option.key
                    text = option.title + "\n" + option.description
                    textSize = 11.5f
                    gravity = Gravity.CENTER
                    setPadding(dp(activity, 7), dp(activity, 12), dp(activity, 7), dp(activity, 12))
                    isClickable = true
                    isFocusable = true
                    setOnClickListener {
                        activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                            .edit().putString(KEY_CAMERA_THEME, option.key).apply()
                        appliedThemeKey = null
                        applyCameraTheme(activity)
                        refreshThemeSelector(activity)
                        animateThemeSelection(this)
                    }
                }
                row.addView(button, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (index == 0) rightMargin = dp(activity, 5) else leftMargin = dp(activity, 5)
                    bottomMargin = dp(activity, 7)
                })
            }
            card.addView(row)
        }
        glassSampler.attach(card, theme, dp(activity, 15).toFloat())
        styleThemeCard(card, theme)
        return card
    }

    private fun refreshThemeSelector(activity: Activity) {
        val settings = readField(activity, "settings") as? ViewGroup ?: return
        val card = settings.findViewWithTag<View>(THEME_TAG) ?: return
        val theme = selectedTheme(activity)
        styleThemeCard(card, theme)
        listOf(
            CameraThemePolicy.BLACK_COMPLEX,
            CameraThemePolicy.WHITE_COMPLEX,
            CameraThemePolicy.MINIMAL_BLACK,
            CameraThemePolicy.BORDERLESS
        ).forEach { option ->
            val button = card.findViewWithTag<TextView>("hk62.theme.option." + option.key) ?: return@forEach
            val selected = option == theme
            button.background = rounded(
                if (selected) theme.accent else if (theme.dark) 0x552A2D31 else 0x66FFFFFF,
                dp(activity, 11),
                if (selected) theme.edgeColor else 0x30000000
            )
            button.setTextColor(if (selected) theme.primaryText else theme.secondaryText)
            button.typeface = if (selected) android.graphics.Typeface.DEFAULT_BOLD else android.graphics.Typeface.DEFAULT
        }
    }

    private fun styleThemeCard(card: View, theme: CameraThemePolicy) {
        glassSampler.attach(card, theme, dp(card.context, 15).toFloat())
        stylePanelText(card, theme)
    }

    private fun animateThemeSelection(view: View) {
        view.animate().cancel()
        view.scaleX = 0.985f
        view.scaleY = 0.985f
        view.animate().scaleX(1f).scaleY(1f).setDuration(280L)
            .setInterpolator(ElasticSettleInterpolator()).start()
    }

    private fun applyCameraTheme(activity: Activity) {
        val theme = selectedTheme(activity)
        val changed = appliedThemeKey != theme.key
        if (changed) appliedThemeKey = theme.key
        val roots = collectThemePanelRoots(activity)
        roots.forEach { panel ->
            // attach() is idempotent for an unchanged theme, and also catches panels
            // that are lazily attached after the Activity has resumed.
            glassSampler.attach(panel, theme, dp(activity, 18).toFloat())
            stylePanelText(panel, theme)
        }
        val cameraLayout = readField(activity, "ui") as? View
        cameraLayout?.setBackgroundColor(
            if (theme.dark) 0xFF101215.toInt() else 0xFFE8EBEE.toInt()
        )
        val settings = readField(activity, "settings") as? ViewGroup
        val decor = activity.window?.decorView
        if (theme.borderless) {
            if (decor != null) suppressViewfinderDecorations(decor)
            setOriginalFrameOverlayHidden(activity, true)
        } else {
            restoreViewfinderDecorations()
            setOriginalFrameOverlayHidden(activity, false)
        }

        if (settings != null) {
            listOf(MODE_TAG, PROFILE_TAG, MOMENT_TAG, THEME_TAG).forEach { tag ->
                val card = settings.findViewWithTag<View>(tag) ?: return@forEach
                if (changed || card.background == null) glassSampler.attach(card, theme, dp(activity, 15).toFloat())
                stylePanelText(card, theme)
            }
        }
        refreshThemeSelector(activity)
    }

    private fun collectThemePanelRoots(activity: Activity): Set<View> {
        val result = LinkedHashSet<View>()
        val accepted = listOf("settings", "palette", "editpanel", "drawer", "editorpanel")
        val owners = listOfNotNull(activity, readField(activity, "ui"))
        owners.forEach { owner ->
            var type: Class<*>? = owner.javaClass
            while (type != null) {
                type.declaredFields.forEach { field ->
                    if (accepted.any { field.name.lowercase(Locale.ROOT).contains(it) }) {
                        try {
                            field.isAccessible = true
                            (field.get(owner) as? View)?.let { result.add(it) }
                        } catch (_: Throwable) {}
                    }
                }
                type = type.superclass
            }
        }
        val decor = activity.window?.decorView
        if (decor != null) {
            findAllDescendants(decor) { view ->
                val name = view.javaClass.simpleName.lowercase(Locale.ROOT)
                name.contains("palettepanel") || name.contains("editpanel") ||
                    name.contains("drawerpanel") || name.contains("editorpanel")
            }.forEach { result.add(it) }
        }
        return result
    }

    private fun findAllDescendants(root: View, predicate: (View) -> Boolean): List<View> {
        val found = ArrayList<View>()
        fun walk(view: View) {
            if (predicate(view)) found += view
            if (view is ViewGroup) for (index in 0 until view.childCount) walk(view.getChildAt(index))
        }
        walk(root)
        return found
    }

    private fun stylePanelText(root: View, theme: CameraThemePolicy) {
        if (root is TextView) {
            val density = root.resources.displayMetrics.scaledDensity.coerceAtLeast(1f)
            val isHint = root.textSize / density <= 12.5f
            root.setTextColor(if (isHint) theme.secondaryText else theme.primaryText)
            val label = root.text?.toString()?.trim().orEmpty()
            if (label == "完成" || label == "Done") {
                root.background = rounded(theme.accent, dp(root.context, 18), theme.edgeColor)
                root.setTextColor(theme.primaryText)
            } else if (label == "Original") {
                root.background = rounded(
                    if (theme.dark) 0xA826292D.toInt() else 0xB8FFFFFF.toInt(),
                    dp(root.context, 14), theme.edgeColor
                )
            }
        }
        if (root is ViewGroup) {
            for (index in 0 until root.childCount) stylePanelText(root.getChildAt(index), theme)
        }
    }

    private fun suppressViewfinderDecorations(root: View) {
        val decorations = findAllDescendants(root) { view ->
            val name = view.javaClass.name.lowercase(Locale.ROOT)
            val tag = view.tag?.toString()?.lowercase(Locale.ROOT).orEmpty()
            val description = view.contentDescription?.toString()?.lowercase(Locale.ROOT).orEmpty()
            val resourceName = if (view.id != View.NO_ID) {
                runCatching { view.resources.getResourceEntryName(view.id).lowercase(Locale.ROOT) }.getOrDefault("")
            } else ""
            !name.startsWith("android.") && (
                name.contains("frameoverlay") || name.contains("viewfinderframe") ||
                    name.contains("focusframe") || name.contains("cornerbracket") ||
                    name.contains("cameraoutline") || name.endsWith("frameview") ||
                    name.contains("reticle") || name.contains("bracket") ||
                    tag.contains("frame-overlay") || tag.contains("viewfinder-border") ||
                    description.contains("viewfinder frame") || resourceName.contains("frame") ||
                    resourceName.contains("corner") || resourceName.contains("viewfinder")
            )
        }
        decorations.forEach { view ->
            if (!originalFrameVisibility.containsKey(view)) originalFrameVisibility[view] = view.visibility
            view.visibility = View.INVISIBLE
        }
    }

    private fun restoreViewfinderDecorations() {
        originalFrameVisibility.forEach { (view, visibility) ->
            if (view.visibility == View.INVISIBLE) view.visibility = visibility
        }
        originalFrameVisibility.clear()
    }

    /**
     * Hassle Kam 6.2 exposes CameraLayout.getFrame(): FrameOverlayView.
     * Hide only that overlay; do not call setChromeHidden(), which also fades
     * the EV scale, zoom ladder and focus box.
     */
    private fun setOriginalFrameOverlayHidden(activity: Activity, hidden: Boolean) {
        val layout = readField(activity, "ui") ?: return
        val frame = invokeNoArg(layout, "getFrame") as? View ?: return
        try {
            val method = frame.javaClass.getMethod("setLinesHidden", Boolean::class.javaPrimitiveType)
            method.invoke(frame, hidden)
        } catch (_: Throwable) {
            // Visibility below remains a reliable fallback for the dedicated frame overlay.
        }
        if (hidden) {
            if (!originalFrameVisibility.containsKey(frame)) originalFrameVisibility[frame] = frame.visibility
            frame.visibility = View.INVISIBLE
        } else {
            val original = originalFrameVisibility.remove(frame)
            frame.visibility = original ?: View.VISIBLE
        }
    }

    /** Draw the recording stop state on the original shutter, not as a floating banner. */
    private fun showRecordingIndicator(activity: Activity, preparing: Boolean) {
        val ui = readField(activity, "ui") ?: return
        val shutter = invokeNoArg(ui, "getShutter") as? View ?: return
        if (recordingShutter?.get() !== shutter) {
            recordingShutter = WeakReference(shutter)
            originalShutterForeground = shutter.foreground
            originalShutterAlpha = shutter.alpha
        }
        val square = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(if (preparing) 0xFFFFB454.toInt() else 0xFFFF5B54.toInt())
            cornerRadius = dp(activity, 4).toFloat()
            setSize(dp(activity, 17), dp(activity, 17))
        }
        val layer = LayerDrawable(arrayOf(square)).apply {
            setLayerWidth(0, dp(activity, 17))
            setLayerHeight(0, dp(activity, 17))
            setLayerGravity(0, Gravity.CENTER)
        }
        shutter.foreground = layer
        shutter.animate().cancel()
        shutter.animate()
            .alpha(0.96f)
            .setDuration(150L)
            .setInterpolator(PathInterpolator(0.20f, 0.72f, 0.24f, 1f))
            .start()
    }

    private fun hideRecordingIndicator(activity: Activity) {
        val shutter = recordingShutter?.get()
            ?: (readField(activity, "ui")?.let { invokeNoArg(it, "getShutter") as? View })
        if (shutter != null) {
            shutter.foreground = originalShutterForeground
            shutter.alpha = originalShutterAlpha
            shutter.invalidate()
        }
        recordingShutter = null
        originalShutterForeground = null
        originalShutterAlpha = 1f
    }

    /**
     * The original takePhoto() has already frozen the TextureView frame and
     * applied XpanFilter.invertMatrix() to CameraLayout.getFreeze(). Capture
     * that exact filtered bitmap immediately, before the original grey/fly
     * animation clears the effect.
     */
    private fun captureInstantFrameInternal(activity: Activity) {
        val enabled = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_INSTANT_CAPTURE, false)
        if (!enabled) {
            synchronized(pendingInstantFrames) { pendingInstantFrames.remove(activity)?.recycle() }
            return
        }
        var rendered: Bitmap? = null
        try {
            val source = readField(activity, "frozenBmp") as? Bitmap
                ?: throw IllegalStateException("原版冻结帧尚未准备好")
            val ui = readField(activity, "ui") ?: throw IllegalStateException("相机界面不可用")
            val freeze = invokeNoArg(ui, "getFreeze") as? ImageView
                ?: throw IllegalStateException("显影画面不可用")
            val filter = freeze.colorFilter
                ?: throw IllegalStateException("原版反相滤镜尚未应用")
            rendered = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply { colorFilter = filter }
            Canvas(rendered!!).drawBitmap(source, 0f, 0f, paint)
            synchronized(pendingInstantFrames) {
                pendingInstantFrames.put(activity, rendered!!)?.recycle()
            }
            Log.i("HK62Instant", "Captured original negative frame ${source.width}x${source.height}")
        } catch (t: Throwable) {
            try { rendered?.recycle() } catch (_: Throwable) {}
            Log.e("HK62Instant", "Could not cache the original negative frame", t)
            synchronized(pendingInstantFrames) { pendingInstantFrames.remove(activity)?.recycle() }
        }
    }

    /**
     * Overwrites the same URI returned by PhotoProcessor, so this mode leaves
     * one gallery item: the original frozen frame with the exact UI ColorFilter.
     * The normal JPEG is backed up in memory and restored if replacement fails.
     */
    private fun replaceInstantPhotoInternal(activity: Activity, saved: Any?) {
        val enabled = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_INSTANT_CAPTURE, false)
        if (!enabled) { synchronized(pendingInstantFrames) { pendingInstantFrames.remove(activity)?.recycle() }; return }
        val frame = synchronized(pendingInstantFrames) { pendingInstantFrames.remove(activity) }
        if (frame == null) {
            Log.w("HK62Instant", "No instant frame was cached; the normal photo remains in the gallery")
            return
        }
        var originalBytes: ByteArray? = null
        var replaced = false
        try {
            val uri = invokeNoArg(saved ?: throw IllegalStateException("Saved photo record unavailable"), "getUri") as? Uri
                ?: throw IllegalStateException("Saved photo URI unavailable")
            originalBytes = activity.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                ?: throw IllegalStateException("Could not back up the original JPEG")
            activity.contentResolver.openOutputStream(uri, "wt")?.use { output ->
                if (!frame.compress(Bitmap.CompressFormat.JPEG, 100, output)) {
                    throw IllegalStateException("JPEG encoding failed")
                }
                output.flush()
            } ?: throw IllegalStateException("Could not reopen the photo URI")
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DATE_MODIFIED, System.currentTimeMillis() / 1000L)
            }
            activity.contentResolver.update(uri, values, null, null)
            replaced = true
            Log.i("HK62Instant", "Replaced the normal JPEG with the filtered frozen frame: ${frame.width}x${frame.height}")
        } catch (t: Throwable) {
            Log.e("HK62Instant", "Instant-frame replacement failed; restoring the original JPEG", t)
            try {
                val uri = invokeNoArg(saved ?: return, "getUri") as? Uri
                val backup = originalBytes
                if (uri != null && backup != null) {
                    activity.contentResolver.openOutputStream(uri, "wt")?.use { it.write(backup); it.flush() }
                }
            } catch (restoreError: Throwable) {
                Log.e("HK62Instant", "Original JPEG restore also failed", restoreError)
            }
            main.post {
                Toast.makeText(activity, "显影瞬间捕获失败，已尽力保留原照片。", Toast.LENGTH_LONG).show()
            }
        } finally {
            try { frame.recycle() } catch (_: Throwable) {}
        }
    }

    private fun isVideoMode(activity: Activity): Boolean =
        activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_VIDEO_MODE, false)

    private fun setVideoMode(activity: Activity, enabled: Boolean) {
        activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_VIDEO_MODE, enabled).apply()
    }

    @Suppress("DEPRECATION")
    private fun displayRotation(activity: Activity): Int =
        try { activity.windowManager.defaultDisplay.rotation } catch (_: Throwable) { 0 }

    private fun dp(context: Context, value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt()

    private fun readField(target: Any, name: String): Any? {
        var type: Class<*>? = target.javaClass
        while (type != null) {
            try {
                val field = type.getDeclaredField(name)
                field.isAccessible = true
                return field.get(target)
            } catch (_: NoSuchFieldException) {
                type = type.superclass
            } catch (_: Throwable) {
                return null
            }
        }
        return null
    }

    private fun invokeNoArg(target: Any, methodName: String): Any? {
        return try {
            target.javaClass.getMethod(methodName).invoke(target)
        } catch (_: Throwable) {
            null
        }
    }
}