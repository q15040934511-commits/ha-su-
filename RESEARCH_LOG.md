# Hassle Kam 改造研究日志

## 项目工作约定

- 本仓库 `ha-su-` 是私人研究日志，不以对外展示为目标。
- 仓库标题、文件名可使用英文；面向人的文档正文统一使用中文。
- 每次研究必须记录：观察到的事实、推断、未验证事项、下一步实验、代码变更和已知风险。
- 不把计划写成已实现，不把理论硬件能力写成真机测试结果。
- 每次跨对话继续工作，先读取本日志和技术方案，避免丢失设计决策。

## 当前产品愿景

把 Hassle Kam 从单一摄影应用，渐进式扩展为照片优先、同时具备高流畅预览和独立录像能力的相机应用。

最高优先级：
1. 拍照前持续取景尽可能达到真实 60 FPS。
2. 新增稳定的独立视频录制，首期目标 1080p30 / 1080p60。
3. 照片保留 RAW 原始数据，避免有损压缩；建议 RAW DNG + JPEG 双存储。
4. 现有照片体验、滤镜、HQ、夜景、Live Art、RAW 工作流不得被录像改造破坏。

## 关键设计决策

### 预览

- 60 FPS 是目标，不是对所有镜头、光照和热状态的绝对保证。
- 区分屏幕刷新率、传感器输出帧率、预览呈现帧率和编码帧率。
- 固定 [60,60] AE FPS range 才是最明确的 60 FPS 请求；[30,60] 只是允许范围，并不保证固定 60。
- 预览尺寸必须同时考虑 SurfaceTexture 输出尺寸和 `getOutputMinFrameDuration`。
- 必须通过 CaptureResult SENSOR_TIMESTAMP 实测帧间隔。
- 暗光、热降频、物理镜头切换和多 Surface 会话可能导致帧率下降。

### 录像

- 不把 Live Art 改名为录像；它是短动态照片的工作流。
- 新建独立 VideoRecorder / VideoSession。
- 使用 MediaCodec input Surface + MediaMuxer，不采用逐帧 Bitmap 编码。
- 录像与照片采用独立状态机；相机设备可共享，但 Session 需要由协调层管理。
- 首版先做无音轨 AVC / MP4，音轨单独增加 AAC + RECORD_AUDIO 权限。
- 先验证 Preview + Encoder 双输出，再验证与 JPEG / RAW 的组合。

### 照片

- JPEG quality=100 仍然是有损压缩。
- DNG / RAW 保留传感器样本；无损压缩仍属于无损。
- Android DngCreator 没有强制完全不压缩的公开通用开关。
- RAW DNG + JPEG 是当前最实用的默认提案。
- HQ、夜景和多帧处理结果另存，绝不覆盖 RAW 原片。

## 当前代码原型

- `prototype/CameraFpsPolicy.kt`
- `prototype/VideoRecorder.kt`

两者是独立 Kotlin 原型，尚未整合进完整 Android 工程，尚未声称通过 Gradle 编译或真机测试。集成前要先解决上游源码使用许可问题。

## 下一轮必须做的事

1. 确认 APK 与上游源码快照是否为同一版本，比较包名、版本号、代码结构与关键类逻辑。
2. 获取可合法修改的完整工程来源或明确授权。
3. 把 CameraFpsPolicy 接入 LensRepository，并将帧率请求加入 CameraController 的 Session 参数与 repeating request。
4. 新增 SENSOR_TIMESTAMP 统计与设备诊断导出。
5. 将 VideoRecorder 接入独立 CameraCaptureSession，并处理相机与编码器生命周期。
6. 编译、静态检查、真机测试；记录每个镜头、光照、录像分辨率、帧率和温控结果。


## 2026-12-20：源码复核与第一批代码原型

### 新增仓库入口与文件
- `README.md`：研究仓库导航与跨对话续接规则。
- `prototype/CameraFpsPolicy.kt`：按 FPS ranges、SurfaceTexture 尺寸和最短帧间隔选择预览计划。
- `prototype/VideoEncoderCapabilities.kt`：查询设备 AVC 编码器是否支持指定尺寸 / FPS。
- `prototype/VideoRecorder.kt`：Surface 输入的 H.264 / MP4 录像原型。
- `docs/CODE_REVIEW_AND_INTEGRATION.md`：源码路径核查。
- `docs/CAMERA_CONTROLLER_PATCH_GUIDE.md`：预览与录像的集成补丁指南。
- `docs/RESEARCH_CORRECTIONS.md`：区分 APK 6.2 与上游源码快照的证据边界。

### 本轮交叉检验
- 核对上游 `CameraController.createSession()`：现有会话含 Preview + JPEG，RAW 开启时增加 RAW Surface。
- 核对 `CameraController.startPreview()`：使用 `TEMPLATE_PREVIEW` 和 repeating request；当前上游快照没有设置 AE FPS range。
- 核对 `LensRepository.previewSize()`：按画幅比例、尺寸上限和像素面积选尺寸，没有按最短帧间隔筛选。
- 核对 `MainActivity.maybeOpen()`：预览尺寸由 LensRepository 提供，再交给 CameraController。
- 核对 `MainActivity.takePhoto()`：拍照流程仍独立调用 capture，录像应新增状态与会话管理，不要复用 shooting / pending。
- 对照 Android 官方文档：AE FPS range 不能单独保证 60 FPS；实际帧率受会话内最慢输出流的最短帧间隔限制；建议在 SessionConfiguration 创建前设置 session parameters。
- 对照 MediaCodec / MediaMuxer 文档：编码器 Surface 可接收相机输出，EOS 后必须 drain 完成，再结束 muxer。

### 代码修订记录
- VideoRecorder：确保 Surface、MediaMuxer 或 encoder 准备失败时清理已创建资源。
- VideoRecorder：停止时只向 encoder 发送一次 EOS。
- VideoRecorder：编码线程失败时先释放资源，再向调用方报告错误。
- VideoEncoderCapabilities：单独验证 AVC 编码器的尺寸 / 帧率组合，不把编码器能力等同于 Camera2 能力。

### 尚未完成 / 不能夸大的事项
- 本仓库目前仍不是完整 Android 工程。
- 上游 README 的版本标记与用户提供的 APK 版本不同，未证明源码与 APK 一一对应。
- 上游仓库没有发现 LICENSE 文件；未取得明确授权前，不复制上游完整源文件。
- 当前代码原型没有完成 Gradle 编译、Lint、设备安装或真机测试。
- Camera2 预览 60 FPS 与录像多 Surface 组合必须在 iQOO Z9 实测；理论参数不等于硬件保证。
