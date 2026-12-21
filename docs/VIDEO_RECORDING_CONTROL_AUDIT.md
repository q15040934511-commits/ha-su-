> **状态说明（2026-12-21）：** 本文最初的“当前问题”章节记录的是修复前基线；新增代码后的真实状态、功能矩阵和仍未完成的部分，见本文末尾“最新实现状态（2026-12-21）”以及 [完整完成度审计](COMPLETION_GAP_AUDIT.md)。旧的“未联动”结论不得直接套用于当前分支。\n\n# 录像控制链审计：功能联动矩阵、根因与修复设计

> 审计对象：原版 Hassle Kam 6.2 中文版 + 当前分支新增的视频录制补丁。  
> 源码证据：原版 `CameraController.smali`、`MainActivity.smali`、`CameraLayout.smali`；新增 Kotlin 源码见本文件的路径表。  
> 证据等级：源码已核对 ≠ 已修改 ≠ 已构建 ≠ 真机已验证。

## 1. 当前录像实现结构

当前实现不是把原版照片会话自然扩展为“照片 + 录像”统一会话，而是录像开始时关闭原版照片 Session，再建立另一个独立 Camera2 Session：

1. `VideoPatchApplication.beginRecording()` 通过反射取得原版 CameraController 的 `device`、`chars`、`handler`、`previewSurface`、`physicalId` 和原 `session`。
2. 旧 Session 执行 `stopRepeating()`、`abortCaptures()`、`close()`。
3. 新的 `VideoRecordingController` 创建 `VideoRecorder`，准备 H.264 编码器输入 Surface、AAC 音频输入和 MP4 muxer。
4. 新的 `CameraVideoSession` 用 `TEMPLATE_RECORD` 创建请求，目标 Surface 是原预览 Surface 和新编码器 Surface。
5. 停止时先停止 Camera2 新帧，再结束 AAC/H.264 EOS，排空 muxer，关闭 Session，释放编码资源，最终调用 `restoreOriginalPhotoCamera()` 重新打开原照片会话。

这种 Session 切换作为独立录像实现可以成立，但新录像请求必须把原控制器状态接入；目前缺少这一步。

## 2. 原版相机的控制状态来源

### 2.1 `CameraController.applyCommon(builder)`

原版私有方法 `applyCommon(CaptureRequest.Builder)` 会根据原控制器内部状态向 request builder 写入：

- `CONTROL_MODE`
- 自动 AF 或 `LENS_FOCUS_DISTANCE`
- `CONTROL_AE_MODE`
- 手动曝光下的 `SENSOR_EXPOSURE_TIME` 和 `SENSOR_SENSITIVITY`
- 自动曝光下的 `CONTROL_AE_EXPOSURE_COMPENSATION`
- `CONTROL_AWB_MODE`
- `CONTROL_AF_REGIONS` / `CONTROL_AE_REGIONS`
- `FLASH_MODE`

### 2.2 `CameraController.applyZoom(builder)`

原版私有方法负责应用当前 zoom 值：
- API/镜头支持时采用 `CONTROL_ZOOM_RATIO`；
- 否则采用传感器裁切区域 `SCALER_CROP_REGION`；
- 最后由 `updatePreview()` 将 builder 发送到当前 Session。

### 2.3 原版 UI 控件与控制方法

- `ZoomLadderView` 和双指缩放回调会调用原控制器 `setZoom(F)`。
- `EvView` 的 EV 改变会调用原控制器 `setEv(I)`。
- 参数面板的快门、ISO、WB、AF/MF 会更新 `CamParams`，再走 `setParams(CamParams)`。
- 触屏对焦入口走 `focusAt(FFFZ)`，先更新对焦/测光区域，再尝试对原 Session 提交对焦触发请求。
- 闪光灯入口走 `applyFlashMode(I)`，在相机 Handler 内更新 `flashMode` 并调用 `updatePreview()`。

## 3. 用户反馈对应的根因

### 3.1 录像中变焦不能调节

**源码链：** UI -> 原 `CameraController.setZoom()` -> 原 Handler -> 原 `updatePreview()` -> 原 `session.setRepeatingRequest()`。

录像开始后原 Session 已关闭，所以原版 zoom 修改仍然落在旧会话；新 `CameraVideoSession` 的 builder 没有读取或重新应用原 `zoom` 状态。

**状态：未联动。**

### 3.2 录像中 EV 不能调节

