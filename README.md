# Hassle Kam Camera

这是一个基于原版 Hassle Kam 6.2 中文 APK 的相机工程与扩展实验仓库。当前录像扩展通过 Kotlin/Camera2 模块和少量 Smali 钩子接入原版应用，尽量保留原版 CameraLayout、CameraController、拍照流程和资源。

## 当前应用与工程结构

- 原版应用：Hassle Kam 6.2 中文版，采用自定义 Android ViewGroup + TextureView 相机界面。
- `video-patch/`：将新功能接入原版 APK 的运行时桥接层；通过验证过的字段反射读取原版相机对象，构建扩展入口。
- `prototype/`：Camera2 Session、H.264/AAC 编码、MP4 mux、照片质量策略、帧率策略和生命周期实现。
- `prototype-compile/`：独立 Kotlin 编译和 JVM 单元测试模块。
- `app/`：单独的最小 Android App 验证工程；它不是原版 Hassle Kam 完整 UI 的替代。
- `docs/`：需求、源码审计、录像控制矩阵、主题设计和跨对话交接文档。

## 最重要的项目文档

1. [完整项目目标与原始需求](docs/PROJECT_MASTER_BRIEF.md)
2. [录像控制链审计与功能联动矩阵](docs/VIDEO_RECORDING_CONTROL_AUDIT.md)
3. [毛玻璃主题与 UI 设计规范](docs/THEME_AND_GLASS_DESIGN_SPEC.md)
4. [三轮交叉审查记录](docs/THREE_PASS_CROSS_REVIEW.md)
5. [新对话接手说明](docs/SESSION_HANDOFF.md)
6. [代码冲突审计](docs/CODE_AUDIT.md)
7. [技术检查记录](RESEARCH_LOG.md)
8. [升级路线](docs/UPGRADE_ROADMAP.md)

## 当前 P0：录像控制链

用户已在手机上实测最新录像测试包，并反馈：录像时变焦和曝光不能调节、录像帧率达不到 60fps，闪光灯在录像时表现不稳定。用户确认“显影瞬间捕捉”成功，必须保留。

代码审计已经确认原版 CameraController 的 zoom、EV、CamParams（手动对焦/快门/ISO/WB）、AF/AE 测光区域和 Flash 状态仍经原版 `updatePreview()` 发送到照片 Session；录像开始后该 Session 被关闭。新建的 `CameraVideoSession` 又没有复制原控制状态，因此用户界面仍可操作，但正在录制的 request 没有收到变化。

下一步是统一相机控制状态或安全桥接原控制器的 `applyCommon()` / `applyZoom()`，并通过原控制器 `updatePreview()` 钩子通知录像 Session。闪光灯必须把照片单次闪光与录像 Torch 分离。60fps 必须同时通过 Camera2 多输出流能力、严格固定 FPS 范围、实际传感器时间戳和 MP4 编码样本测量。

**本轮仅完成文档审计和交接写入，尚未提交录像源代码修复，也尚未触发新 APK 构建。**

## 既有音频/视频管线

- H.264 Surface 输入编码和 AAC-LC 音频编码共用一个 MediaMuxer。
- AAC 使用 48kHz PCM 时间换算；音频和 Camera2 首帧分别取得时钟锚点。
- Camera2 时间戳源按 REALTIME / MONOTONIC / SENSOR 路径处理。
- 正常停止、错误和取消流程有资源所有权与清理逻辑。
- 以上是源码实现与既有构建/单元测试覆盖，不等于目标手机音画同步、60fps、闪光灯与控制联动已通过真机验收。

## 第二任务：毛玻璃主题

主题目标是三种已有主题（黑色繁复、白色繁复、极简黑色）以及一个新增无框主题。所有原按钮位置、图标和功能必须保留；主题切换入口应放入设置；设置面板不再使用橙色主强调色。毛玻璃必须优先采用用户自己的 Adaptive-Frosted-Glass 研究仓库方法，先验证 TextureView 背景输入，再设计漫射、色调、环境适应、稳定微纹理、边缘处理和可中断弹性动画。

