# Hassle Kam Camera Upgrade

相机改造代码与自动编译检查。

## 功能模块

- `CameraFpsPolicy.kt`：预览尺寸与 AE FPS 范围选择。
- `CameraPreviewFpsMonitor.kt`：根据 Camera2 传感器时间戳测量实际帧率。
- `CameraPhotoPreviewSession.kt`：照片模式预览会话。
- `CameraVideoSession.kt`：预览 + 编码器双 Surface 录像会话。
- `CameraSessionSupportProbe.kt`：Camera2 输出组合支持性检查。
- `Camera2Diagnostics.kt`：设备相机与编码器能力报告。
- `VideoEncoderCapabilities.kt`：AVC 编码器能力查询。
- `VideoRecorder.kt`：H.264 编码与 MP4 封装。
- `VideoRecordingController.kt`：录像状态与资源生命周期控制。
- `VideoMediaStorePublisher.kt`：MP4 保存到系统媒体库。

## 编译

GitHub Actions 执行：

`gradle :prototype-compile:compileDebugKotlin --no-daemon`

该任务只编译 Kotlin 原型，不打包 APK。

## 当前待验证

- Android Lint 与自动化测试。
- Camera2 真实预览帧率。
- iQOO Z9 的 1080p30 / 1080p60 录像稳定性。
- 视频播放、音轨、温控与不同镜头兼容性。
