# Hassle Kam Camera

这是一个原生 Android Camera2 相机应用源码工程。应用使用 Kotlin 和 Android SDK，核心能力包括照片/录像模式管理、JPEG/RAW-DNG 照片、H.264 + AAC 视频录制。

## 当前应用结构

- app/：真正的 Android Application 模块，含 Manifest、权限声明、原生 Activity、TextureView 预览与拍照/录像入口。
- prototype/：Camera2 生命周期、照片质量、JPEG/DNG 媒体库发布、AAC/H.264 编码和 MP4 封装的共享 Kotlin 实现。
- prototype-compile/：独立原型编译与 JVM 单元测试模块，方便在应用接入前先验证核心代码。
- docs/CODE_AUDIT.md：前几阶段的代码冲突、修复记录与当前边界。

## 核心能力

- 原生 Android 相机预览，选择 Camera2 公开的后置镜头并可切换镜头。
- JPEG 和 RAW_SENSOR/DNG 格式选择；在镜头支持时选择最大公开输出尺寸，JPEG quality 设为 100。
- 照片方向元数据、异步写文件、ImageReader/Image 生命周期管理。
- 1080p60 H.264 + 48kHz AAC-LC 录像源码，两个编码轨道写入同一个 MP4 muxer。
- 麦克风运行时权限检查；用户拒绝麦克风权限时不启动录像。
- 照片/录像 Session 切换、后台关闭与恢复、错误清理和临时文件所有权保护。
- JPEG/DNG 照片发布到系统 Pictures/Hassle Kam 相册；MP4 发布到 Movies/Hassle Kam。

## AAC 与音画时间线

AAC PTS 由 48kHz PCM 帧数生成；首批 PCM 和 Camera2 第一帧分别采集真实时钟锚点，再映射到同一个 MP4 时间原点。REALTIME 相机源匹配 BOOTTIME；UNKNOWN 相机源匹配 MONOTONIC。Android 13 及以上根据相机时间戳源选择 SENSOR 或 MONOTONIC 输出基准；Android 10–12 对 REALTIME 相机时间戳执行 BOOTTIME 到 MONOTONIC 的偏移换算。麦克风在 Camera2 repeating request 前启动，停止时先结束 AAC 输入，再结束视频编码并封装 MP4。

这是源码层的时钟对齐实现，不等同于已经在 iQOO Z9 上实测通过音画同步。设备输入延迟、编码器时间戳行为和长时间时钟漂移仍需要最终设备验收。

## 自动构建

GitHub Actions 当前执行：

gradle :prototype-compile:compileDebugKotlin :app:compileDebugKotlin --no-daemon

gradle :prototype-compile:testDebugUnitTest --no-daemon

gradle :prototype-compile:lintDebug :app:lintDebug --no-daemon

gradle :app:assembleDebug --no-daemon

最后一项会在 CI 环境构建 Debug APK 用于验证应用工程可以打包；工作流目前不上传 APK Artifact，也不生成 Release。

## 当前测试边界

- 12 项 JVM 单元测试覆盖照片方向、预览时间戳统计、AAC PCM 时间戳换算、轨道共同原点和 REALTIME/ MONOTONIC 时钟转换。
- CI 可以验证 Kotlin 编译、Lint 和 Debug APK 组装。
- CI 不会验证手机摄像头真实画面、真实录音效果、MP4 播放兼容性或实际音画偏差。
- 目标设备验收统一放在源码阶段完成之后；不把 30 秒、2 分钟或 10 分钟帧率跑分作为当前代码开发的前置条件。

## 开发记录

- [代码冲突审计](docs/CODE_AUDIT.md)
- [技术检查记录](RESEARCH_LOG.md)
- [相机升级路线](docs/UPGRADE_ROADMAP.md)
