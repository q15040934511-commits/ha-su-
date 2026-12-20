package com.xpanmode.app

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.HandlerThread
import android.view.Gravity
import android.view.Surface
import android.view.TextureView
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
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
 * Small native Android host for the Camera2 source modules.
 *
 * The Activity owns the preview Surface and permission prompts. The shared
 * CameraLifecycleCoordinator owns CameraDevice, CameraCaptureSession,
 * ImageReader and recording resources.
 */
class MainActivity : Activity(), TextureView.SurfaceTextureListener {
    private lateinit var cameraThread: HandlerThread
    private lateinit var cameraHandler: Handler
    private lateinit var textureView: TextureView
    private lateinit var statusText: TextView
    private lateinit var captureButton: Button
    private lateinit var recordButton: Button
    private lateinit var formatButton: Button
    private lateinit var switchButton: Button

    private var previewSurface: Surface? = null
    private var pendingSurfaceTexture: SurfaceTexture? = null
    private var coordinator: CameraLifecycleCoordinator? = null
    private var cameraIds: List<String> = emptyList()
    private var selectedCameraId: String? = null
    private var selectedFormat = CameraPhotoQualityPolicy.Format.JPEG
    private var pendingSwitchCameraId: String? = null
    private var pendingRecordAfterPermission = false
    private var surfaceDestroyed = false
    private var activityDestroying = false

    private val uiExecutor = Executor { command -> runOnUiThread(command) }

    private val cameraListener = object : CameraLifecycleCoordinator.Listener {
        override fun onStateChanged(state: CameraLifecycleCoordinator.State) {
            statusText.text = when (state) {
                CameraLifecycleCoordinator.State.CLOSED -> "相机已关闭"
                CameraLifecycleCoordinator.State.OPENING -> "正在打开相机…"
                CameraLifecycleCoordinator.State.CONFIGURING_PHOTO -> "正在准备拍照模式…"
                CameraLifecycleCoordinator.State.PHOTO_READY -> "相机就绪 · ${selectedFormat.label}"
                CameraLifecycleCoordinator.State.SWITCHING_TO_VIDEO -> "正在切换录像模式…"
                CameraLifecycleCoordinator.State.PREPARING_RECORDING -> "正在准备 H.264 + AAC…"
                CameraLifecycleCoordinator.State.RECORDING -> "录像中 · 1080p60 · AAC"
                CameraLifecycleCoordinator.State.STOPPING_RECORDING -> "正在完成 MP4…"
                CameraLifecycleCoordinator.State.CLOSING -> "正在安全关闭相机…"
                CameraLifecycleCoordinator.State.ERROR -> "相机发生错误"
            }
            updateButtons(state)
            if (state == CameraLifecycleCoordinator.State.PHOTO_READY &&
                pendingRecordAfterPermission
            ) {
                pendingRecordAfterPermission = false
                startRecordingNow()
            }
        }

        override fun onPhotoProfileReady(profile: CameraPhotoQualityPolicy.Profile) {
            statusText.text = "拍照模式 · ${profile.description}"
            formatButton.text = if (profile.format == CameraPhotoQualityPolicy.Format.JPEG) {
                "JPEG / RAW"
            } else {
                "RAW / JPEG"
            }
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
                statusText.text = "照片已保存到 Pictures/Hassle Kam：${uri.lastPathSegment}"
            } catch (t: Throwable) {
                statusText.text = "照片已拍摄，但媒体库发布失败：${file.absolutePath}"
            }
        }

        override fun onRecordingStateChanged(
            state: com.xpanmode.app.prototype.VideoRecordingController.State
        ) {
            recordButton.text =
                if (state == com.xpanmode.app.prototype.VideoRecordingController.State.RECORDING) {
                    "停止录像"
                } else {
                    "开始录像"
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
                statusText.text = "录像已保存到 Movies/Hassle Kam：${uri.lastPathSegment}"
            } catch (t: Throwable) {
                statusText.text = "MP4 已生成，媒体库发布失败：${file.absolutePath}"
            }
        }

        override fun onError(message: String, cause: Throwable?) {
            statusText.text = cause?.message?.let { "$message · $it" } ?: message
        }

