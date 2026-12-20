# Hassle Kam Camera Upgrade

本仓库集中维护相机预览与录像能力的研究原型、自动编译检查和验证记录。

## 目标

1. 优先改善取景预览的连续性，目标是在设备与镜头支持的条件下稳定接近 60 FPS；实际帧率以 Camera2 时间戳测量为准，不把请求帧率当成实测结果。
2. 增加独立录像流程，优先完成稳定的 1080p30，再验证 1080p60；分辨率、帧率和码率根据设备能力选择。
3. 照片路径尽量保留相机输出质量，录像允许提供可配置的压缩编码。
4. 正确处理相机断开、应用切后台、录制异常和资源释放，避免 Surface、CameraCaptureSession 与 MediaCodec 生命周期冲突。

## 当前模块

- `CameraFpsPolicy.kt`：预览尺寸与 AE FPS 范围选择。
- `CameraPreviewFpsMonitor.kt`：根据 Camera2 传感器时间戳测量实际帧率。
- `CameraPhotoPreviewSession.kt`：照片模式预览会话。
- `CameraVideoSession.kt`：预览与编码器双 Surface 录像会话。
- `CameraSessionSupportProbe.kt`：Camera2 输出组合支持性检查。
- `Camera2Diagnostics.kt`：设备相机与编码器能力报告。
- `VideoEncoderCapabilities.kt`：AVC 编码器能力查询。
- `VideoRecorder.kt`：H.264 编码与 MP4 封装。
- `VideoRecordingController.kt`：录像状态与资源生命周期控制。
- `VideoMediaStorePublisher.kt`：MP4 保存到系统媒体库。

## 当前验证状态

- Kotlin 原型编译：通过。
- Android Lint：最近一次 GitHub Actions 检查通过。
- 自动化设备测试：尚未建立完整覆盖。
- iQOO Z9 各镜头真实预览帧率：尚未实测。
- 1080p30 / 1080p60 长时间录像、音画同步、温控和兼容性：尚未完成真机验证。
- 当前录像原型为无音轨 H.264 / MP4；AAC 音频录制尚未接入。
- 当前代码是可编译的独立原型，尚未完成目标相机应用的完整 UI 与业务流程接入。

## 编译

GitHub Actions 执行：

`gradle :prototype-compile:compileDebugKotlin --no-daemon`

以及：

`gradle :prototype-compile:lintDebug --no-daemon`

以上任务用于编译与静态检查，不打包 APK，也不替代真机测试。

## 下一阶段

详细任务见 [开发路线](docs/UPGRADE_ROADMAP.md)。