**源码链：** UI -> 原 `setEv()` -> 原字段 `ev` -> 原 `updatePreview()` -> 已关闭的旧 Session。

新录像请求只设置 `CONTROL_AE_MODE_ON`，没有同步原 EV，也没有调用原 `applyCommon()`。

**状态：未联动。**

### 3.3 AF/MF、触屏对焦与测光区域

新请求只根据设备公开的 AF mode 选择 continuous-video / continuous-picture / auto AF；未复制原 `tapFocusAuto`、`afRegions`、手动 focus distance 和 AE region。原 `focusAt()` 最终仍对已关闭的旧 Session 提交触发请求。

**状态：部分存在自动连续视频 AF；触屏区域和手动对焦未联动。**

### 3.4 快门与 ISO

新请求在 `startRepeating()` 中固定设置 `CONTROL_AE_MODE_ON`。原版手动 AE 逻辑由 `manualAe()`、`CamParams.shutterNs`、`CamParams.iso`、`lastExposureNs` 和 `lastIso` 管理；新请求没有复制这些参数。

**状态：未联动；手动曝光会被新请求覆盖为自动 AE。**

### 3.5 白平衡

新请求固定设置 `CONTROL_AWB_MODE_AUTO`，未同步原版 CamParams WB 值或可用模式。

**状态：未联动。**

### 3.6 闪光灯 / Torch

原版已核对逻辑：
- `flashMode == 0`：关闭。
- `flashMode == 1`：照片闪光模式；只有 `flashPulse == true` 时 `applyCommon()` 才把 `FLASH_MODE` 写为 `FLASH_MODE_TORCH`。拍照流程临时打开 `flashPulse`，随后在 idle 回调中关闭并恢复预览。
- `flashMode == 2`：持续闪光灯/手电筒状态；`applyCommon()` 会请求 `FLASH_MODE_TORCH`。
- `applyFlashMode()` 在原相机 Handler 中更新状态并刷新旧预览会话。

新录像 `CameraVideoSession.startRepeating()` 没有读取原 `flashMode` / `flashPulse`，也没有显式应用 `FLASH_MODE`；录像期间原版闪光灯控件仍然更新旧控制链。

**状态：未联动。** 用户已反馈录像时闪光灯有多种异常表现，但具体每一种异常尚没有录屏/日志/复现步骤，因此本审计只锁定“新旧会话状态脱离”这一源码根因，不擅自给每个硬件症状编造解释。

**修复规则：**
1. 视频模式把照片闪光（Auto/单次 pulse）与连续 Torch 拆成明确的不同状态。
2. 录像开始默认不点亮 Torch，除非用户明确选择常亮。
3. `flashMode == 1` 不得在录像中因残留 `flashPulse` 而意外常亮；照片 pulse 应仅存在于照片拍摄流程。
4. Torch 请求需在设备具备 flash 且 AE 模式允许时应用；提交后读回 CaptureResult 可用字段并记录。
5. 用户在录像中切换 Torch，应在 cameraHandler 上串行更新 request，不销毁录像 Session。
6. 停止录像后恢复照片模式先前状态；异常时默认安全关闭 Torch，之后再恢复照片设置。

### 3.7 EIS / OIS

新录像路径有 EIS 开关，并在非 high-speed 请求里设置 `CONTROL_VIDEO_STABILIZATION_MODE`，Session 参数也会在设备声明可用时设置；CaptureResult 会回读 EIS 状态。high-speed 分支明确关闭 EIS。

**状态：EIS 已接入，但能力组合和稳定效果未真机验证；OIS 没有做独立状态管理/验证。**

### 3.8 60fps

当前 `chooseProfile()`：
1. 优先 `[60,60]` normal range；
2. 再选 high-speed exact；
3. 再选 normal range upper == 60；
4. 最后选 high-speed range upper == 60。

因此 `[30,60]` 可能被当成目标 60fps 候选，但它不保证固定 60。当前 `enforcePreview60()` 也允许 upper=60 的非固定范围。

仓库已有 `prototype/CameraFpsPolicy.kt`，设计目标是同时看 `SurfaceTexture` 预览和额外输出流的最短帧间隔，但当前视频 profile 选择器没有调用它。新分支因此存在“正确写了一个能力策略文件，但运行路径没接它”的问题。

