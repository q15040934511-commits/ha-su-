# Hassle Kam Camera Upgrade

本仓库维护相机底层改造原型，重点是 Camera2 生命周期、全质量照片输出、视频编码与后续应用接入。

## 开发目标

1. 以 iQOO Z9 的 60 FPS 录像能力作为当前视频开发目标，源码默认录像目标为 1080p60；不把长时间帧率跑分列为当前开发前置条件。
2. 先完成可复用的相机设备管理、照片/录像模式切换、异常收尾与资源释放。
3. 照片优先使用相机公开支持的最大 JPEG 输出；需要时使用 RAW_SENSOR 并保存为 DNG，不做有损二次转码。
4. 视频保持独立的 H.264 / MP4 编码链路，后续再完善音频、码率档位和实际应用接入。

## 当前源码模块

- `CameraLifecycleCoordinator.kt`：统一打开/关闭 CameraDevice，处理断开、错误、意外关闭，并协调照片/录像模式切换。
- `CameraPhotoQualityPolicy.kt`：选择最大可用 JPEG/RAW 输出尺寸，设置 JPEG quality 100，并启用相机公开支持的高质量处理模式。
- `CameraPhotoCapturePipeline.kt`：通过 ImageReader 采集并保存 JPEG 或 RAW_SENSOR DNG，异步写文件并处理失败清理。
- `CameraPhotoPreviewSession.kt`：照片模式预览会话。
- `CameraVideoSession.kt`：预览与编码器双 Surface 录像会话。
- `CameraFpsPolicy.kt`：预览尺寸与 AE FPS 范围策略，默认目标 60 FPS。
- `CameraPreviewFpsMonitor.kt`：从 Camera2 传感器时间戳计算实际帧间隔。
- `CameraSessionSupportProbe.kt`：Camera2 输出组合支持性检查。
- `Camera2Diagnostics.kt`：设备相机与编码器能力报告。
- `VideoEncoderCapabilities.kt`：AVC 编码器能力查询。
- `VideoRecorder.kt`：H.264 编码与 MP4 封装。
- `VideoRecordingController.kt`：录像状态、正常停止与生命周期取消。
- `VideoMediaStorePublisher.kt`：MP4 保存到系统媒体库。

## 当前进度

- Camera2 生命周期协调器、照片 JPEG/RAW-DNG 管线已经写入仓库。
- 照片策略与 JPEG/RAW-DNG 管线对应的 GitHub Actions 编译和 Lint 已通过。
- 生命周期协调器早期版本的 Kotlin 编译已通过；Lint 曾报告 CAMERA 权限检查问题，已在后续提交加入显式权限检查，最新提交正在等待 CI 复核。
- 真机测试集中放在源码阶段完成之后，不在当前阶段安排 30 秒、2 分钟或 10 分钟帧率跑分。
- 录像链路目前仍是无音轨 H.264 / MP4 原型，AAC 与音画同步尚未实现。
- 本仓库是独立 Android Library 原型工程，当前没有完整相机应用的 `app` 模块、界面和安装入口，因此现阶段的 CI 不会生成可安装 APK。

## 自动检查

GitHub Actions 执行：

`gradle :prototype-compile:compileDebugKotlin --no-daemon`

以及：

`gradle :prototype-compile:lintDebug --no-daemon`

该工作流验证 Kotlin 编译和 Android Lint，不打包 APK，也不替代最终设备验收。

## 开发路线

详细任务见 [开发路线](docs/UPGRADE_ROADMAP.md)。
