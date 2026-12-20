package com.xpanmode.app.patch

import android.Manifest
import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CaptureRequest
import android.media.MediaCodec
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Range
import android.util.Size
import android.view.Gravity
import android.view.MotionEvent
import android.view.Surface
import android.view.View
import android.view.ViewGroup
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.xpanmode.app.prototype.VideoMediaStorePublisher
import com.xpanmode.app.prototype.VideoRecordingController
import com.xpanmode.app.prototype.VideoEncoderCapabilities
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
        private const val MODE_TAG = "hk62.video.mode.card"
        private const val PROFILE_TAG = "hk62.video.profile.card"
        private const val ORANGE = 0xFFFF8A3D.toInt()

        @Volatile private var instance: VideoPatchApplication? = null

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
    @Volatile private var ownerActivity: WeakReference<Activity>? = null
    private val warnedPreview60 = WeakHashMap<Activity, Boolean>()
    private var recordingShutter: WeakReference<View>? = null
    private var originalShutterForeground: Drawable? = null
    private var originalShutterAlpha = 1f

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

        val fixed60 = Range(60, 60)
        val ranges = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
            ?.toList().orEmpty()
        if (!ranges.contains(fixed60)) {
            if (warnedPreview60.put(activity, true) == null) {
                Toast.makeText(
                    activity,
                    "当前镜头没有公开固定 60fps 预览范围；程序不会伪装成 60fps。",
                    Toast.LENGTH_LONG
                ).show()
            }
            return
        }

        val current = try {
            builder.get(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE)
        } catch (_: Throwable) {
            null
        }
        if (current == fixed60) return

        cameraHandler.post {
            if (activeController != null || activity.isFinishing) return@post
            try {
                builder.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, fixed60)
                session.setRepeatingRequest(builder.build(), callback, cameraHandler)
            } catch (_: Throwable) {
                // The camera may be between sessions. The watcher retries after the next preview opens.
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
            background = rounded(0xFF18181B.toInt(), dp(activity, 16), 0x24FFFFFF)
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
            val video = index == 1
            setVideoMode(activity, video)
            Toast.makeText(
                activity,
                if (video) "已切换为录像模式。" else "已切换为照片模式。",
                Toast.LENGTH_SHORT
            ).show()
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
            background = rounded(0xFF18181B.toInt(), dp(activity, 16), 0x24FFFFFF)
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
        card.addView(title)
        card.addView(hint)
        card.addView(selector)
        return card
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
        val track = FrameLayout(activity).apply {
            background = rounded(0xFF29292E.toInt(), dp(activity, 11), 0x30FFFFFF)
            clipToOutline = true
        }
        val indicator = View(activity).apply {
            background = rounded(ORANGE, dp(activity, 9))
            elevation = dp(activity, 1).toFloat()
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
                .setDuration(270L)
                .setInterpolator(PathInterpolator(0.20f, 0.72f, 0.24f, 1f))
                .start()
        } else {
            indicator.translationX = target
            indicator.scaleX = 1f
        }
        buttons.forEachIndexed { i, button ->
            button.setTextColor(if (i == index) Color.WHITE else 0xFFC4C4CA.toInt())
            button.typeface = if (i == index) {
                android.graphics.Typeface.DEFAULT_BOLD
            } else {
                android.graphics.Typeface.DEFAULT
            }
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
            VideoRecordingController.State.RECORDING -> {
                Toast.makeText(activity, "正在保存录像…", Toast.LENGTH_SHORT).show()
                controller.stop()
            }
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
        val fps: Int,
        val range: Range<Int>,
        val bitRate: Int
    )

    /** Only the user's selected fixed profile is considered. There is no silent 60 -> 30 fallback. */
    private fun chooseProfile(chars: CameraCharacteristics, preset: VideoPreset): Profile? {
        val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return null
        val size = try {
            map.getOutputSizes(MediaCodec::class.java)?.firstOrNull {
                it.width == preset.width && it.height == preset.height
            }
        } catch (_: Throwable) {
            null
        } ?: return null

        val fixedRange = Range(preset.fps, preset.fps)
        val ranges = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
            ?.toList().orEmpty()
        if (!ranges.contains(fixedRange)) return null

        val minFrameDuration = try {
            map.getOutputMinFrameDuration(MediaCodec::class.java, size)
        } catch (_: Throwable) {
            0L
        }
        if (minFrameDuration > 0L && minFrameDuration > 1_000_000_000L / preset.fps) {
            return null
        }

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
            fps = preset.fps,
            range = fixedRange,
            bitRate = preset.desiredBitRate.coerceIn(encoder.minBitRate, encoder.maxBitRate)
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
        val output = File(activity.cacheDir, "HK_VIDEO_${System.currentTimeMillis()}.mp4")

        cameraHandler.post {
            try { oldSession.stopRepeating() } catch (_: Throwable) {}
            try { oldSession.abortCaptures() } catch (_: Throwable) {}
            try { oldSession.close() } catch (_: Throwable) {}

            cameraHandler.postDelayed({
                if (activity.isFinishing) return@postDelayed
                val controller = VideoRecordingController(
                    context = activity,
                    cameraDevice = device,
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
                    physicalCameraId = physicalId
                )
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
                        // Quiet by design: no diagnostics or extra controls over the original viewfinder.
                    }

                    override fun onFrameFailure(reason: Int) {
                        Toast.makeText(activity, "录像帧暂时不稳定。", Toast.LENGTH_SHORT).show()
                    }

                    override fun onSaved(file: File) {
                        controller.dispose()
                        activeController = null
                        ownerActivity = null
                        hideRecordingIndicator(activity)
                        restoreOriginalPhotoCamera(activity)
                        io.execute {
                            try {
                                val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                                VideoMediaStorePublisher.publish(activity, file, "HassleKam_${stamp}.mp4")
                                main.post {
                                    Toast.makeText(activity, "录像已保存到 Movies/Hassle Kam。", Toast.LENGTH_LONG).show()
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
                            ownerActivity = null
                            restoreOriginalPhotoCamera(activity)
                        } else {
                            controller.retryCleanup()
                            main.postDelayed({
                                if (controller.state == VideoRecordingController.State.IDLE) {
                                    try { controller.dispose() } catch (_: Throwable) {}
                                    activeController = null
                                    ownerActivity = null
                                    restoreOriginalPhotoCamera(activity)
                                }
                            }, 1800L)
                        }
                        Toast.makeText(activity, "录像未能完成：\$message", Toast.LENGTH_LONG).show()
                    }
                })
                if (!accepted) {
                    try { controller.dispose() } catch (_: Throwable) {}
                    activeController = null
                    ownerActivity = null
                    Toast.makeText(activity, "录像启动请求未被接受，请重新尝试。", Toast.LENGTH_LONG).show()
                    restoreOriginalPhotoCamera(activity)
                }
            }, 650L)
        }
        Toast.makeText(
            activity,
            "正在切换录像会话：${profile.size.width}×${profile.size.height} · ${profile.fps} FPS",
            Toast.LENGTH_SHORT
        ).show()
    }

    private fun restoreOriginalPhotoCamera(activity: Activity) {
        if (activity.isFinishing || currentActivity?.get() !== activity) return
        main.postDelayed({
            try {
                val method = activity.javaClass.getDeclaredMethod("maybeOpen")
                method.isAccessible = true
                method.invoke(activity)
            } catch (t: Throwable) {
                Toast.makeText(activity, "录像已结束，但原拍照预览恢复失败：${t.message}", Toast.LENGTH_LONG).show()
            }
        }, 240L)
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