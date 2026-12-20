# Camera2 改造代码集成指南

## 1. 这份代码是什么

本指南面向独立实现模块，说明怎样把 60 FPS 预览、静音录像和 MP4 保存接入一个拥有 CameraDevice 的 Android 相机应用。

“上游代码”指原相机作者的公开项目资料，不代表用户提供的 6.2 APK 有完整、逐版本对应的公开源码。本仓库代码是独立编写的 Android API 实现，不是从上游复制的整套相机代码。

## 2. 当前代码文件

### 预览 / 拍照
- `prototype/CameraFpsPolicy.kt`：按 AE FPS ranges、预览尺寸和同一 Session 的其他输出流最短帧间隔选择预览规格。
- `prototype/CameraPreviewFpsMonitor.kt`：从 `CaptureResult.SENSOR_TIMESTAMP` 统计实际帧率、P50 / P95 帧间隔与掉帧区间。
- `prototype/CameraPhotoPreviewSession.kt`：创建拍照状态下的预览 Session，可同时配置 JPEG / RAW 输出。
- `prototype/CameraSessionSupportProbe.kt`：使用 `CameraDevice.isSessionConfigurationSupported()` 检查设备是否接受指定输出 Surface 组合。

### 录像 / 保存
- `prototype/VideoEncoderCapabilities.kt`：查询 AVC 编码器能否处理指定尺寸和 FPS。
- `prototype/VideoRecorder.kt`：MediaCodec Surface 输入、H.264 编码、MediaMuxer MP4 封装；当前仅视频轨道，没有 AAC 音轨。
- `prototype/CameraVideoSession.kt`：创建 Preview + Encoder 两输出的 Camera2 录像 Session。
- `prototype/VideoRecordingController.kt`：协调录像启动、停止、EOS 排空、相机会话关闭和资源清理。
- `prototype/VideoMediaStorePublisher.kt`：将已经完成封装的 MP4 写入 `Movies/Hassle Kam`。
- `prototype/Camera2Diagnostics.kt`：在目标机读取镜头、AE FPS ranges、输出尺寸、帧间隔和编码器能力，生成可复制的文本报告。

## 3. 60 FPS 预览的接入方法

### 3.1 获取当前镜头的输出约束

必须使用当前打开的那颗镜头的 `CameraCharacteristics`，不要把主摄的能力套用到超广角或长焦。

```kotlin
val additionalOutputs = buildList {
    add(
        CameraFpsPolicy.AdditionalOutput(
            format = ImageFormat.JPEG,
            size = jpegSize,
            label = "JPEG"
        )
    )
    if (rawEnabled && rawSize != null) {
        add(
            CameraFpsPolicy.AdditionalOutput(
                format = ImageFormat.RAW_SENSOR,
                size = rawSize,
                label = "RAW_SENSOR"
            )
        )
    }
}

val previewPlan = CameraFpsPolicy.choose(
    characteristics = characteristics,
    targetAspectRatio = jpegSize.width.toFloat() / jpegSize.height,
    additionalOutputs = additionalOutputs
)
```

选择依据：
- `CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES` 中是否存在固定 `[60,60]` 或包含 60 的范围。
- SurfaceTexture 预览尺寸的 `getOutputMinFrameDuration()`。
- 同一 Session 中 JPEG / RAW 等输出流的最短帧间隔。
- 当前设备是否接受该输出组合。

Android 的多输出流最短帧间隔由各输出流中较慢的单流最短帧间隔决定；JPEG / RAW 输出还可能存在 stall duration。因此，不能只看 TextureView 的尺寸就宣称 Session 一定能达到 60 FPS。

### 3.2 创建拍照预览 Session

把已有 ImageReader 的 Surface 作为 `stillOutputSurfaces` 传入；预览 Surface 单独传入。

