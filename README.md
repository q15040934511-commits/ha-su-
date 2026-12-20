# Hassle Kam Camera Upgrade

本仓库维护相机底层改造原型，重点是 Camera2 生命周期、全质量照片输出、视频编码与后续应用接入。

## 开发目标

1. 以 iQOO Z9 的 60 FPS 录像能力作为当前视频开发目标，录像控制器默认目标为 1080p60。
2. 先完成可复用的相机设备管理、照片/录像模式切换、异常收尾与资源释放。
3. 照片优先使用相机公开支持的最大 JPEG 输出；需要时使用 RAW_SENSOR 并保存为 DNG，不做有损二次转码。
4. 视频保持独立的 H.264 / MP4 编码链路，后续再完善音频、码率档位和实际应用接入。

## 当前源码模块

- `CameraLifecycleCoordinator.kt`：统一打开/关闭 CameraDevice，处理断开、错误、意外关闭，并协调照片/录像模式切换；提供宿主页面停止/恢复接口。
- `CameraPhotoQualityPolicy.kt`：选择最大可用 JPEG/RAW 输出尺寸，设置 JPEG quality 100，并启用相机公开支持的高质量处理模式。
- `CameraPhotoCapturePipeline.kt`：通过 ImageReader 采集并保存 JPEG 或 RAW_SENSOR DNG；处理照片方向、异步写入和 ImageReader 延迟关闭。
- `CameraPhotoPreviewSession.kt`：照片模式预览会话。
- `CameraVideoSession.kt`：预览与编码器双 Surface 录像会话。
- `CameraFpsPolicy.kt`：预览尺寸与 AE FPS 范围策略，默认目标 60 FPS。
- `CameraPreviewFpsMonitor.kt`：从 Camera2 传感器时间戳计算实际帧间隔，属于监测工具，不会自行优化掉帧。
- `CameraSessionSupportProbe.kt`：Camera2 输出组合支持性检查。
- `Camera2Diagnostics.kt`：设备相机与编码器能力报告。
- `VideoEncoderCapabilities.kt`：AVC 编码器能力查询。
- `VideoRecorder.kt`：H.264 编码与 MP4 封装。
- `VideoRecordingController.kt`：录像状态、正常停止、取消与资源回收。
- `VideoMediaStorePublisher.kt`：MP4 保存到系统媒体库。

## 当前代码完成情况

- 相机设备打开、关闭、断开/错误回调、过期回调代次保护。
- 照片/录像 Session 串行切换；宿主停止后关闭相机，恢复时可等待旧设备完全关闭再重新打开。
- JPEG 最大公开尺寸输出、quality 100、可用的高质量相机处理模式。
- RAW_SENSOR 最大公开尺寸输出、DNG 保存与方向元数据。
- JPEG 图像缓冲及时释放；RAW/DNG 写入完成前延迟关闭 ImageReader。
- 照片与录像输出文件使用原子占位；仅清理本次流程创建的文件，避免误删已有文件。
- Session 关闭幂等化、重复关闭回调、录像取消和编码器 Surface 顺序释放。
- JVM 单元测试覆盖帧率统计与照片方向转换。

## 自动检查与限制

- GitHub Actions 第 21 次运行（提交 `9a62820b4f02673b4c21e43000fbb0f27abb60b3`）：Kotlin 编译、JVM 单元测试和 Android Lint 全部通过。
- 之后新增的 ImageReader 延迟关闭、宿主恢复时序修复仍在最新 CI 中复核；以 Actions 最新结果为准。
- 当前录像仍是无音轨 H.264 / MP4 原型，AAC 音频和音画同步尚未实现。
- 本仓库是独立 Android Library 原型工程，没有完整相机应用的 `app` 模块、界面和安装入口，因此当前 CI 不会生成可安装 APK。
- 真机能力和完整用户流程验收统一放在源码阶段结束之后；不在当前阶段反复安排长时间帧率跑分。

## 编译与测试

GitHub Actions 执行：

`gradle :prototype-compile:compileDebugKotlin --no-daemon`

`gradle :prototype-compile:testDebugUnitTest --no-daemon`

`gradle :prototype-compile:lintDebug --no-daemon`

这些任务验证源码编译、纯 JVM 单元测试和 Android 静态检查，不会打包 APK。

## 开发路线

详细任务见 [开发路线](docs/UPGRADE_ROADMAP.md)。
