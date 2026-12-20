# Hassle Kam 改造研究日志

这是私人研究仓库，用来持续保存 Hassle Kam 相机应用的分析、设计决策、独立改造代码、交叉检查、测试记录和跨对话续接信息。

## 研究目标

- 拍照前的 Camera2 实时取景优先达到真实 60 FPS。
- 新增独立视频录像模式，第一阶段实现 1080p30 / 1080p60 的可验证管线。
- 视频使用硬件编码压缩并封装 MP4，后续接入 AAC 音轨。
- 照片保留 RAW / DNG 原始数据，避免有损压缩；推荐 RAW + JPEG 双存储。
- 不破坏原有 JPEG、RAW、HQ、夜景、滤镜、Live Art 等拍照能力。

## 关键边界

“上游代码”指原相机作者公开的项目仓库，不代表用户手中的 6.2 APK 有完整、逐版本对应的公开源码。当前公开代码快照与 6.2 APK 的对应关系未证实，且未发现明确的 LICENSE 文件。

本仓库中的改造模块由本研究独立编写，依据 Android 官方 Camera2 / MediaCodec / MediaMuxer / MediaStore API 和对目标应用行为的分析；不把上游完整源码复制进来。

当前仓库是研究代码区，不是完整 Android Studio 工程。代码尚未完成 Gradle 编译或目标机真机测试，不能称为可直接安装的成品。

## 文件导航

### 研究文档
- [持续研究日志](RESEARCH_LOG.md)
- [相机改造总方案](docs/CAMERA_UPGRADE_PLAN.md)
- [源码审查与集成记录](docs/CODE_REVIEW_AND_INTEGRATION.md)
- [Camera2 集成补丁指南](docs/CAMERA_CONTROLLER_PATCH_GUIDE.md)
- [研究结论校正与证据边界](docs/RESEARCH_CORRECTIONS.md)
- [源码边界与独立实现说明](docs/SOURCE_BOUNDARY_AND_IMPLEMENTATION.md)

### Kotlin 改造原型
- [CameraFpsPolicy.kt](prototype/CameraFpsPolicy.kt)：结合 FPS ranges 与同一 Session 的所有输出流时长选择预览规格。
- [CameraPreviewFpsMonitor.kt](prototype/CameraPreviewFpsMonitor.kt)：从 SENSOR_TIMESTAMP 测量真实相机帧率。
- [CameraPhotoPreviewSession.kt](prototype/CameraPhotoPreviewSession.kt)：拍照状态下的预览 Session，可同时配置 JPEG / RAW 输出。
- [CameraVideoSession.kt](prototype/CameraVideoSession.kt)：预览 Surface + 编码器 Surface 的 Camera2 录像 Session。
- [VideoEncoderCapabilities.kt](prototype/VideoEncoderCapabilities.kt)：查询 AVC 编码器尺寸 / 帧率能力。
- [VideoRecorder.kt](prototype/VideoRecorder.kt)：MediaCodec Surface 输入、H.264 编码和 MP4 封装（当前无音轨）。
- [VideoRecordingController.kt](prototype/VideoRecordingController.kt)：协调录像启动、停止、EOS 排空和资源释放。
- [VideoMediaStorePublisher.kt](prototype/VideoMediaStorePublisher.kt)：将已经完成的 MP4 发布到 Movies/Hassle Kam。
- [Camera2Diagnostics.kt](prototype/Camera2Diagnostics.kt)：在目标手机生成 Camera2 / 编码器能力报告。

## 当前状态

已完成：核心 Kotlin 模块原型、主要生命周期和资源释放逻辑、Camera2 诊断报告、MediaStore MP4 保存模块、集成说明与研究日志。

未完成：把模块集成进用户持有的 6.2 精确版本工程、编译 / Lint、目标手机能力报告、真机 60 FPS 测量、实际录像播放验证、AAC 音轨、实时 LUT 和多输出组合测试。

## 跨对话续接规则

开始新对话时，先读取本 README、RESEARCH_LOG.md、docs/SOURCE_BOUNDARY_AND_IMPLEMENTATION.md 和 docs/RESEARCH_CORRECTIONS.md。后续每次发现、设计取舍、失败原因、代码修正、未完成事项都追加到研究日志，不要只留下最终结论。
