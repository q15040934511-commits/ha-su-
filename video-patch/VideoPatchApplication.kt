package com.xpanmode.app.patch

import android.Manifest
import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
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
        private const val MODE_TAG = "hk62.video.mode.card"
        private const val INDICATOR_TAG = "hk62.video.recording.indicator"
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
    private var recordingStartedAt = 0L
    private var indicatorRunnable: Runnable? = null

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
                main.postDelayed(this, 320L)
            }
        }
        watchRunnable = task
        main.post(task)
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
        if (settings.visibility != View.VISIBLE || settings.findViewWithTag<View>(MODE_TAG) != null) return

        val scroll = findDescendant(settings) { it is ScrollView } as? ScrollView ?: return
        val column = findContentColumn(scroll) ?: return
        val card = buildModeCard(activity)
        card.tag = MODE_TAG
        val index = minOf(2, column.childCount)
        val lp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            bottomMargin = dp(activity, 10)
        }
        column.addView(card, index, lp)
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
            isClickable = true
            isFocusable = true
        }

        val title = TextView(activity).apply {
            text = "拍摄模式"
            textSize = 14f
            setTextColor(Color.WHITE)
            typeface = android.graphics.Typeface.DEFAULT_BOLD
        }
        val hint = TextView(activity).apply {
            text = "选择照片或录像；首次录像时会请求麦克风权限。"
            textSize = 11.5f
            setTextColor(0xFF9C9CA4.toInt())
            setPadding(0, dp(activity, 3), 0, dp(activity, 10))
        }
        val options = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val photo = TextView(activity).apply {
            text = "照片"
            gravity = Gravity.CENTER
            textSize = 13f
            setPadding(0, dp(activity, 11), 0, dp(activity, 11))
            isClickable = true
            isFocusable = true
        }
        val video = TextView(activity).apply {
            text = "录像"
            gravity = Gravity.CENTER
            textSize = 13f
            setPadding(0, dp(activity, 11), 0, dp(activity, 11))
            isClickable = true
            isFocusable = true
        }
        fun refresh() {
            val videoSelected = isVideoMode(activity)
            styleChoice(activity, photo, !videoSelected)
            styleChoice(activity, video, videoSelected)
        }
        photo.setOnClickListener {
            setVideoMode(activity, false)
            refresh()
            Toast.makeText(activity, "已切换为照片模式。", Toast.LENGTH_SHORT).show()
        }
        video.setOnClickListener {
            setVideoMode(activity, true)
            refresh()
            Toast.makeText(activity, "已切换为录像模式；使用原快门开始和停止。", Toast.LENGTH_SHORT).show()
        }
        options.addView(photo, LinearLayout.LayoutParams(0, dp(activity, 42), 1f))
        options.addView(video, LinearLayout.LayoutParams(0, dp(activity, 42), 1f).apply {
            leftMargin = dp(activity, 8)
        })
        card.addView(title)
        card.addView(hint)
        card.addView(options)
        refresh()
        return card
    }

    private fun styleChoice(activity: Activity, view: TextView, selected: Boolean) {
        view.background = rounded(
            if (selected) ORANGE else 0xFF29292E.toInt(),
            dp(activity, 11),
            if (selected) 0 else 0x30FFFFFF
        )
        view.setTextColor(if (selected) Color.WHITE else 0xFFC4C4CA.toInt())
        view.typeface = if (selected) android.graphics.Typeface.DEFAULT_BOLD else android.graphics.Typeface.DEFAULT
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

    private data class Profile(
        val size: Size,
        val fps: Int,
        val range: Range<Int>,
        val bitRate: Int
    )

    private fun chooseProfile(chars: CameraCharacteristics): Profile? {
        val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return null
        val sizes = try {
            map.getOutputSizes(MediaCodec::class.java)?.toList().orEmpty()
        } catch (_: Throwable) {
            emptyList()
        }.filter {
            it.width >= 640 && it.height >= 360 &&
                it.width <= 1920 && it.height <= 1080 &&
                it.width >= it.height && it.width % 2 == 0 && it.height % 2 == 0 &&
                it.width.toFloat() / it.height.toFloat() in 1.70f..1.82f
        }.distinctBy { "\${it.width}x\${it.height}" }.sortedByDescending { it.width * it.height }

        val ranges = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
            ?.toList().orEmpty()

        for (fps in listOf(60, 30)) {
            val range = ranges
                .filter { it.lower <= fps && it.upper >= fps }
                .maxWithOrNull(compareBy<Range<Int>> { it.lower }.thenBy { -it.upper })
                ?: continue
            for (size in sizes) {
                val minFrame = try { map.getOutputMinFrameDuration(MediaCodec::class.java, size) } catch (_: Throwable) { 0L }
                if (fps == 60 && minFrame > 0L && minFrame > 1_000_000_000L / 60L) continue
                val encoders = try {
                    VideoEncoderCapabilities.findAvcEncoders(size.width, size.height, fps)
                } catch (_: Throwable) {
                    emptyList()
                }
                if (encoders.isEmpty()) continue
                val bitRate = when {
                    fps >= 60 && size.width >= 1920 -> 20_000_000
                    fps >= 60 -> 12_000_000
                    size.width >= 1920 -> 12_000_000
                    else -> 6_000_000
                }
                return Profile(size, fps, range, bitRate)
            }
        }
        return null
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

        val profile = chooseProfile(chars)
        if (profile == null) {
            Toast.makeText(activity, "当前镜头没有可用的 H.264 录像规格。", Toast.LENGTH_LONG).show()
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
        val output = File(activity.cacheDir, "HK_VIDEO_\${System.currentTimeMillis()}.mp4")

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
                        if (state == VideoRecordingController.State.RECORDING) {
                            recordingStartedAt = SystemClock.elapsedRealtime()
                            showRecordingIndicator(activity)
                        } else if (state == VideoRecordingController.State.STOPPING) {
                            indicatorView(activity)?.text = "●  保存中"
                            indicatorRunnable?.let(main::removeCallbacks)
                            indicatorRunnable = null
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
                                VideoMediaStorePublisher.publish(activity, file, "HassleKam_\${stamp}.mp4")
                                main.post {
                                    Toast.makeText(activity, "录像已保存到 Movies/Hassle Kam。", Toast.LENGTH_LONG).show()
                                }
                            } catch (t: Throwable) {
                                main.post {
                                    Toast.makeText(activity, "录像文件已生成，但保存到相册失败：\${t.message}", Toast.LENGTH_LONG).show()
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
            "正在切换录像会话：\${profile.size.width}×\${profile.size.height} · \${profile.fps} FPS",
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
                Toast.makeText(activity, "录像已结束，但原拍照预览恢复失败：\${t.message}", Toast.LENGTH_LONG).show()
            }
        }, 240L)
    }

    private fun showRecordingIndicator(activity: Activity) {
        val root = readField(activity, "root") as? FrameLayout ?: return
        hideRecordingIndicator(activity)
        val label = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(activity, 11), dp(activity, 6), dp(activity, 11), dp(activity, 6))
            background = rounded(0xCC111111.toInt(), dp(activity, 20), 0x30FFFFFF)
            tag = INDICATOR_TAG
        }
        val text = TextView(activity).apply {
            setTextColor(0xFFFF5B54.toInt())
            textSize = 12f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            this.text = "●  REC 00:00"
        }
        label.addView(text)
        val lp = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.CENTER_HORIZONTAL
        ).apply {
            topMargin = dp(activity, 14)
        }
        root.addView(label, lp)
        val tick = object : Runnable {
            override fun run() {
                if (activeController?.state != VideoRecordingController.State.RECORDING) return
                val seconds = ((SystemClock.elapsedRealtime() - recordingStartedAt) / 1000L).coerceAtLeast(0L)
                text.text = String.format(Locale.US, "●  REC %02d:%02d", seconds / 60L, seconds % 60L)
                main.postDelayed(this, 1000L)
            }
        }
        indicatorRunnable = tick
        main.post(tick)
    }

    private fun hideRecordingIndicator(activity: Activity) {
        indicatorRunnable?.let(main::removeCallbacks)
        indicatorRunnable = null
        val root = readField(activity, "root") as? ViewGroup ?: return
        for (i in root.childCount - 1 downTo 0) {
            if (root.getChildAt(i).tag == INDICATOR_TAG) root.removeViewAt(i)
        }
    }

    private fun indicatorView(activity: Activity): TextView? {
        val root = readField(activity, "root") as? ViewGroup ?: return null
        val view = findDescendant(root) { it.tag == INDICATOR_TAG } as? ViewGroup ?: return null
        return if (view.childCount > 0) view.getChildAt(0) as? TextView else null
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