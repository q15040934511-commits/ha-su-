# Hassle Kam 改造研究日志

## 当前状态（2026-12-20 更新）

- 独立 Kotlin 改造模块已通过 GitHub Actions 的 `:prototype-compile:compileDebugKotlin` 编译任务；最近一次通过运行是 `50607925369`，编译提交 `ea2b2540866c88ec594a1419ec34eba01ef6cb0`，日志显示 `BUILD SUCCESSFUL in 31s`。
- 该任务只编译 Android Library 中的 Kotlin 原型源码，不执行 APK / AAB 打包。
- 模块尚未集成进与用户 6.2 APK 对应的完整 Android 工程，且尚未经过 Android Lint、iQOO Z9 真机能力诊断、真实 60 FPS 测量或录像播放测试。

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

当前仓库包含以下独立 Kotlin 模块：
- `CameraFpsPolicy.kt`、`CameraPreviewFpsMonitor.kt`
- `CameraPhotoPreviewSession.kt`、`CameraVideoSession.kt`
- `CameraSessionSupportProbe.kt`、`Camera2Diagnostics.kt`
- `VideoEncoderCapabilities.kt`、`VideoRecorder.kt`
- `VideoRecordingController.kt`、`VideoMediaStorePublisher.kt`

这些模块已经通过独立 Android Library 编译任务；但尚未整合进与用户 6.2 APK 对应的完整 Android 工程，也没有真机测试。

## 下一轮必须做的事

1. 取得可合法修改、且与用户 6.2 APK 对应的完整工程或明确授权；不要把上游部分公开代码当成完整开源工程。
2. 在 iQOO Z9 上运行 `Camera2Diagnostics.createReport()`，导出所有后置镜头的 AE FPS ranges、输出尺寸、最短帧间隔和编码器能力。
3. 运行 `CameraSessionSupportProbe`，逐一检查 Preview + JPEG、Preview + JPEG + RAW、Preview + Encoder 的会话组合。
4. 把 `CameraPreviewFpsMonitor` 接入真实预览回调，测量每颗镜头在明亮 / 室内 / 暗光和持续运行时的实际帧率。
5. 在目标机完成 1080p30 / 1080p60 无声录像的播放、时长、帧数、掉帧和温控验证。
6. 通过上述实验决定采用组合式照片 Session，还是预览优先 + 快门时切换 still Session。
7. 后续加入 AAC 音轨、实时 LUT、防抖与录像中拍照时，分别建立独立实验，不与首期稳定性混在一起。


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

### 第一阶段的历史待办（已被后续进展部分取代）
- 当时尚未建立独立 Android 编译壳；后续已新增 `prototype-compile/` 和 GitHub Actions 工作流，并通过 Kotlin 编译。
- 上游 README 的版本标记与用户提供的 APK 版本不同，未证明源码与 APK 一一对应。
- 上游仓库没有发现 LICENSE 文件；未取得明确授权前，不复制上游完整源文件。
- Android Lint、设备安装和真机测试仍未完成。
- Camera2 预览 60 FPS 与录像多 Surface 组合必须在 iQOO Z9 实测；理论参数不等于硬件保证。


## 2026-12-20：独立会话实现、录像生命周期修正与 Kotlin 编译验收

### 这轮完成的独立代码
- `CameraPhotoPreviewSession.kt`：独立拍照预览 Session，配置 Preview 与 JPEG / RAW 输出，设置可用的 AE FPS range，并从 CaptureResult 时间戳统计帧率。
- `CameraVideoSession.kt`：独立录像 Session，输出到预览 Surface 与 MediaCodec 编码器 Surface；使用 TEMPLATE_RECORD 和适用的 FPS 请求。
- `CameraPreviewFpsMonitor.kt`：用 SENSOR_TIMESTAMP 计算相机实际帧率、P50 / P95 帧间隔和长间隔计数；不是按 UI 刷新次数计数。
- `CameraSessionSupportProbe.kt`：使用 CameraDevice.isSessionConfigurationSupported() 预检 Preview / JPEG / RAW / Encoder 输出组合是否被 Camera2 接受。
- `Camera2Diagnostics.kt`：导出目标手机 Camera2 能力，包括镜头、AE FPS ranges、Session Keys、预览/JPEG/RAW 输出尺寸与帧间隔、AVC 编码器规格。
- `VideoRecordingController.kt`：统一协调录像开始、停止、编码 EOS、Camera2 Session 关闭与资源释放。
- `VideoMediaStorePublisher.kt`：把完整 MP4 保存到 Movies/Hassle Kam。
- `VideoRecorder.kt`：选择匹配的 AVC 编码器，通过 MediaCodec input Surface 编码并用 MediaMuxer 封装 MP4；当前无 AAC 音轨。