另外：
- `VideoRecorder` 中的 `MediaFormat.KEY_FRAME_RATE` 是编码器目标/格式信息，不等于硬件必然输出 60 帧。
- `CameraPreviewFpsMonitor` 基于 Camera2 `CaptureResult.SENSOR_TIMESTAMP`，测量摄像头交付的帧节奏，不是 MP4 里最终编码样本的 FPS。
- 当前缺少视频编码输出样本统计和最终 MP4 PTS 复核。

**状态：部分实现；固定 60fps 选择逻辑不严格；端到端实测统计未完成。**

**修复规则：**
- normal 60fps 必须有设备公布的精确 `Range(60,60)`。
- Preview + encoder 的尺寸/格式组合要同时通过 camera stream configuration 和最短帧间隔检查。
- 若无合适 normal 60fps 组合，不得默默把 30–60 range 显示成“固定 60”；UI 应如实标注“可变范围”或“不支持固定 60”。
- Constrained high-speed 是另一条能力路径，不能无条件作为普通视频的替代；它会有输出组合和控制能力限制。
- CaptureResult SENSOR_TIMESTAMP 与 MediaCodec sample PTS 分开统计，最终 MP4 使用 MediaExtractor 或编码器样本日志核对。
- 把实际 fps、掉帧间隔、P50/P95 frame interval、编码样本数和总时长一起记录。

### 3.9 分辨率、比例、滤镜与拍摄功能

当前录像档位主要是 1080p60 与 4K30 两个预设。视频 encoder 输出和 SurfaceTexture 预览的组合没有完全纳入 profile policy；4K30 录像会请求 30fps，不能保证预览仍 60fps。视频请求直接输出 Camera2 帧到 preview Surface + encoder Surface，没有 GPU 合成层把所有 View overlay 自动烧录进 MP4。

## 4. 功能联动矩阵

| 原相机功能/控件 | 录像中的意义 | 当前代码状态 | 必须改动的模块 |
|---|---|---|---|
| 变焦阶梯 / 双指缩放 | 影响实际录像构图 | 未联动 | `CameraVideoSession`、`VideoPatchApplication` |
| EV | 自动曝光补偿 | 未联动 | 原控制状态桥接、录像 request |
| AF continuous video | 录像连续对焦 | 已部分实现 | 完整控制桥接与能力回读 |
| 触屏 AF/AE 区域 | 选择对焦/测光区域 | 未联动 | 原 `focusAt` 状态桥接 |
| 手动对焦 MF | 固定镜头对焦距离 | 未联动 | `CamParams` 同步 |
| 快门 | 手动曝光时间 | 未联动 | 手动 AE 状态和帧率冲突策略 |
| ISO | 手动传感器增益 | 未联动 | 手动 AE 状态同步 |
| WB | 自动/手动白平衡 | 未联动 | CamParams WB 同步 |
| 闪光关闭 | 保持 LED 不亮 | 未联动 | flash 状态桥接 |
| 拍照闪光 Auto/Pulse | 仅照片拍摄瞬间闪光 | 未隔离 | 视频模式显式禁用 pulse |
| Torch 常亮 | 录像时持续照明 | 未联动 | 可控 Torch request + 回读 |
| EIS | 视频防抖 | 已接入一部分 | 帧率/分辨率组合验证 |
| OIS | 光学防抖 | 未单独核对 | 设备能力和结果分析 |
| 1080p60 | 标准录像 | 部分实现，固定 60 判定不严 | profile policy + 双输出检查 |
| 4K30 | 高分辨率录像 | 有档位；组合能力待确认 | profile policy |
| 照片比例 4:3 / 16:9 | 视频画幅 | 当前无完整同步 | 视频宽高比档位 |
| 构图网格 | 预览辅助 | UI 是否始终显示需检查；不会自然烧入 MP4 | UI overlay 策略 |
| 相框 / Frame Overlay | 若需要则应渲染进视频 | 未接入编码合成 | GPU/GL compositor（若决定支持） |
| LUT / Film / 滤镜 | 视频色彩风格 | 未接入编码合成 | GPU/GL video processing pipeline |
| 拍摄音效/快门声 | 照片交互音 | 不是录音轨功能 | 保持照片语义，不转成视频音频 |
| HQ RAW / RAW | 传感器 RAW 照片 | 照片能力，不直接等同视频 | 保留照片路径 |
| UP / Ultra pixel | 照片分辨率/像素处理 | 当前无视频等价实现 | 单独评估，不假称联动 |
| 双重曝光 | 照片合成能力 | 未接入视频实时合成 | 独立影像管线 |
| Live Art | 需进一步核对其原版定义与保存路径 | 未确认录像联动 | 审查 LiveArt Recorder 及 UI |
| 定时器 | 拍照延迟触发 | 未接入录像定时开始 | 若需要则增加视频启动倒计时 |
| Night ART / 长曝光 | 照片/夜景路径 | 不应默认移植到视频 | 单独能力与曝光策略 |
| 显影瞬间捕捉 | 现有照片特效路径 | 用户已确认成功；必须保留 | 现有 hook 与原照片 URI 替换逻辑 |

