package com.xpanmode.app

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.graphics.drawable.GradientDrawable
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.view.Gravity
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import com.xpanmode.app.prototype.CameraLifecycleCoordinator
import com.xpanmode.app.prototype.CameraPhotoQualityPolicy
import com.xpanmode.app.prototype.PhotoMediaStorePublisher
import com.xpanmode.app.prototype.VideoMediaStorePublisher
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executor

/**
 * Camera2 host with the original black/orange Hasselblad-inspired layout.
 * Camera lifecycle, photo pipeline and video encoder remain in prototype/.
 */
class MainActivity : Activity(), TextureView.SurfaceTextureListener {
    private enum class CaptureMode { PHOTO, VIDEO }

    private lateinit var cameraThread: HandlerThread
    private lateinit var cameraHandler: Handler
    private lateinit var textureView: TextureView
    private lateinit var statusText: TextView
    private lateinit var shutterButton: FrameLayout
    private lateinit var shutterCore: View
    private lateinit var thumbnailView: ImageView
    private lateinit var settingsOverlay: FrameLayout
    private lateinit var rawSwitch: Switch
    private lateinit var photoModeChip: TextView
    private lateinit var videoModeChip: TextView

    private var previewSurface: Surface? = null
    private var pendingSurfaceTexture: SurfaceTexture? = null
    private var coordinator: CameraLifecycleCoordinator? = null
    private var cameraIds: List<String> = emptyList()
    private var selectedCameraId: String? = null
    private var selectedFormat = CameraPhotoQualityPolicy.Format.JPEG
    private var captureMode = CaptureMode.PHOTO
    private var pendingSwitchCameraId: String? = null
    private var pendingRecordAfterPermission = false
    private var settingsOpen = false
    private var settingsReturnPending = false
    private var surfaceDestroyed = false
    private var activityDestroying = false
    private var lastMediaUri: Uri? = null
    private var lastMediaMime = "image/jpeg"

    private val uiExecutor = Executor { command -> runOnUiThread(command) }
    private val uiHandler = Handler(Looper.getMainLooper())
    private val hideStatusRunnable = Runnable {
        if (::statusText.isInitialized) statusText.visibility = View.GONE
    }

