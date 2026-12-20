# 代码集成补丁指南：60 FPS 预览与独立录像

## 重要版本说明

本指南根据上游 `XPAN-MODE.` 当前可读源码快照编写。上游 README 的示例版本为 5.1；用户此前提供的 APK 被称为 6.2。两者尚未证明为同一版本。因此下面的改动位置是对该源码快照的精确建议，不能直接宣称已经适配 6.2 APK。

## A. 60 FPS 预览接入点

### A1. LensRepository.previewSize()

当前源码按宽高上限、画幅比例和面积选择预览尺寸，没有查询该尺寸的最短帧间隔。

建议将选择结果从单一 `Size` 扩展为：

```kotlin
data class PreviewPlan(
    val size: Size,
    val fpsRange: Range<Int>?,
    val maxFpsByDuration: Double?,
    val exact60: Boolean
)
```

调用新原型：

```kotlin
val plan = CameraFpsPolicy.choose(
    characteristics = chars[lens.id]!!,
    targetAspectRatio = lens.jpegSize.width.toFloat() / lens.jpegSize.height
)
```

不要只用预览宽高筛选。必须同时核对：
- `CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES`
- `getOutputMinFrameDuration(SurfaceTexture::class.java, size)`
- 当前镜头对应的 CameraCharacteristics

### A2. CameraController.createSession()

当前代码在创建 `SessionConfiguration` 后直接调用 `d.createCaptureSession(cfg)`。在该源码目标 API（minSdk 29）下，应在创建会话前设置 session parameters：

```kotlin
val fps = previewPlan.fpsRange
if (fps != null) {
    val sessionParams = d.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
        set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, fps)
    }.build()
    cfg.setSessionParameters(sessionParams)
}
d.createCaptureSession(cfg)
```

需要把 `previewPlan` 从打开相机的调用链传入 CameraController。不能在没有可用范围时硬编码 `Range(60, 60)`。

### A3. CameraController.startPreview()

在 repeating request 中再次设置同一 FPS 范围：

```kotlin
previewPlan.fpsRange?.let {
    b.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, it)
}
```

这样 session 配置与 repeating request 的目标保持一致。若没有精确 `[60,60]`，界面应显示“设备允许范围”或自动模式，不能显示“已锁定 60”。

### A4. 真实帧率统计

不要用 View.invalidate 次数或屏幕刷新率作为相机 FPS。给 `setRepeatingRequest` 加 CaptureCallback，在相机回调线程读取：

```kotlin
val timestampNs = result.get(CaptureResult.SENSOR_TIMESTAMP)
```

保存最近约 120 个相邻时间戳差值，按 1 秒滑动窗口计算：
- 平均 FPS = (帧数 - 1) / (最后时间戳 - 最初时间戳)
- P50 / P95 帧间隔
- 超过 1.5 倍目标帧间隔的掉帧次数

统计只在相机 HandlerThread 中执行轻量计算；不要每帧更新 UI。每 500ms 或 1s 将汇总值投递主线程。

## B. 独立录像会话

### B1. 首期不要同时做所有输出

现有拍照会话输出：
- Preview Surface
- JPEG ImageReader Surface
- 可选 RAW_SENSOR ImageReader Surface

录像首个可运行版本建议独立创建：
- Preview Surface
- VideoRecorder.inputSurface()

先证明双 Surface 录像稳定。随后再单独测试加上 JPEG / RAW 的多输出会话。不同手机的 Camera HAL 对多输出组合有限制。

### B2. 录像会话请求

录像期间 repeating request 应同时 target 两个 Surface：

```kotlin
val request = device.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply {
    addTarget(previewSurface)
    addTarget(videoRecorder.inputSurface())
    fpsRange?.let {
        set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, it)
    }
    set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
    set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON)
}.build()

session.setRepeatingRequest(request, recordCaptureCallback, cameraHandler)
```

Session 创建时也要包含相同两个输出，并在支持时设置 FPS session parameters。编码器能力必须先通过 `MediaCodecList` / `VideoCapabilities.areSizeAndRateSupported(width, height, fps)` 查询。

### B3. 录像停止顺序

1. 停止 CameraCaptureSession 的 repeating request。
2. 确认不再向 encoder Surface 提交新帧。
3. 调用 `VideoRecorder.stop()`，让编码器收到 EOS。
4. 持续 drain 输出，直到 `BUFFER_FLAG_END_OF_STREAM`。
5. 停止并释放 MediaMuxer / MediaCodec。
6. 验证 MP4 存在、大小非零、可由 MediaExtractor 读取。
7. 关闭录像 Session，恢复普通拍照 Session。

不要在 UI 主线程执行长时间 join / drain；录像停止应由后台相机线程或专用工作线程协调，UI 只显示状态。

## C. 照片与录像的互斥策略

第一版明确采用：
- 录像期间不允许切换镜头。
- 录像期间暂不允许拍照。
- 录像期间不启用 RAW 多帧 / HQ / 夜景流程。
- 停止录像后恢复原有拍照 Session。
- 后续再测录像中拍照与多输出组合。

这是为了先确保可靠性，不是永久限制。

## D. 原片保存策略

- 当前代码的 JPEG 质量 100 仍是有损 JPEG。
- RAW Sensor + DngCreator 保存 DNG，作为原始数据档案。
- DNG 可采用无损压缩；“无损”不等于“文件完全不压缩”。
- 继续保留 JPEG 作为快速浏览副本。
- 照片处理、裁切、滤镜、相框与 HQ 结果不得覆盖 DNG 原片。

## E. 交叉检验与未完成项

本指南已与源码中的以下调用链核对：
- `LensRepository.previewSize()`
- `CameraController.createSession()`
- `CameraController.startPreview()`
- `MainActivity.maybeOpen()`
- `MainActivity.takePhoto()`

仍未完成：
- 合并进可合法修改的完整工程。
- Gradle 编译与 lint。
- 目标设备 Camera2 capability dump。
- 真机 60 FPS 实测。
- 1080p60 MP4 播放、帧数与时间戳验证。
- 录像与 RAW/JPEG 多输出组合测试。

因此当前状态为“源码级改造方案 + 独立 Kotlin 原型”，不是已经集成完成的应用版本。