说明：功能矩阵中的“当前无联动”是基于当前视频请求和原控制器代码的静态审计；“Live Art”等未完成语义核验的项标为“未确认”，不假定其功能。

## 5. 代码文件职责表

| 文件 | 代表什么 | 当前作用 | 接下来为什么要改 |
|---|---|---|---|
| `video-patch/VideoPatchApplication.kt` | 把新视频功能接入原 APK 的桥接层 | 选择模式/档位、关闭旧 Session、启动新 Controller、恢复原照片页面 | 将原控制器实时状态桥接到录像会话；严格 FPS profile；闪光灯 UI 状态与新请求协调 |
| `prototype/CameraVideoSession.kt` | 实际 Camera2 录像 Session 和 request | preview + encoder 两路输出、fps、AF、EIS、high-speed burst | 需要统一 request state：zoom、EV、manual AE、WB、regions、Torch |
| `prototype/VideoRecordingController.kt` | 录像状态机与生命周期协调 | prepare/start/stop/cancel/error/cleanup | 维护控制桥接状态和 session 切换恢复；禁止资源竞争 |
| `prototype/VideoRecorder.kt` | H.264/AAC 编码和 MP4 封装 | 编码 surface、音频/视频轨、PTS 和 muxer | 增加编码样本计数、PTS 帧率/掉帧统计 |
| `prototype/AacAudioCapture.kt` | AudioRecord 到 AAC 输入 | PCM16 48kHz、音频时间戳锚点 | 保持既有实现，回归检查新 session 不破坏时间基准 |
| `prototype/AacTimestampPolicy.kt` | AAC 与 Camera2 时钟换算 | PCM PTS、BOOTTIME/MONOTONIC 对齐 | 保留算法并扩展回归测试 |
| `prototype/CameraPreviewFpsMonitor.kt` | 摄像头 SENSOR_TIMESTAMP 统计器 | FPS、帧间隔分位数、掉帧区间 | 改名/标记为 Camera2 sensor rate，不能拿它代替 encoded MP4 rate |
| `prototype/CameraFpsPolicy.kt` | 预览和附加流的 FPS 候选策略 | 已存在策略代码 | 当前未完整接入 profile 选择；需要补充 encoder output class duration 查询 |
| `prototype/VideoEncoderCapabilities.kt` | MediaCodec 支持检查 | 查编码器和尺寸帧率声明 | 仍需与 camera multi-output capabilities 合并判定 |
| `prototype/VideoMediaStorePublisher.kt` | MP4 发布到系统媒体库 | 保存完成文件 | 继续保留 |
| 原 `CameraController.applyCommon()` | 原相机曝光/对焦/WB/闪光规则 | 原照片 session request builder | 视频 request 需要重用同一状态逻辑或由安全桥接层复制等价键值 |
| 原 `CameraController.applyZoom()` | 原 zoom 的实际 Camera2 request 实现 | 原照片 session | 视频 request 需要应用相同 zoom/crop 状态 |
| 原 `CameraController.updatePreview()` | 将原 builder 状态提交给旧 Session | 录像时旧 session 已关闭 | 增加 recording bridge 通知；不再只尝试提交旧 session |
| 原 `CameraLayout` | 相机 ViewGroup 和 UI 组件集合 | 包含 TextureView、Drawer、Palette、EV、Zoom 等 | 主题仅修改材质绘制和主题状态，不改变现有按钮布局 |

## 6. 推荐的下一版控制架构

不要让 UI 分别维护一套“录像参数”和“照片参数”。使用唯一相机控制状态（source of truth）：

`CameraControlState`
- zoomRatio / cropRegion
- exposureMode、EV index
- manual shutterNs、ISO
- focusMode、focusDistance
- AF/AE metering regions
- whiteBalanceMode / gains / colorTemperature（按硬件能力）
- flashMode（OFF / PHOTO_AUTO / TORCH）
- stabilizationMode（EIS / OIS capability 与 requested/actual 分开）
- targetFpsRange 与输出组合