        override fun onClosed() {
            recordButton.text = "开始录像"

            val switchTo = pendingSwitchCameraId
            if (switchTo != null && !activityDestroying && !surfaceDestroyed) {
                pendingSwitchCameraId = null
                selectedCameraId = switchTo
                openSelectedCamera()
                return
            }

            if (activityDestroying || surfaceDestroyed) {
                releasePreviewSurface()
                val oldCoordinator = coordinator
                coordinator = null
                try { oldCoordinator?.dispose() } catch (_: Exception) {}
                if (activityDestroying) {
                    cameraThread.quitSafely()
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.rgb(16, 20, 18)
        window.navigationBarColor = Color.rgb(16, 20, 18)

        cameraThread = HandlerThread("hasslekam-camera").apply { start() }
        cameraHandler = Handler(cameraThread.looper)

        buildInterface()
        textureView.surfaceTextureListener = this

        val manager = getSystemService(CameraManager::class.java)
        cameraIds = try {
            manager.cameraIdList.toList()
        } catch (t: Throwable) {
            emptyList()
        }
        selectedCameraId = chooseInitialCameraId(manager, cameraIds)
    }

    private fun buildInterface() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(16, 20, 18))
            setPadding(dp(12), dp(10), dp(12), dp(12))
        }

        statusText = TextView(this).apply {
            text = "等待相机预览…"
            textSize = 13f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(8), dp(4), dp(10))
        }
        root.addView(
            statusText,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        textureView = TextureView(this).apply {
            isOpaque = true
        }
        root.addView(
            textureView,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        )

        captureButton = makeButton("拍照") { capturePhoto() }
        recordButton = makeButton("开始录像") { toggleRecording() }
        formatButton = makeButton("JPEG / RAW") { togglePhotoFormat() }
        switchButton = makeButton("切换镜头") { switchCamera() }

        root.addView(makeButtonRow(captureButton, recordButton))
        root.addView(makeButtonRow(formatButton, switchButton))
        setContentView(root)
        updateButtons(CameraLifecycleCoordinator.State.CLOSED)
    }

    private fun makeButton(text: String, action: () -> Unit): Button {
        return Button(this).apply {
            this.text = text
            textSize = 13f
            isAllCaps = false
            setOnClickListener { action() }
        }
    }

    private fun makeButtonRow(first: Button, second: Button): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(first, LinearLayout.LayoutParams(0, dp(52), 1f))
            addView(second, LinearLayout.LayoutParams(0, dp(52), 1f))
        }
    }

    override fun onResume() {
        super.onResume()
        surfaceDestroyed = false
        if (textureView.isAvailable) {
            ensurePreviewSurface(textureView.surfaceTexture, textureView.width, textureView.height)
        }
        coordinator?.onHostResumed()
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

    override fun onSurfaceTextureAvailable(
        surface: SurfaceTexture,
        width: Int,
        height: Int
    ) {
        ensurePreviewSurface(surface, width, height)
    }

    override fun onSurfaceTextureSizeChanged(
        surface: SurfaceTexture,
        width: Int,
        height: Int
    ) {
        surface.setDefaultBufferSize(width.coerceAtLeast(1), height.coerceAtLeast(1))
    }

    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
        surfaceDestroyed = true
        pendingSurfaceTexture = surface
        coordinator?.close()
        if (coordinator == null) {
            releasePreviewSurface()
        }
        // Returning false keeps SurfaceTexture ownership with this Activity.
        // The app releases it only after Camera2 confirms the session is closed.
        return false
    }

    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit

    private fun ensurePreviewSurface(surfaceTexture: SurfaceTexture?, width: Int, height: Int) {
        if (surfaceTexture == null || activityDestroying) return
        if (previewSurface == null || !previewSurface!!.isValid) {
            surfaceTexture.setDefaultBufferSize(width.coerceAtLeast(1), height.coerceAtLeast(1))
            previewSurface = Surface(surfaceTexture)
        }
        if (!hasPermission(Manifest.permission.CAMERA)) {
            requestPermissions(arrayOf(Manifest.permission.CAMERA), REQUEST_CAMERA)
            return
        }
        if (coordinator == null) {
            val surface = previewSurface ?: return
            coordinator = CameraLifecycleCoordinator(
                context = this,
                cameraHandler = cameraHandler,
                callbackExecutor = uiExecutor,
                previewSurface = surface,
                targetFps = 60
            )
            openSelectedCamera()
        } else {
            coordinator?.onHostResumed()
        }
    }

    private fun openSelectedCamera() {
        val id = selectedCameraId ?: run {
            statusText.text = "没有可用的 Camera2 镜头"
            return
        }
        val active = coordinator ?: return
        active.open(id, selectedFormat, cameraListener)
    }

    private fun chooseInitialCameraId(
        manager: CameraManager,
        ids: List<String>
    ): String? {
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
            statusText.text = "设备只公开了一个 Camera2 镜头"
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
            statusText.text = "目标镜头不支持当前照片格式，请先切换为 JPEG：${t.message}"
            return
        }
        pendingSwitchCameraId = nextCameraId
        coordinator?.close()
    }

    private fun capturePhoto() {
        val active = coordinator ?: return
        if (active.state != CameraLifecycleCoordinator.State.PHOTO_READY) {
            statusText.text = "请等待相机就绪"
            return
        }
        val extension = selectedFormat.extension
        val file = createOutputFile(Environment.DIRECTORY_PICTURES, "IMG", extension)
        active.capturePhoto(file, currentDeviceOrientationDegrees())
    }

    private fun togglePhotoFormat() {
        val next = if (selectedFormat == CameraPhotoQualityPolicy.Format.JPEG) {
            CameraPhotoQualityPolicy.Format.RAW_DNG
        } else {
            CameraPhotoQualityPolicy.Format.JPEG
        }
        val id = selectedCameraId ?: return
        try {
            val manager = getSystemService(CameraManager::class.java)
            val characteristics = manager.getCameraCharacteristics(id)
            CameraPhotoQualityPolicy.select(characteristics, next)
            selectedFormat = next
            coordinator?.setPhotoFormat(next)
        } catch (t: Throwable) {
            statusText.text = "当前镜头不支持所选照片格式：${t.message}"
        }
    }

    private fun toggleRecording() {
        val active = coordinator ?: return
        if (active.state == CameraLifecycleCoordinator.State.RECORDING) {
            active.stopRecording()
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
            statusText.text = "无法计算录像方向：${t.message}"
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

    private fun createOutputFile(directoryType: String, prefix: String, extension: String): File {
        val directory = getExternalFilesDir(directoryType)
            ?: filesDir
        if (!directory.exists()) directory.mkdirs()
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())
        return File(directory, "${prefix}_${stamp}.${extension}")
    }

    private fun currentDeviceOrientationDegrees(): Int {
        return currentDisplayRotationDegrees()
    }

    private fun computeVideoOrientationHint(
        cameraId: String,
        deviceOrientationDegrees: Int
    ): Int {
        val manager = getSystemService(CameraManager::class.java)
        val characteristics = manager.getCameraCharacteristics(cameraId)
        val sensorOrientation = characteristics.get(
            CameraCharacteristics.SENSOR_ORIENTATION
        ) ?: 0
        val frontFacing = characteristics.get(
            CameraCharacteristics.LENS_FACING
        ) == CameraCharacteristics.LENS_FACING_FRONT
        return CameraPhotoQualityPolicy.computeCaptureOrientation(
            sensorOrientation,
            deviceOrientationDegrees,
            frontFacing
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
                    statusText.text = "需要相机权限才能显示预览"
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
                    statusText.text = "未授予麦克风权限，无法录制带声音的视频"
                }
            }
        }
    }

    private fun updateButtons(state: CameraLifecycleCoordinator.State) {
        val ready = state == CameraLifecycleCoordinator.State.PHOTO_READY
        captureButton.isEnabled = ready
        formatButton.isEnabled = ready
        switchButton.isEnabled = state == CameraLifecycleCoordinator.State.PHOTO_READY ||
            state == CameraLifecycleCoordinator.State.CLOSED
        recordButton.isEnabled = ready ||
            state == CameraLifecycleCoordinator.State.RECORDING
        recordButton.text = if (state == CameraLifecycleCoordinator.State.RECORDING) {
            "停止录像"
        } else {
            "开始录像"
        }
    }

    private fun releasePreviewSurface() {
        try { previewSurface?.release() } catch (_: Exception) {}
        previewSurface = null
        try { pendingSurfaceTexture?.release() } catch (_: Exception) {}
        pendingSurfaceTexture = null
    }

    private fun dp(value: Int): Int {
        return (value * resources.displayMetrics.density).toInt()
    }

    companion object {
        private const val REQUEST_CAMERA = 1001
        private const val REQUEST_AUDIO = 1002
        private const val VIDEO_WIDTH = 1920
        private const val VIDEO_HEIGHT = 1080
        private const val VIDEO_FPS = 60
        private const val VIDEO_BIT_RATE = 20_000_000
    }
}