## 自动构建与验收边界

原版 APK 补丁由 `.github/workflows/build-hasslekam-62-video.yml` 构建。独立 app 工程 CI 可编译 Kotlin、运行 JVM tests、执行 Android Lint 并组装 Debug APK；这些构建不能验证真实 Camera2 HAL、相机编码器的实际 FPS、EIS/Torch 物理行为、音画延迟和目标 UI 的玻璃表现。

任何结论必须注明证据等级：源码已核对、已修改、CI 已通过、目标设备已验证。不得把一类证据冒充另一类。

## 开发记录

- [录像控制审计](docs/VIDEO_RECORDING_CONTROL_AUDIT.md)
- [主题与玻璃设计规范](docs/THEME_AND_GLASS_DESIGN_SPEC.md)
- [三轮交叉审查](docs/THREE_PASS_CROSS_REVIEW.md)
- [跨对话交接](docs/SESSION_HANDOFF.md)
- [代码冲突审计](docs/CODE_AUDIT.md)
- [技术检查记录](RESEARCH_LOG.md)
- [升级路线](docs/UPGRADE_ROADMAP.md)

## Latest implementation status (2026-12-20)
- Branch: feature/hk62-video-profiles-60fps; latest source commit before this handoff is 10b0c5a0daf12a790d3f75bad139ddee7c3890c8, documentation/CI update 12ca97ea80aa04522c1f2473545b3d9bd1b72723.
- Three original APK build runs passed: 50644831644, 50645386365, 50645550278.
- APK Artifact 17373119579; SHA-256 329a6986106909108ba466b6e5541df04e9f54461caed911d8a9972bad652c45.
- Fixes include original camera control bridge, video Torch mapping, strict 60fps/4K30 range policy, preview/encoder duration checks and MP4 sample PTS statistics.
- Feature branch Kotlin/test/lint run 50646250156 and refreshed APK build run 50646250058 need a final status check.
- No target-device tests yet. Read docs/SESSION_HANDOFF.md before continuing.
## 成熟录像架构参考
- [录像架构案例对照研究](docs/VIDEO_ARCHITECTURE_CASE_STUDIES.md)：Google Camera Samples、Jetpack Camera App、Open Camera、FadCam、WebRTC 的具体源码做法与采用/不采用理由。
## Final verification and APK (2026-12-20)
- Kotlin/JVM tests + Android Lint + standalone app assemble: run 50646250156 success.
- Final original Hassle Kam 6.2 video APK: run 50646931941 success.
- Actions Artifact ID 17374312028; APK SHA-256 fee5321dea751ce627deccd86e29225a478763f1054509b2e184375885c5c684. Artifact ZIP digest is 2c0d7431451a121e6de9b7567000f360ef8e05f4c47a936a3d99090abeac14ab (different from APK SHA).
- The latest build notes distinguish fixed 1080p60 from bounded 4K30 ranges.
- User-device testing has not yet been performed. Use docs/SESSION_HANDOFF.md for the exact next steps.

## 本轮完整交接与审计

- [完整完成度与缺口审计](docs/COMPLETION_GAP_AUDIT.md)
- [录像控制链审计与最新状态矩阵](docs/VIDEO_RECORDING_CONTROL_AUDIT.md)
- [毛玻璃主题规范与库兼容性更新](docs/THEME_AND_GLASS_DESIGN_SPEC.md)
- [新对话接手说明](docs/SESSION_HANDOFF.md)



## LUT 精选与相机导入

- [星空、夜景、自然风光 LUT 下载清单](docs/LUT_CURATED_CATALOG.md)
- 原相机 LUT 面板仍使用原生的 `+添加 LUT` 导入流程；下载后选择单个 `.cube` 文件即可。

## 本地构建与验证

- [本地 Linux 环境、Kotlin 检查和 APK 构建条件](docs/LOCAL_BUILD_STATUS.md)