```kotlin
val photoSession = CameraPhotoPreviewSession(
    cameraDevice = cameraDevice,
    characteristics = characteristics,
    previewSurface = previewSurface,
    stillOutputSurfaces = listOf(jpegReader.surface) +
        listOfNotNull(rawReader?.surface),
    fpsRange = previewPlan.fpsRange,
    cameraHandler = cameraHandler,
    callbackExecutor = mainExecutor,
    physicalCameraId = physicalCameraId,
    configureRequest = { request ->
        request.set(CaptureRequest.SCALER_CROP_REGION, cropRegion)
    }
)

photoSession.start(object : CameraPhotoPreviewSession.Listener {
    override fun onConfigured(session: CameraCaptureSession) {
        // 在这里保存 session，继续使用原有的 JPEG / RAW 静态拍摄请求。
    }

    override fun onStats(stats: CameraPreviewFpsMonitor.Stats) {
        // 显示或记录 measuredFps、P50 / P95 和掉帧区间。
    }

    override fun onFrameFailure(reason: Int) {
        // 单帧失败作为统计，不应立即关闭相机。
    }

    override fun onError(message: String, cause: Throwable?) {
        // 整个 Session 配置或启动失败时再处理。
    }
})
```

`CameraFpsPolicy.applySessionFpsIfSupported()` 只会在 `CONTROL_AE_TARGET_FPS_RANGE` 出现在 `getAvailableSessionKeys()` 中时设置 Session 参数；无论 Session 参数是否可用，预览 repeating request 仍会在设备公开该 FPS range 时请求它。

### 3.3 输出组合验证

在实际创建 Session 前，可用：

```kotlin
val support = CameraSessionSupportProbe.check(
    cameraDevice = cameraDevice,
    characteristics = characteristics,
    surfaces = listOf(previewSurface, jpegReader.surface),
    fpsRange = previewPlan.fpsRange
)
```

若同时使用 RAW，则把 RAW Surface 也加入列表。该探测只判断设备是否接受当前流组合，不等于 60 FPS 实测，也不等于持续运行稳定性。

### 3.4 两种照片 Session 设计待实测

- **组合式**：预览、JPEG、RAW 一直配置在同一 Session。快门切换相对直接，但多流组合可能降低预览最高帧率。
- **分离式**：平时只运行预览优先 Session；快门到来时重建或切换到含 JPEG / RAW 的拍照 Session，拍完再恢复预览。它可能更容易维持拍照前的高帧率，但会产生快门瞬间的预览暂停和 Session 重建延迟。

哪一种更适合 iQOO Z9，必须用 Camera2Diagnostics 和真实帧时间戳测试后决定。

## 4. 独立录像接入方法

### 4.1 模式切换前置条件

开始录像前：
1. 锁定当前镜头，不允许录像中切镜头。
2. 停止普通拍照 Session。
3. 等待 `CameraPhotoPreviewSession.close(onClosed)` 回调，确保旧 Session 完成关闭。
4. 创建 `VideoRecordingController`。

### 4.2 创建录像控制器

```kotlin
val videoController = VideoRecordingController(
    cameraDevice = cameraDevice,
    characteristics = characteristics,
    previewSurface = previewSurface,
    cameraHandler = cameraHandler,
    callbackExecutor = mainExecutor,
    fpsRange = recordingFpsRange,
    width = 1920,
    height = 1080,
    fps = 60,
    bitRate = 20_000_000,
    orientationHint = rotation,
    physicalCameraId = physicalCameraId
)

videoController.start(tempMp4File, object : VideoRecordingController.Listener {
    override fun onStateChanged(state: VideoRecordingController.State) {
        // 更新录像按钮与计时器状态。
    }

    override fun onStats(stats: CameraPreviewFpsMonitor.Stats) {
        // 录像期间记录相机真实帧率。
    }

    override fun onFrameFailure(reason: Int) {
        // 记录单帧丢失，不立即中断整段视频。
    }

    override fun onSaved(file: File) {
        val uri = VideoMediaStorePublisher.publish(context, file)
        file.delete()
        // 将 uri 加入最近媒体缩略图。
    }

    override fun onError(message: String, cause: Throwable?) {
        // 显示错误并恢复普通拍照 Session。
    }
})
```