录像/照片 request 是不同的输出配置，但要从相同状态快照构造：
- 照片 Session：保留照片 template 和单帧触发。
- 普通录像 Session：用 `TEMPLATE_RECORD`，preview + encoder 两个 target，再应用相同控制状态。
- high-speed Session：只应用该受限 Session 允许的键；不支持的控制必须在 UI 中明确标记，而不是悄悄吞掉。

可先通过原控制器的私有 `applyCommon(builder)` 和 `applyZoom(builder)` 做受控桥接验证，但反射调用必须在同一个 Camera Handler 串行线程执行，并捕获 Unsupported/IllegalArgumentException；长期方案应把状态抽成显式的 public snapshot 或重构原 controller，避免永久依赖私有反射。

触屏对焦需要额外桥接：复制原 `afRegions` / `aeRegions` 后更新 repeating request；普通 Session 可进一步发一个带 `AF_TRIGGER_START` 的一次性 request，再恢复 repeating；受限 high-speed 对焦触发必须实测和遵循 Camera2 限制。

## 7. 必需验收项目

源码/CI：
- profile exactness tests（60-60 与 30-60 区分）
- multi-output frame-duration policy tests
- Camera control state mapping tests
- Flash mode mapping tests（OFF、PHOTO_AUTO、TORCH）
- start/stop/change torch ordering tests
- session restore tests
- VideoRecorder encoded sample count / PTS tests
- all existing 16+ JVM tests continue to pass
- Kotlin compile、Android Lint、APK build、APK signature/ZIP integrity

真机：
- 录像开始前闪光状态 OFF / AUTO / TORCH 三组对照。
- 录像中 OFF -> TORCH -> OFF 和 TORCH -> OFF -> TORCH。
- 录像中快速连续点击闪光切换；停止、异常、返回照片。
- 录制期间变焦、EV、AF 点选、MF、WB、快门/ISO。
- 在正常 60、4K30、设备支持的 high-speed 组合下分别检查控制能力。
- 检查前后摄像头、温度/亮度变化、低照度曝光上限和媒体文件。
- 导出 MP4 后分析编码样本时间戳，不只看预览统计。

## 8. 当前结论

目前录像音视频编码结构和相机 Session 生命周期框架已经搭建；照片瞬间捕捉经用户真机确认成功。用户反馈的录像控制故障与源码审计相符：原版控制器继续更新已关闭 Session，而新视频 request 没有读取原控制状态。变焦、EV、MF/手动曝光、WB、闪光灯尚未接通；EIS 部分接入；固定 60fps 选择和端到端编码 FPS 验证还不合格。下一阶段必须先完成控制桥接和严格的多输出帧率判定，再生成新的测试 APK。

## 9. 当前分支实现状态更新（2026-12-20）

前文第 3–8 节描述的是问题版 APK 的历史基线。以下为代码补丁提交后的最新状态；源码已实现不代表真机已验证。

### 控制桥接已进入代码
- CameraVideoSession 接收原 CameraController 对象。
- 新建 TEMPLATE_RECORD request 时，normal recording 路径复用原版 applyCommon(builder) 和 applyZoom(builder)。
- 原版 updatePreview() Smali hook 在原 previewBuilder/session 空值判断之前通知 VideoPatchApplication。
- bridge 用对象身份确认更新来自当前录像对应的原控制器，再经 VideoRecordingController -> CameraVideoSession 在 cameraHandler 更新 repeating request。
- 变焦、EV、手动快门/ISO、MF、WB、AF/AE regions 现在都有明确的 request 写入路径；普通录像中非手动 AF 尽量采用 CONTINUOUS_VIDEO。
- 手动对焦 AF_OFF 会保留。

### 对焦专项边界
触屏 focusAt 的单次 AF_TRIGGER_START 尚未单独迁移到新 Session。AF/AE 区域会通过 applyCommon 应用，录像自动对焦尽可能用 CONTINUOUS_VIDEO，但点击对焦的最终扫描行为不能保证。若真机 tap-to-focus 仍无响应，下一步需将单次 AF_TRIGGER_START 发送到当前正常录像 Session，然后恢复 repeating request。

### 闪光灯状态更新
| 原版 flashMode | 原始语义 | 当前录像 request |
|---|---|---|
| 0 | OFF | FLASH_MODE_OFF |
| 1 | PHOTO AUTO / 单次 pulse | FLASH_MODE_OFF，禁止照片脉冲残留为录像常亮 |
| 2 | 持续 Torch | 设备公开 FLASH_INFO_AVAILABLE 时 FLASH_MODE_TORCH |
录像中的模式变化通过 updatePreview hook 更新当前录像 request，不重建 Session。停止后仍需验证原照片状态、Torch 关闭和异常恢复。