    private val cameraListener = object : CameraLifecycleCoordinator.Listener {
        override fun onStateChanged(state: CameraLifecycleCoordinator.State) {
            when (state) {
                CameraLifecycleCoordinator.State.CLOSED -> {
                    if (!settingsOpen) showStatus("相机已暂停")
                }
                CameraLifecycleCoordinator.State.OPENING ->
                    showStatus("正在启动相机…", true)
                CameraLifecycleCoordinator.State.CONFIGURING_PHOTO ->
                    showStatus("正在准备取景…", true)
                CameraLifecycleCoordinator.State.PHOTO_READY -> {
                    statusText.visibility = View.GONE
                    updateShutterState(state)
                    if (pendingRecordAfterPermission) {
                        pendingRecordAfterPermission = false
                        startRecordingNow()
                    }
                }
                CameraLifecycleCoordinator.State.SWITCHING_TO_VIDEO ->
                    showStatus("正在切换录像模式…", true)
                CameraLifecycleCoordinator.State.PREPARING_RECORDING ->
                    showStatus("正在准备录像…", true)
                CameraLifecycleCoordinator.State.RECORDING -> {
                    showStatus("REC  ·  1080p 60 FPS", true)
                    updateShutterState(state)
                }
                CameraLifecycleCoordinator.State.STOPPING_RECORDING ->
                    showStatus("正在保存视频…", true)
                CameraLifecycleCoordinator.State.CLOSING ->
                    showStatus("正在暂停相机…", true)
                CameraLifecycleCoordinator.State.ERROR ->
                    showStatus("相机发生错误", true)
            }
            updateShutterState(state)
        }

        override fun onPhotoProfileReady(profile: CameraPhotoQualityPolicy.Profile) {
            selectedFormat = profile.format
            syncRawSwitch()
        }

        override fun onPhotoSaved(
            file: File,
            profile: CameraPhotoQualityPolicy.Profile
        ) {
            try {
                val uri = PhotoMediaStorePublisher.publish(
                    this@MainActivity,
                    file,
                    file.name
                )
                file.delete()
                lastMediaUri = uri
                lastMediaMime = "image/jpeg"
                updateThumbnail(uri)
                showStatus("照片已保存")
            } catch (t: Throwable) {
                showStatus("照片已拍摄，但保存到相册失败")
            }
        }

        override fun onRecordingStateChanged(
            state: com.xpanmode.app.prototype.VideoRecordingController.State
        ) {
            updateShutterState(coordinator?.state)
            if (state == com.xpanmode.app.prototype.VideoRecordingController.State.RECORDING) {
                showStatus("REC  ·  1080p 60 FPS", true)
            }
        }

        override fun onRecordingSaved(file: File) {
            try {
                val uri = VideoMediaStorePublisher.publish(
                    this@MainActivity,
                    file,
                    file.name
                )
                file.delete()
                lastMediaUri = uri
                lastMediaMime = "video/mp4"
                updateThumbnail(uri)
                showStatus("视频已保存")
            } catch (t: Throwable) {
                showStatus("视频已生成，但保存到相册失败")
            }
        }

        override fun onError(message: String, cause: Throwable?) {
            showStatus(cause?.message?.let { message + " · " + it } ?: message, true)
        }

        override fun onClosed() {
            if (activityDestroying || surfaceDestroyed) {
                releasePreviewSurface()
                val oldCoordinator = coordinator
                coordinator = null
                try { oldCoordinator?.dispose() } catch (_: Exception) {}
                if (activityDestroying) cameraThread.quitSafely()
                return
            }

            val switchTo = pendingSwitchCameraId
            if (switchTo != null) {
                pendingSwitchCameraId = null
                selectedCameraId = switchTo
                openSelectedCamera()
                return
            }

            if (settingsReturnPending && !settingsOpen) {
                settingsReturnPending = false
                openSelectedCamera()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.BLACK
        window.navigationBarColor = Color.BLACK
        window.decorView.systemUiVisibility =
            View.SYSTEM_UI_FLAG_FULLSCREEN or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE

        cameraThread = HandlerThread("hasslekam-camera").apply { start() }
        cameraHandler = Handler(cameraThread.looper)

        buildInterface()

        val manager = getSystemService(CameraManager::class.java)
        cameraIds = try {
            manager.cameraIdList.toList()
        } catch (_: Throwable) {
            emptyList()
        }
        selectedCameraId = chooseInitialCameraId(manager, cameraIds)
    }

    private fun buildInterface() {
        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
        }

        val screen = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
            setPadding(dp(14), dp(7), dp(14), dp(8))
        }
        root.addView(
            screen,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18), 0, dp(18), 0)
        }
        val settingsIcon = makeIcon("gear", dp(42), true) { openSettings() }
        val flashIcon = makeIcon("flash", dp(42), false) { }
        topBar.addView(settingsIcon, LinearLayout.LayoutParams(dp(46), dp(50)))
        topBar.addView(flashIcon, LinearLayout.LayoutParams(dp(46), dp(50)))
        topBar.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        topBar.addView(makePill("LUT"), LinearLayout.LayoutParams(dp(76), dp(42)))
        val xpan = makePill("XPAN  ›")
        xpan.setTextColor(ORANGE)
        val xpanParams = LinearLayout.LayoutParams(dp(100), dp(42))
        xpanParams.leftMargin = dp(12)
        topBar.addView(xpan, xpanParams)
        screen.addView(topBar, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(58)
        ))

        val preview = FrameLayout(this).apply {
            setBackgroundColor(Color.rgb(19, 18, 17))
            clipToOutline = true
            outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
            background = roundedDrawable(Color.rgb(19, 18, 17), dp(18))
        }
        textureView = TextureView(this).apply {
            isOpaque = true
            surfaceTextureListener = this@MainActivity
        }
        preview.addView(
            textureView,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        preview.addView(
            PreviewBorderView(this),
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        val exposure = ExposureScaleView(this)
        val exposureParams = FrameLayout.LayoutParams(dp(64), dp(250), Gravity.START or Gravity.CENTER_VERTICAL)
        exposureParams.leftMargin = dp(16)
        preview.addView(exposure, exposureParams)

        val filmIcon = makeIcon("film", dp(38), false) { }
        val filmParams = FrameLayout.LayoutParams(dp(46), dp(46), Gravity.END or Gravity.TOP)
        filmParams.topMargin = dp(26)
        filmParams.rightMargin = dp(76)
        preview.addView(filmIcon, filmParams)

        val tuneIcon = makeIcon("sliders", dp(38), true) { openSettings() }
        val tuneParams = FrameLayout.LayoutParams(dp(46), dp(46), Gravity.END or Gravity.TOP)
        tuneParams.topMargin = dp(96)
        tuneParams.rightMargin = dp(76)
        preview.addView(tuneIcon, tuneParams)

        shutterButton = FrameLayout(this).apply {
            background = ringDrawable()
            isClickable = true
            isFocusable = true
            setOnClickListener { onShutterPressed() }
        }
        shutterCore = View(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(0xFFFFA01B.toInt(), ORANGE, 0xFFFF6900.toInt())
            ).apply { shape = GradientDrawable.OVAL }
        }
        shutterButton.addView(
            shutterCore,
            FrameLayout.LayoutParams(dp(68), dp(68), Gravity.CENTER)
        )
        val shutterParams = FrameLayout.LayoutParams(dp(92), dp(92), Gravity.END or Gravity.CENTER_VERTICAL)
        shutterParams.rightMargin = dp(28)
        preview.addView(shutterButton, shutterParams)

        val lensPill = TextView(this).apply {
            text = "26\nmm"
            gravity = Gravity.CENTER
            textSize = 14f
            setTextColor(ORANGE)
            background = roundedDrawable(0xFF343238.toInt(), dp(28), ORANGE, dp(2))
        }
        val lensParams = FrameLayout.LayoutParams(dp(58), dp(58), Gravity.END or Gravity.CENTER_VERTICAL)
        lensParams.rightMargin = dp(132)
        preview.addView(lensPill, lensParams)

        thumbnailView = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = roundedDrawable(0xFF3B3938.toInt(), dp(12), 0xFFBBBBBB.toInt(), dp(1))
            clipToOutline = true
            setOnClickListener { openLastMedia() }
        }
        val thumbParams = FrameLayout.LayoutParams(dp(62), dp(62), Gravity.END or Gravity.BOTTOM)
        thumbParams.rightMargin = dp(84)
        thumbParams.bottomMargin = dp(26)
        preview.addView(thumbnailView, thumbParams)

        statusText = TextView(this).apply {
            textSize = 12f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(7), dp(12), dp(7))
            background = roundedDrawable(0x99000000.toInt(), dp(20))
            visibility = View.GONE
        }
        val statusParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.START or Gravity.BOTTOM
        )
        statusParams.leftMargin = dp(18)
        statusParams.bottomMargin = dp(15)
        preview.addView(statusText, statusParams)

        val previewParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        )
        previewParams.topMargin = dp(4)
        previewParams.bottomMargin = dp(4)
        screen.addView(preview, previewParams)

        val bottomBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18), 0, dp(18), 0)
        }
        bottomBar.addView(
            makeIcon("switch", dp(42), true) { switchCamera() },
            LinearLayout.LayoutParams(dp(46), dp(48))
        )
        screen.addView(bottomBar, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(56)
        ))

        settingsOverlay = FrameLayout(this).apply {
            setBackgroundColor(SETTINGS_BACKGROUND)
            visibility = View.GONE
            elevation = dp(18).toFloat()
        }
        root.addView(
            settingsOverlay,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        buildSettingsPage()
        setContentView(root)
    }

    private fun buildSettingsPage() {
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(24), dp(12), dp(24), 0)
        }

        val back = FrameLayout(this).apply {
            background = roundedDrawable(0xFF242426.toInt(), dp(40), 0xFF414145.toInt(), dp(1))
            isClickable = true
            setOnClickListener { closeSettings() }
        }
        back.addView(
            CameraIconView(this, "back", Color.WHITE),
            FrameLayout.LayoutParams(dp(32), dp(32), Gravity.CENTER)
        )
        header.addView(back, LinearLayout.LayoutParams(dp(72), dp(72)))

        val titleColumn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18), 0, 0, 0)
        }
        titleColumn.addView(TextView(this).apply {
            text = "设置"
            textSize = 21f
            setTextColor(Color.WHITE)
            setTypeface(null, android.graphics.Typeface.BOLD)
        })
        titleColumn.addView(TextView(this).apply {
            text = "打开设置时相机会暂停以省电"
            textSize = 13f
            setTextColor(0xFF858389.toInt())
            setPadding(0, dp(3), 0, 0)
        })
        header.addView(titleColumn, LinearLayout.LayoutParams(0, dp(70), 1f))

        val done = TextView(this).apply {
            text = "完成"
            textSize = 16f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = roundedDrawable(ORANGE, dp(40))
            setOnClickListener { closeSettings() }
        }
        header.addView(done, LinearLayout.LayoutParams(dp(92), dp(58)))
        settingsOverlay.addView(
            header,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(88), Gravity.TOP
            )
        )

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        val infoCard = makeSettingsCard()
        infoCard.addView(buildInfoRow("aperture", "全新 LUNA.4 图像算法", "降低噪点，提升细节，保留真实细节"))
        infoCard.addView(makeDivider())
        infoCard.addView(buildInfoRow("aperture", "更新内容", "查看 6.2 版本的更新"))
        content.addView(infoCard)

        val sectionTitle = TextView(this).apply {
            text = "拍摄与保存"
            textSize = 14f
            setTextColor(ORANGE)
            setPadding(dp(6), dp(24), 0, dp(12))
        }
        content.addView(sectionTitle)

        val captureCard = makeSettingsCard()
        captureCard.addView(buildCaptureModeRow())
        captureCard.addView(makeDivider())
        captureCard.addView(buildRawRow())
        content.addView(captureCard)

        val scroll = ScrollView(this).apply {
            isFillViewport = false
            clipToPadding = false
            setPadding(0, 0, 0, dp(20))
            addView(content)
        }
        val width = resources.displayMetrics.widthPixels
        val height = resources.displayMetrics.heightPixels
        val contentWidth = (width * if (width >= height) 0.70f else 0.92f).toInt()
        val scrollParams = FrameLayout.LayoutParams(
            contentWidth,
            ViewGroup.LayoutParams.MATCH_PARENT,
            Gravity.TOP or Gravity.CENTER_HORIZONTAL
        )
        scrollParams.topMargin = dp(96)
        scrollParams.bottomMargin = dp(8)
        settingsOverlay.addView(scroll, scrollParams)
    }

    private fun makeSettingsCard(): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedDrawable(CARD_BACKGROUND, dp(26), CARD_BORDER, dp(1))
            clipToOutline = true
        }
    }

    private fun buildInfoRow(icon: String, title: String, subtitle: String): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18), dp(14), dp(18), dp(14))
        }
        val iconTile = makeIconTile(icon)
        row.addView(iconTile, LinearLayout.LayoutParams(dp(66), dp(66)))
        val textColumn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18), 0, 0, 0)
        }
        textColumn.addView(TextView(this).apply {
            text = title
            textSize = 17f
            setTextColor(Color.WHITE)
        })
        textColumn.addView(TextView(this).apply {
            text = subtitle
            textSize = 13f
            setTextColor(0xFF858389.toInt())
            setPadding(0, dp(4), 0, 0)
        })
        row.addView(textColumn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        return row
    }

    private fun buildCaptureModeRow(): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(16))
        }
        row.addView(makeIconTile("aperture"), LinearLayout.LayoutParams(dp(66), dp(66)))
        val textColumn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18), 0, dp(12), 0)
        }
        textColumn.addView(TextView(this).apply {
            text = "拍摄模式"
            textSize = 17f
            setTextColor(Color.WHITE)
        })
        textColumn.addView(TextView(this).apply {
            text = "选择照片或录像，返回取景界面后使用同一个橙色快门。"
            textSize = 13f
            setTextColor(0xFF858389.toInt())
            setPadding(0, dp(4), 0, 0)
        })
        row.addView(textColumn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val modes = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = roundedDrawable(0xFF242426.toInt(), dp(14))
            setPadding(dp(3), dp(3), dp(3), dp(3))
        }
        photoModeChip = makeModeChip("照片") { setCaptureMode(CaptureMode.PHOTO) }
        videoModeChip = makeModeChip("录像") { setCaptureMode(CaptureMode.VIDEO) }
        modes.addView(photoModeChip, LinearLayout.LayoutParams(dp(66), dp(40)))
        modes.addView(videoModeChip, LinearLayout.LayoutParams(dp(66), dp(40)))
        row.addView(modes)
        updateModeChips()
        return row
    }

    private fun buildRawRow(): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(16))
        }
        row.addView(makeIconTile("raw"), LinearLayout.LayoutParams(dp(66), dp(66)))
        val textColumn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18), 0, dp(12), 0)
        }
        textColumn.addView(TextView(this).apply {
            text = "RAW（DNG）格式"
            textSize = 17f
            setTextColor(Color.WHITE)
        })
        textColumn.addView(TextView(this).apply {
            text = "开启后使用 RAW（DNG）保存照片；关闭时使用 JPEG。"
            textSize = 13f
            setTextColor(0xFF858389.toInt())
            setPadding(0, dp(4), 0, 0)
        })
        row.addView(textColumn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        rawSwitch = Switch(this).apply {
            showText = false
            isChecked = selectedFormat == CameraPhotoQualityPolicy.Format.RAW_DNG
            thumbTintList = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(Color.WHITE, 0xFFE6E6E6.toInt())
            )
            trackTintList = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(ORANGE, 0xFF68686D.toInt())
            )
            setOnCheckedChangeListener { _, checked ->
                setRawFormatEnabled(checked)
            }
        }
        row.addView(rawSwitch)
        return row
    }

    private fun makeModeChip(label: String, action: () -> Unit): TextView {
        return TextView(this).apply {
            text = label
            textSize = 14f
            gravity = Gravity.CENTER
            setOnClickListener { action() }
        }
    }

    private fun makeIconTile(type: String): FrameLayout {
        val tile = FrameLayout(this).apply {
            background = roundedDrawable(0xFF332319.toInt(), dp(18))
        }
        if (type == "raw") {
            val raw = TextView(this).apply {
                text = "RAW"
                textSize = 14f
                setTextColor(ORANGE)
                gravity = Gravity.CENTER
                background = roundedDrawable(Color.TRANSPARENT, dp(9), ORANGE, dp(2))
            }
            tile.addView(raw, FrameLayout.LayoutParams(dp(48), dp(38), Gravity.CENTER))
        } else {
            tile.addView(
                CameraIconView(this, type, ORANGE),
                FrameLayout.LayoutParams(dp(46), dp(46), Gravity.CENTER)
            )
        }
        return tile
    }

    private fun makeDivider(): View {
        return View(this).apply {
            setBackgroundColor(0xFF343438.toInt())
        }.also {
            it.layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(1)
            ).apply {
                leftMargin = dp(84)
            }
        }
    }

    private fun makeIcon(type: String, size: Int, enabled: Boolean, action: () -> Unit): View {
        return FrameLayout(this).apply {
            alpha = if (enabled) 1f else 0.82f
            isClickable = enabled
            isFocusable = enabled
            if (enabled) setOnClickListener { action() }
            addView(
                CameraIconView(this@MainActivity, type, Color.WHITE),
                FrameLayout.LayoutParams(size, size, Gravity.CENTER)
            )
        }
    }

    private fun makePill(label: String): TextView {
        return TextView(this).apply {
            text = label
            textSize = 15f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = roundedDrawable(Color.TRANSPARENT, dp(30), 0xFF3A393D.toInt(), dp(1))
        }
    }

    private fun openSettings() {
        val state = coordinator?.state
        if (state == CameraLifecycleCoordinator.State.RECORDING ||
            state == CameraLifecycleCoordinator.State.PREPARING_RECORDING ||
            state == CameraLifecycleCoordinator.State.STOPPING_RECORDING
        ) {
            showStatus("请先结束录像，再打开设置")
            return
        }
        settingsOpen = true
        settingsReturnPending = coordinator != null
        syncRawSwitch()
        updateModeChips()
        settingsOverlay.visibility = View.VISIBLE
        coordinator?.close()
    }

    private fun closeSettings() {
        settingsOpen = false
        settingsOverlay.visibility = View.GONE
        if (coordinator == null) {
            if (textureView.isAvailable) ensurePreviewSurface(
                textureView.surfaceTexture, textureView.width, textureView.height
            )
        } else if (coordinator?.state == CameraLifecycleCoordinator.State.CLOSED) {
            settingsReturnPending = false
            openSelectedCamera()
        }
        // If the camera is still closing, onClosed() reopens it after cleanup.
    }

    private fun setCaptureMode(mode: CaptureMode) {
        captureMode = mode
        updateModeChips()
        updateShutterState(coordinator?.state)
    }

    private fun updateModeChips() {
        if (!::photoModeChip.isInitialized || !::videoModeChip.isInitialized) return
        val photoSelected = captureMode == CaptureMode.PHOTO
        photoModeChip.setTextColor(if (photoSelected) Color.WHITE else 0xFF9A989E.toInt())
        videoModeChip.setTextColor(if (!photoSelected) Color.WHITE else 0xFF9A989E.toInt())
        photoModeChip.background = if (photoSelected) roundedDrawable(ORANGE, dp(11))
            else roundedDrawable(Color.TRANSPARENT, dp(11))
        videoModeChip.background = if (!photoSelected) roundedDrawable(ORANGE, dp(11))
            else roundedDrawable(Color.TRANSPARENT, dp(11))
    }

    private fun setRawFormatEnabled(enabled: Boolean) {
        val next = if (enabled) {
            CameraPhotoQualityPolicy.Format.RAW_DNG
        } else {
            CameraPhotoQualityPolicy.Format.JPEG
        }
        try {
            val id = selectedCameraId
            if (id != null) {
                val manager = getSystemService(CameraManager::class.java)
                CameraPhotoQualityPolicy.select(manager.getCameraCharacteristics(id), next)
            }
            selectedFormat = next
            if (coordinator?.state == CameraLifecycleCoordinator.State.PHOTO_READY) {
                coordinator?.setPhotoFormat(next)
            }
            syncRawSwitch()
        } catch (t: Throwable) {
            syncRawSwitch()
            showStatus("当前镜头不支持所选照片格式")
        }
    }

    private fun syncRawSwitch() {
        if (!::rawSwitch.isInitialized) return
        rawSwitch.setOnCheckedChangeListener(null)
        rawSwitch.isChecked = selectedFormat == CameraPhotoQualityPolicy.Format.RAW_DNG
        rawSwitch.setOnCheckedChangeListener { _, checked -> setRawFormatEnabled(checked) }
    }

    private fun onShutterPressed() {
        if (captureMode == CaptureMode.PHOTO) capturePhoto() else toggleRecording()
    }

    override fun onResume() {
        super.onResume()
        surfaceDestroyed = false
        if (!settingsOpen && textureView.isAvailable) {
            ensurePreviewSurface(textureView.surfaceTexture, textureView.width, textureView.height)
        }
        if (!settingsOpen) coordinator?.onHostResumed()
    }

    override fun onPause() {
        coordinator?.onHostStopped()
        super.onPause()
    }

    override fun onDestroy() {
        activityDestroying = true
        val active = coordinator
        if (active != null) {
            active.close()
        } else {
            releasePreviewSurface()
            cameraThread.quitSafely()
        }
        super.onDestroy()
    }

    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
        ensurePreviewSurface(surface, width, height)
    }

    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
        surface.setDefaultBufferSize(width.coerceAtLeast(1), height.coerceAtLeast(1))
    }

    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
        surfaceDestroyed = true
        pendingSurfaceTexture = surface
        coordinator?.close()
        if (coordinator == null) releasePreviewSurface()
        return false
    }

    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit

    private fun ensurePreviewSurface(surfaceTexture: SurfaceTexture?, width: Int, height: Int) {
        if (surfaceTexture == null || activityDestroying || settingsOpen) return
        if (previewSurface == null || !previewSurface!!.isValid) {
            surfaceTexture.setDefaultBufferSize(width.coerceAtLeast(1), height.coerceAtLeast(1))
            previewSurface = Surface(surfaceTexture)
        }
        if (!hasPermission(Manifest.permission.CAMERA)) {
            requestPermissions(arrayOf(Manifest.permission.CAMERA), REQUEST_CAMERA)
            return
        }
        if (coordinator == null) {
            coordinator = CameraLifecycleCoordinator(
                context = this,
                cameraHandler = cameraHandler,
                callbackExecutor = uiExecutor,
                previewSurface = previewSurface ?: return,
                targetFps = 60
            )
            openSelectedCamera()
        } else if (coordinator?.state == CameraLifecycleCoordinator.State.CLOSED) {
            openSelectedCamera()
        } else {
            coordinator?.onHostResumed()
        }
    }

    private fun openSelectedCamera() {
        if (settingsOpen || activityDestroying || surfaceDestroyed) return
        val id = selectedCameraId ?: run {
            showStatus("没有可用的 Camera2 镜头")
            return
        }
        val active = coordinator ?: return
        if (active.state != CameraLifecycleCoordinator.State.CLOSED) return
        active.open(id, selectedFormat, cameraListener)
    }

    private fun chooseInitialCameraId(manager: CameraManager, ids: List<String>): String? {
        return ids.firstOrNull { id ->
            try {
                manager.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING) ==
                    CameraCharacteristics.LENS_FACING_BACK
            } catch (_: Exception) {
                false
            }
        } ?: ids.firstOrNull()
    }

    private fun switchCamera() {
        if (cameraIds.size < 2) {
            showStatus("设备只公开了一个 Camera2 镜头")
            return
        }
        val current = selectedCameraId ?: cameraIds.first()
        val nextIndex = (cameraIds.indexOf(current) + 1).mod(cameraIds.size)
        val nextCameraId = cameraIds[nextIndex]
        try {
            val manager = getSystemService(CameraManager::class.java)
            val nextCharacteristics = manager.getCameraCharacteristics(nextCameraId)
            CameraPhotoQualityPolicy.select(nextCharacteristics, selectedFormat)
        } catch (t: Throwable) {
            showStatus("目标镜头不支持当前照片格式，请先切换为 JPEG")
            return
        }
        pendingSwitchCameraId = nextCameraId
        coordinator?.close()
    }

    private fun capturePhoto() {
        val active = coordinator ?: return
        if (active.state != CameraLifecycleCoordinator.State.PHOTO_READY) {
            showStatus("请等待相机就绪")
            return
        }
        val file = createOutputFile(
            Environment.DIRECTORY_PICTURES, "IMG", selectedFormat.extension
        )
        active.capturePhoto(file, currentDeviceOrientationDegrees())
    }

    private fun toggleRecording() {
        val active = coordinator ?: return
        if (active.state == CameraLifecycleCoordinator.State.RECORDING) {
            active.stopRecording()
            return
        }
        if (active.state != CameraLifecycleCoordinator.State.PHOTO_READY) {
            showStatus("请等待相机就绪")
            return
        }
        if (!hasPermission(Manifest.permission.RECORD_AUDIO)) {
            pendingRecordAfterPermission = true
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQUEST_AUDIO)
            return
        }
        startRecordingNow()
    }

    private fun startRecordingNow() {
        val active = coordinator ?: return
        if (active.state != CameraLifecycleCoordinator.State.PHOTO_READY) {
            pendingRecordAfterPermission = true
            return
        }
        val cameraId = selectedCameraId ?: return
        val orientationHint = try {
            computeVideoOrientationHint(cameraId, currentDisplayRotationDegrees())
        } catch (t: Throwable) {
            showStatus("无法计算录像方向")
            return
        }
        val file = createOutputFile(Environment.DIRECTORY_MOVIES, "VID", "mp4")
        active.startRecording(
            file = file,
            width = VIDEO_WIDTH,
            height = VIDEO_HEIGHT,
            fps = VIDEO_FPS,
            bitRate = VIDEO_BIT_RATE,
            orientationHint = orientationHint
        )
    }

    private fun updateShutterState(state: CameraLifecycleCoordinator.State?) {
        if (!::shutterButton.isInitialized) return
        val active = state == CameraLifecycleCoordinator.State.PHOTO_READY ||
            state == CameraLifecycleCoordinator.State.RECORDING
        shutterButton.isEnabled = active
        shutterButton.alpha = if (active) 1f else 0.55f
        val recording = state == CameraLifecycleCoordinator.State.RECORDING
        shutterCore.background = if (recording) {
            GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(0xFFFF5C43.toInt(), 0xFFE63D2D.toInt())
            ).apply { shape = GradientDrawable.OVAL }
        } else {
            GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(0xFFFFA01B.toInt(), ORANGE, 0xFFFF6900.toInt())
            ).apply { shape = GradientDrawable.OVAL }
        }
    }

    private fun updateThumbnail(uri: Uri) {
        try {
            thumbnailView.setImageURI(uri)
        } catch (_: Throwable) {
            thumbnailView.setImageDrawable(null)
        }
    }

    private fun openLastMedia() {
        val uri = lastMediaUri ?: return
        try {
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, lastMediaMime)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(intent)
        } catch (_: Throwable) {
            showStatus("无法打开这份媒体文件")
        }
    }

    private fun showStatus(message: String, persistent: Boolean = false) {
        if (!::statusText.isInitialized) return
        uiHandler.removeCallbacks(hideStatusRunnable)
        statusText.text = message
        statusText.visibility = View.VISIBLE
        if (!persistent) uiHandler.postDelayed(hideStatusRunnable, 2400L)
    }

    private fun createOutputFile(directoryType: String, prefix: String, extension: String): File {
        val directory = getExternalFilesDir(directoryType) ?: filesDir
        if (!directory.exists()) directory.mkdirs()
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())
        return File(directory, prefix + "_" + stamp + "." + extension)
    }

    private fun currentDeviceOrientationDegrees(): Int = currentDisplayRotationDegrees()

    private fun computeVideoOrientationHint(cameraId: String, deviceOrientationDegrees: Int): Int {
        val manager = getSystemService(CameraManager::class.java)
        val characteristics = manager.getCameraCharacteristics(cameraId)
        val sensorOrientation = characteristics.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 0
        val frontFacing = characteristics.get(CameraCharacteristics.LENS_FACING) ==
            CameraCharacteristics.LENS_FACING_FRONT
        return CameraPhotoQualityPolicy.computeCaptureOrientation(
            sensorOrientation, deviceOrientationDegrees, frontFacing
        )
    }

    private fun currentDisplayRotationDegrees(): Int {
        return when (windowManager.defaultDisplay.rotation) {
            Surface.ROTATION_90 -> 90
            Surface.ROTATION_180 -> 180
            Surface.ROTATION_270 -> 270
            else -> 0
        }
    }

    private fun hasPermission(permission: String): Boolean {
        return checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        when (requestCode) {
            REQUEST_CAMERA -> {
                if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
                    textureView.surfaceTexture?.let {
                        ensurePreviewSurface(it, textureView.width, textureView.height)
                    }
                } else {
                    showStatus("需要相机权限才能显示预览", true)
                }
            }
            REQUEST_AUDIO -> {
                if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
                    if (coordinator?.state == CameraLifecycleCoordinator.State.PHOTO_READY) {
                        pendingRecordAfterPermission = false
                        startRecordingNow()
                    }
                } else {
                    pendingRecordAfterPermission = false
                    showStatus("未授予麦克风权限，无法录制带声音的视频", true)
                }
            }
        }
    }

    private fun releasePreviewSurface() {
        try { previewSurface?.release() } catch (_: Exception) {}
        previewSurface = null
        try { pendingSurfaceTexture?.release() } catch (_: Exception) {}
        pendingSurfaceTexture = null
    }

    private fun roundedDrawable(
        fill: Int,
        radius: Int,
        stroke: Int? = null,
        strokeWidth: Int = 0
    ): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(fill)
            cornerRadius = radius.toFloat()
            if (stroke != null && strokeWidth > 0) setStroke(strokeWidth, stroke)
        }
    }

    private fun ringDrawable(): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(0xFF4A484B.toInt())
            setStroke(dp(5), 0xFF777277.toInt())
        }
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    private class CameraIconView(
        context: android.content.Context,
        private val type: String,
        color: Int
    ) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            style = Paint.Style.STROKE
            strokeWidth = 2.1f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val side = minOf(width, height).toFloat()
            val scale = side / 36f
            val save = canvas.save()
            canvas.translate((width - side) / 2f, (height - side) / 2f)
            canvas.scale(scale, scale)
            when (type) {
                "gear" -> drawGear(canvas)
                "flash" -> drawFlash(canvas)
                "camera", "switch" -> drawCamera(canvas)
                "film" -> drawFilm(canvas)
                "sliders" -> drawSliders(canvas)
                "back" -> drawBack(canvas)
                "aperture" -> drawAperture(canvas)
            }
            canvas.restoreToCount(save)
        }

        private fun drawGear(canvas: Canvas) {
            val path = Path()
            for (i in 0 until 24) {
                val angle = Math.PI * i / 12.0
                val radius = if (i % 3 == 0 || i % 3 == 1) 15.5f else 12.5f
                val x = 18f + kotlin.math.cos(angle).toFloat() * radius
                val y = 18f + kotlin.math.sin(angle).toFloat() * radius
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            path.close()
            canvas.drawPath(path, paint)
            canvas.drawCircle(18f, 18f, 5f, paint)
        }

        private fun drawFlash(canvas: Canvas) {
            val bolt = Path().apply {
                moveTo(20f, 3f); lineTo(9f, 19f); lineTo(16f, 19f)
                lineTo(12f, 33f); lineTo(27f, 14f); lineTo(20f, 14f); close()
            }
            canvas.drawPath(bolt, paint)
            canvas.drawLine(7f, 7f, 29f, 29f, paint)
        }

        private fun drawCamera(canvas: Canvas) {
            val body = RectF(4f, 10f, 32f, 29f)
            canvas.drawRoundRect(body, 4f, 4f, paint)
            canvas.drawRoundRect(RectF(10f, 6f, 18f, 11f), 1.5f, 1.5f, paint)
            canvas.drawCircle(18f, 19.5f, 6f, paint)
            if (type == "switch") {
                canvas.drawArc(RectF(7f, 2f, 29f, 34f), 205f, 65f, false, paint)
                canvas.drawLine(7f, 2f, 7f, 8f, paint)
                canvas.drawLine(7f, 2f, 13f, 2f, paint)
            }
        }

        private fun drawFilm(canvas: Canvas) {
            canvas.drawRoundRect(RectF(3f, 7f, 33f, 29f), 3f, 3f, paint)
            for (x in 8..28 step 7) {
                canvas.drawLine(x.toFloat(), 7f, x.toFloat(), 11f, paint)
                canvas.drawLine(x.toFloat(), 25f, x.toFloat(), 29f, paint)
            }
        }

        private fun drawSliders(canvas: Canvas) {
            canvas.drawLine(5f, 9f, 31f, 9f, paint)
            canvas.drawLine(5f, 18f, 31f, 18f, paint)
            canvas.drawLine(5f, 27f, 31f, 27f, paint)
            canvas.drawCircle(13f, 9f, 3f, paint)
            canvas.drawCircle(24f, 18f, 3f, paint)
            canvas.drawCircle(11f, 27f, 3f, paint)
        }

        private fun drawBack(canvas: Canvas) {
            canvas.drawLine(22f, 5f, 10f, 18f, paint)
            canvas.drawLine(10f, 18f, 22f, 31f, paint)
        }

        private fun drawAperture(canvas: Canvas) {
            canvas.drawCircle(18f, 18f, 14f, paint)
            for (i in 0 until 6) {
                val angle = Math.PI * i / 3.0
                val x1 = 18f + kotlin.math.cos(angle).toFloat() * 4f
                val y1 = 18f + kotlin.math.sin(angle).toFloat() * 4f
                val x2 = 18f + kotlin.math.cos(angle + 0.72).toFloat() * 13f
                val y2 = 18f + kotlin.math.sin(angle + 0.72).toFloat() * 13f
                canvas.drawLine(x1, y1, x2, y2, paint)
            }
        }
    }

    private inner class PreviewBorderView(context: android.content.Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xDDECE9E4.toInt()
            style = Paint.Style.STROKE
            strokeWidth = dp(2).toFloat()
            strokeCap = Paint.Cap.ROUND
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            val m = dp(10).toFloat()
            val corner = dp(38).toFloat()
            val topY = m
            val bottomY = h - m
            val leftX = m
            val rightX = w - m

            // Four broken corner brackets.
            canvas.drawLine(leftX, topY + corner, leftX, topY + dp(4), paint)
            canvas.drawLine(leftX, topY + dp(4), leftX + corner, topY + dp(4), paint)
            canvas.drawLine(rightX - corner, topY + dp(4), rightX, topY + dp(4), paint)
            canvas.drawLine(rightX, topY + dp(4), rightX, topY + corner, paint)

            canvas.drawLine(leftX, bottomY - corner, leftX, bottomY - dp(4), paint)
            canvas.drawLine(leftX, bottomY - dp(4), leftX + corner, bottomY - dp(4), paint)
            canvas.drawLine(rightX - corner, bottomY - dp(4), rightX, bottomY - dp(4), paint)
            canvas.drawLine(rightX, bottomY - dp(4), rightX, bottomY - corner, paint)

            // Small calibration marks around the perimeter.
            canvas.drawLine(w * 0.12f, topY + dp(4), w * 0.16f, topY + dp(4), paint)
            canvas.drawLine(w * 0.46f, topY + dp(4), w * 0.67f, topY + dp(4), paint)
            canvas.drawLine(w * 0.90f, topY + dp(4), w * 0.94f, topY + dp(4), paint)
            canvas.drawLine(w * 0.14f, bottomY - dp(4), w * 0.18f, bottomY - dp(4), paint)
            canvas.drawLine(w * 0.32f, bottomY - dp(4), w * 0.35f, bottomY - dp(4), paint)
            canvas.drawLine(w * 0.81f, bottomY - dp(4), w * 0.88f, bottomY - dp(4), paint)
            canvas.drawLine(w * 0.94f, bottomY - dp(4), w * 0.97f, bottomY - dp(4), paint)
            canvas.drawLine(leftX, h * 0.24f, leftX, h * 0.34f, paint)
            canvas.drawLine(leftX, h * 0.70f, leftX, h * 0.80f, paint)
            canvas.drawLine(rightX, h * 0.24f, rightX, h * 0.34f, paint)
            canvas.drawLine(rightX, h * 0.70f, rightX, h * 0.80f, paint)
        }
    }

    private inner class ExposureScaleView(context: android.content.Context) : View(context) {
        private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFECE9E5.toInt()
            strokeWidth = dp(1).toFloat()
        }
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = dp(14).toFloat()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val x = dp(12).toFloat()
            val top = dp(12).toFloat()
            val bottom = height - dp(12).toFloat()
            canvas.drawLine(x, top, x, bottom, linePaint)
            var y = top
            var index = 0
            while (y <= bottom) {
                val length = if (index % 5 == 0) dp(15).toFloat() else dp(8).toFloat()
                canvas.drawLine(x, y, x + length, y, linePaint)
                y += dp(8).toFloat()
                index++
            }
            val center = height * 0.5f
            val arrow = Path().apply {
                moveTo(dp(30).toFloat(), center)
                lineTo(dp(42).toFloat(), center - dp(7))
                lineTo(dp(42).toFloat(), center + dp(7))
                close()
            }
            val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
            canvas.drawPath(arrow, fill)
            canvas.drawText("+0.1", dp(48).toFloat(), center + dp(5).toFloat(), textPaint)
        }
    }

    companion object {
        private const val REQUEST_CAMERA = 1001
        private const val REQUEST_AUDIO = 1002
        private const val VIDEO_WIDTH = 1920
        private const val VIDEO_HEIGHT = 1080
        private const val VIDEO_FPS = 60
        private const val VIDEO_BIT_RATE = 20_000_000

        private val ORANGE = Color.rgb(255, 120, 0)
        private val SETTINGS_BACKGROUND = Color.rgb(11, 11, 13)
        private val CARD_BACKGROUND = Color.rgb(25, 25, 28)
        private val CARD_BORDER = Color.rgb(55, 55, 59)
    }
}