注意：编码器能力必须先经 `VideoEncoderCapabilities.findAvcEncoders()` 验证；Camera2 Session 再由 `CameraVideoSession` 配置 Preview + Encoder Surface 双输出。编码器支持 1080p60 不代表相机也能持续提供 1080p60。

### 4.3 停止录像的精确顺序

`VideoRecordingController.stop()` 内部协调：
1. Camera2 停止 repeating request。
2. 等待重复请求序列完成 / 中止回调。
3. VideoRecorder 向 MediaCodec 输入 Surface 发送 EOS。
4. 持续 drain 输出缓冲区直到输出 EOS。
5. 停止并释放 MediaMuxer / MediaCodec。
6. 关闭录像 CameraCaptureSession。
7. 只在封装和相机会话关闭完成后触发 `onSaved(file)`。

之后由应用重新创建照片预览 Session。不要在 UI 主线程执行编码排空，也不要在相机仍向编码器 Surface 送帧时释放它。

## 5. 当前录像原型边界

- 当前版本是 H.264 / MP4 无音轨录像。
- 暂未加入 AAC、AudioRecord、麦克风权限、暂停 / 继续。
- 暂不支持录像中拍照、录像中切镜头和实时 LUT。
- 首期先验证 1080p30 / 1080p60；4K30 后续验证。
- 首版使用独立录像 Session，JPEG / RAW ImageReader 不加入录像 Session。
- 录像期间禁止静态拍照；停止后恢复原照片流程。

## 6. 照片质量保护

- JPEG quality 100 仍是有损 JPEG。
- DNG / RAW 保留传感器数据；DNG 可以采用无损压缩，但这仍然是无损保存。
- 保留 DNG 原片，不让 LUT、裁切、相框、HQ 或夜景处理结果覆盖它。
- 推荐 RAW DNG + JPEG 双存储；在用户选择无损原片时，不能只保存 JPEG。

## 7. 验证要求

| 项目 | 验收重点 |
|---|---|
| AE FPS range | 目标镜头有无固定 [60,60]；没有则明确标注仅请求上限 60 |
| 预览尺寸 | 最短帧间隔与画幅比例 |
| 多输出 Photo Session | Preview + JPEG + RAW 是否可配置、真实帧率是否达标 |
| Preview + Encoder | 录像双输出是否可创建、帧率是否稳定 |
| 帧率测量 | SENSOR_TIMESTAMP 平均 FPS、P50 / P95、掉帧 |
| 编码器 | AVC size/rate 能力与硬件加速情况 |
| MP4 | 可播放、时长和帧数合理、停止后文件完整 |
| 相机生命周期 | 多次开始 / 停止 / 返回拍照，无黑屏、死锁、资源泄漏 |
| 温控 | 连续 10 分钟以上记录 FPS 与温度变化 |
| RAW | DNG 可保存、原片完整，与视频管线互不覆盖 |

## 8. 编译 / 真机状态

当前研究仓库保存的是独立 Kotlin 原型，没有与用户 6.2 APK 完全对应的完整 Android Studio 工程。独立原型已通过 GitHub Actions 的 Android Library Kotlin 编译任务：

- 工作流：`Kotlin Prototype Compile Check`
- 任务：`:prototype-compile:compileDebugKotlin`
- Run：`50607925369`
- 编译提交：`ea2b2540866c88ec594a1419ec34eba01ef6cb0`
- 日志结果：`BUILD SUCCESSFUL in 31s`

该任务只编译 `prototype/` 下的 Kotlin 源码，没有执行 APK / AAB 打包。

尚未完成 Android Lint、原应用集成、安装或 iQOO Z9 真机测试。后续仍需取得可合法修改且与目标 APK 对应的工程基线，再做完整构建和回归。此处不把“代码写入 GitHub”描述成“已经在原 App 运行”。
