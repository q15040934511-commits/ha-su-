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
import android.view.Surface
import android.view.TextureView
import com.xpanmode.app.prototype.CameraLifecycleCoordinator
import com.xpanmode.app.prototype.CameraPhotoQualityPolicy
import com.xpanmode.app.prototype.PhotoMediaStorePublisher
import com.xpanmode.app.prototype.VideoMediaStorePublisher
import com.xpanmode.app.ui.CameraGlassUi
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
    private lateinit var glassUi: CameraGlassUi
    private var videoMode = false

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
            glassUi.setStatus(when (state) {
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
            })
            updateButtons(state)
            if (state == CameraLifecycleCoordinator.State.PHOTO_READY &&
                pendingRecordAfterPermission
            ) {
                pendingRecordAfterPermission = false
                startRecordingNow()
            }
        }

        override fun onPhotoProfileReady(profile: CameraPhotoQualityPolicy.Profile) {
            glassUi.setStatus("拍照模式 · ${profile.description}")
            glassUi.setFormatLabel(
                profile.format != CameraPhotoQualityPolicy.Format.JPEG
            )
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
                glassUi.setStatus( "照片已保存到 Pictures/Hassle Kam：${uri.lastPathSegment}")
            } catch (t: Throwable) {
                glassUi.setStatus( "照片已拍摄，但媒体库发布失败：${file.absolutePath}")
            }
        }

        override fun onRecordingStateChanged(
            state: com.xpanmode.app.prototype.VideoRecordingController.State
        ) {
            glassUi.setRecording(
                state == com.xpanmode.app.prototype.VideoRecordingController.State.RECORDING
            )
        }

        override fun onRecordingSaved(file: File) {
            try {
                val uri = VideoMediaStorePublisher.publish(
                    this@MainActivity,
                    file,
                    file.name
                )
                file.delete()
                glassUi.setStatus( "录像已保存到 Movies/Hassle Kam：${uri.lastPathSegment}")
            } catch (t: Throwable) {
                glassUi.setStatus( "MP4 已生成，媒体库发布失败：${file.absolutePath}")
            }
        }

        override fun onError(message: String, cause: Throwable?) {
            glassUi.setStatus(cause?.message?.let { "$message · $it" } ?: message)
        }

        override fun onClosed() {
            glassUi.setRecording(false)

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
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            window.setDecorFitsSystemWindows(false)
        }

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
        textureView = TextureView(this).apply {
            isOpaque = true
        }
        glassUi = CameraGlassUi(
            context = this,
            preview = textureView,
            callbacks = object : CameraGlassUi.Callbacks {
                override fun onCapture() = capturePhoto()
                override fun onToggleRecording() = toggleRecording()
                override fun onToggleFormat() = togglePhotoFormat()
                override fun onSwitchCamera() = switchCamera()
                override fun onModeChanged(videoMode: Boolean) {
                    this@MainActivity.videoMode = videoMode
                    glassUi.setStatus(
                        if (videoMode) "录像模式 · 1080p60 · AAC"
                        else "拍照模式 · ${selectedFormat.label}"
                    )
                }
            }
        )
        setContentView(glassUi.root)
        glassUi.setFormatLabel(false)
        updateButtons(CameraLifecycleCoordinator.State.CLOSED)
    }

    override fun onResume() {
        super.onResume()
        glassUi.startBackdrop()
        surfaceDestroyed = false
        if (textureView.isAvailable) {
            ensurePreviewSurface(textureView.surfaceTexture, textureView.width, textureView.height)
        }
        coordinator?.onHostResumed()
    }

    override fun onPause() {
        glassUi.stopBackdrop()
        coordinator?.onHostStopped()
        super.onPause()
    }

    override fun onDestroy() {
        glassUi.stopBackdrop()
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
            glassUi.setStatus( "没有可用的 Camera2 镜头")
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
            glassUi.setStatus( "设备只公开了一个 Camera2 镜头")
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
            glassUi.setStatus( "目标镜头不支持当前照片格式，请先切换为 JPEG：${t.message}")
            return
        }
        pendingSwitchCameraId = nextCameraId
        coordinator?.close()
    }

    private fun capturePhoto() {
        val active = coordinator ?: return
        if (active.state != CameraLifecycleCoordinator.State.PHOTO_READY) {
            glassUi.setStatus( "请等待相机就绪")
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
            glassUi.setFormatLabel(next != CameraPhotoQualityPolicy.Format.JPEG)
            coordinator?.setPhotoFormat(next)
        } catch (t: Throwable) {
            glassUi.setStatus( "当前镜头不支持所选照片格式：${t.message}")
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
            glassUi.setStatus( "无法计算录像方向：${t.message}")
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
                    glassUi.setStatus( "需要相机权限才能显示预览")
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
                    glassUi.setStatus( "未授予麦克风权限，无法录制带声音的视频")
                }
            }
        }
    }

    private fun updateButtons(state: CameraLifecycleCoordinator.State) {
        val ready = state == CameraLifecycleCoordinator.State.PHOTO_READY
        val recording = state == CameraLifecycleCoordinator.State.RECORDING
        glassUi.setControlsEnabled(
            ready || recording || state == CameraLifecycleCoordinator.State.CLOSED
        )
        glassUi.setRecording(recording)
    }

    private fun releasePreviewSurface() {
        try { previewSurface?.release() } catch (_: Exception) {}
        previewSurface = null
        try { pendingSurfaceTexture?.release() } catch (_: Exception) {}
        pendingSurfaceTexture = null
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
