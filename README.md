# Hassle Kam 改造研究日志

这是私人研究仓库，用来持续保存 Hassle Kam 相机应用的分析、设计决策、代码原型、测试记录和跨对话续接信息。

## 研究目标

- 拍照前的 Camera2 实时取景优先达到真实 60 FPS。
- 新增独立视频录像模式，首期研究 1080p30 / 1080p60。
- 视频使用硬件编码压缩并封装 MP4。
- 照片保留 RAW / DNG 原始数据，避免有损压缩；推荐 RAW + JPEG 双存储。
- 不破坏原有 JPEG、RAW、HQ、夜景、滤镜、Live Art 等拍照能力。

## 文件导航

- [持续研究日志](RESEARCH_LOG.md)
- [相机改造总方案](docs/CAMERA_UPGRADE_PLAN.md)
- [源码审查与集成记录](docs/CODE_REVIEW_AND_INTEGRATION.md)
- [Camera2 集成补丁指南](docs/CAMERA_CONTROLLER_PATCH_GUIDE.md)
- [研究结论校正与证据边界](docs/RESEARCH_CORRECTIONS.md)

### Kotlin 原型

- [CameraFpsPolicy.kt](prototype/CameraFpsPolicy.kt)：预览尺寸与 60 FPS 能力联合选择。
- [VideoEncoderCapabilities.kt](prototype/VideoEncoderCapabilities.kt)：查询 AVC 编码器支持的尺寸 / 帧率组合。
- [VideoRecorder.kt](prototype/VideoRecorder.kt)：MediaCodec Surface 输入与 MediaMuxer MP4 封装。

## 当前状态

当前仓库保存的是研究资料与独立 Kotlin 原型，不是完整 Android Studio 工程。原型尚未完成 Gradle 编译、Lint、Camera2 会话集成或目标手机真机测试。没有通过这些验证前，不将其标记为可安装或生产可用。

## 继续工作规则

开始新对话时，先读取本 README、RESEARCH_LOG.md 和 docs/RESEARCH_CORRECTIONS.md。后续所有新发现、代码审查、失败原因、替代方案和未完成事项都追加到研究日志中。