### 当前帧率规则
- 普通 1080p60：必须 normal AE range exact [60,60]；拒绝 [30,60]；不再用受限 high-speed Session 伪装为普通可控录像兜底。
- 普通 4K30：优先 exact [30,30]；若没有 exact，允许 lower<=30 且 upper==30 的区间（例如 [15,30]）；拒绝 [30,60]。
- 录像 profile 检查 MediaCodec 编码输出和 SurfaceTexture 预览输出最短帧间隔；预览尺寸单独选择并在新 Session 前设置 TextureView SurfaceTexture buffer。
- 若设备输出能力未知或时长不符合目标帧预算，profile 按保守原则拒绝，不用编码器单独支持来假称组合支持。

### 帧率测量
- CameraPreviewFpsMonitor：Camera2 SENSOR_TIMESTAMP，测 camera cadence。
- VideoRecorder：视频样本成功写入 MediaMuxer 后记录最终 MP4 PTS、sampleCount、first/last PTS、effective FPS、P50/P95 interval 和超大间隔数。
- 结束提示分别显示 Camera2 sensor FPS 与 MP4 encoded FPS，不把前者冒充文件帧率。

### CI 证据与设备边界
- 三次原版 APK builds success：50644831644、50645386365、50645550278。
- 最新已构建 APK Artifact：17373119579；SHA-256 329a6986106909108ba466b6e5541df04e9f54461caed911d8a9972bad652c45。
- run 50646250156 与 50646250058 是 12ca97ea 后的验证任务，最终状态待读取。
- 当前没有用户设备的录像控制、Torch、真实 60fps、EIS/OIS 或音画同步验证。

## 最新实现状态（2026-12-21）

这部分优先于本文早期的修复前矩阵：

| 功能 | 当前代码实现 | 尚未完成 |
|---|---|---|
| Zoom | 通过原 `updatePreview()` hook 触发；录像 request 调用原 `applyZoom()` | 真机操作验收 |
| EV / 手动 AE | 录像 request 调用原 `applyCommon()` | 自动/手动 AE 切换及长曝光对帧率影响测试 |
| 手动焦距 MF | 原 `applyCommon()` 状态映射 | 真机验收 |
| 自动 AF | 非手动时偏好 CONTINUOUS_VIDEO | 真机验收 |
| Tap focus | AF/AE regions 可以进入录像 request | 原 `focusAt()` 单次 AF_TRIGGER_START 仍未迁移；原 AUTO AF 状态也可能被 CONTINUOUS_VIDEO 覆盖 |
| WB | 原 `applyCommon()` 写入录像 request | 真机验收 |
| Flash | OFF / PHOTO AUTO→OFF / Torch→FLASH_MODE_TORCH 映射 | 没有 CaptureResult 闪光灯状态回读和录像专用图标/状态提示；真机验收 |
| EIS | request/session 参数设置，CaptureResult 读回模式 | 视觉防抖效果和帧率组合未实测 |
| OIS | 无独立实现 | 未实现 |
| 1080p60 | 仅接受 normal AE range [60,60]；检查预览与编码流各自最短帧时长 | 未接入 CameraDevice.isSessionConfigurationSupported；未真机实测 |
| 4K30 | 优先 [30,30]，否则允许 upper=30 的范围 | 例如 [15,30] 并不保证固定 30fps；未真机实测 |
| MP4 FPS | 在 muxer 写入视频样本后统计样本数和 PTS | 尚未使用 MediaExtractor 重新读取最终 MP4 验证 |
| 预览 buffer | 录像前设置为 Profile previewSize | 没有显式保存并恢复照片预览原始 buffer size |

当前 feature profile 中 1080p60 / 4K30 都使用普通 Session（highSpeed=false）；high-speed 专用分支不是当前普通录像档位的兜底。

另外，仓库虽然已有 `CameraSessionSupportProbe.kt`，但当前原版 APK patch 工作流没有把它复制进 helper DEX，也没有在 Preview + Encoder 的真实 Surface 组合上调用它。

最终完整矩阵和需补测试见 [docs/COMPLETION_GAP_AUDIT.md](COMPLETION_GAP_AUDIT.md)。