### 本轮重要生命周期修正
发现并修正了一个会影响录像文件与 Surface 安全性的顺序问题：
1. 停止 Camera2 repeating request。
2. 等待 Camera2 重复请求序列完成 / 中止。
3. 给 MediaCodec 发送 EOS，并排空全部编码输出。
4. 完成 MP4 封装，但暂不释放编码器 Surface。
5. 等待 CameraCaptureSession 的 `onClosed()`。
6. 最后释放 encoder Surface / codec / muxer，再通知录像保存完成。

因此 `VideoRecorder.stop()` 负责结束视频流并完成 MP4，`releaseAfterSessionClosed()` 负责在 Camera2 会话关闭后释放 Surface。异常路径由控制器先关闭会话，再 abort 编码器。启动 repeating request 失败时保留 Session 引用，让统一清理逻辑等待关闭回调。

### 独立编译检查工程
新增：
- `settings.gradle.kts`
- `build.gradle.kts`
- `gradle.properties`
- `prototype-compile/build.gradle.kts`
- `prototype-compile/src/main/AndroidManifest.xml`
- `.github/workflows/prototype-compile.yml`

构建环境：JDK 17、Android API 36、Android Gradle Plugin 8.13.0、Kotlin Gradle Plugin 2.3.0、Gradle 8.13。

CI 只运行 `:prototype-compile:compileDebugKotlin`，没有执行 `assembleDebug`、APK 或 AAB 打包。

### CI 交叉验证记录
- 早期运行失败一：Android SDK 安装动作与当时选用的 API 37 配置不匹配；切换到 setup-android v4 和 API 36。
- 早期运行失败二：Kotlin 2.3 不再允许旧的 `kotlinOptions.jvmTarget` DSL；改用 `kotlin.compilerOptions.jvmTarget`。
- 修正后运行：GitHub Actions run `50607602784`，提交 `e7140b56d05f5e6f329922bb27c88b1d5f3f74dc`，`:prototype-compile:compileDebugKotlin` 成功。
- 资源生命周期修正后最新运行：GitHub Actions run `50607925369`，head commit `ea2b2540866c88ecf594a1419ec34eba01ef6cb0`，`:prototype-compile:compileDebugKotlin` 成功，日志显示 `BUILD SUCCESSFUL in 31s`。
- 最新通过的运行包含 VideoRecorder / VideoRecordingController / CameraVideoSession 的 Surface 释放顺序修正。没有执行 APK 打包。

### 当前准确状态
已经完成：
- 独立 Kotlin Camera2 / MediaCodec 模块。
- 主要录像 Session 生命周期与资源释放顺序。
- 私人研究仓库的编译检查工程。
- GitHub Actions Kotlin 源码编译通过。

仍未完成：
- 将代码合并进与用户 6.2 APK 精确匹配、且拥有合法修改权的完整工程。
- Android Lint、单元测试和静态分析。
- 在 iQOO Z9 上运行 Camera2Diagnostics 并读取真实相机能力。
- 真机 60 FPS 预览测量、1080p60 连续录像、MP4 播放 / 时长 / 帧数验证。
- AAC 音轨、录像中拍照、视频实时 LUT / 防抖。
- RAW / DNG 完整性和照片 / 录像多输出组合的实机验证。

**编译成功只证明 Kotlin 原型能通过 Android Kotlin 编译；不证明它已集成进原相机，也不证明目标手机真实达到 60 FPS。**
