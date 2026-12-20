# Android Camera / Video 架构案例对照研究

> 目标：把本项目录像修复放到成熟实现的代码语境中比较。来源均为可检索的 GitHub 源码路径和固定 commit；“借鉴”不等于复制，尤其要区分普通可控视频、慢动作 high-speed、实时视频流和纯编码器能力。

## 1. Google Android Camera Samples（官方示例集合）

- 仓库：https://github.com/android/camera-samples
- 固定参考 commit：154c954abc5c80dddf07d264319cf89a3e1ccda9（2026-11-03）。
- 该仓库针对 Camera2 / CameraX 把录像、手动参数、变焦、曝光、慢动作、功能组合拆成小型可运行样例，适合用来研究 API 的责任边界。

### 1.1 Camera2TakeAVideoController
- 源码：https://github.com/android/camera-samples/blob/main/samples/camera2-takeavideo/src/main/java/com/android/camera2/takeavideo/Camera2TakeAVideoController.kt
- 录像使用 MediaRecorder 的 SURFACE 输入；录制开始时先关闭 preview-only capture session，再建立包含 viewfinder Surface + recorder Surface 的 TEMPLATE_RECORD Session；提交 repeating request 后才 start recorder；停止时停止 repeating、结束 recorder、关闭 Session，重新建立 preview Session。
- 借鉴：Surface 生命周期、录像启动顺序、错误回滚和返回预览流程。
- 不照搬：该样例的 preview-only request 本身不是一套完整专业相机参数状态管理，不能只复制 start/stop 就声称 zoom/EV/manual focus 都能在录像时工作。

### 1.2 Camera2ManualControlsController
- 源码：https://github.com/android/camera-samples/blob/main/samples/camera2-manualcontrols/src/main/java/com/android/camera2/manualcontrols/Camera2ManualControlsController.kt
- 以单个 CaptureRequest.Builder 作为 controls 写入点；手动模式下设置 AE_OFF、AF_OFF、SENSOR_SENSITIVITY、SENSOR_EXPOSURE_TIME、LENS_FOCUS_DISTANCE；自动模式恢复 AE_ON 和连续 AF；每次参数变化重发 repeating request。
- 借鉴：自动/手动曝光的互斥状态、ISO/快门/焦距必须成组更新，而不是仅更改 UI 值。
- 应用到本项目：复用原 CameraController.applyCommon()，将原状态映射到新 TEMPLATE_RECORD builder，避免再维护一套脱节参数。

### 1.3 Camera2ZoomAndTorchController
- 源码：https://github.com/android/camera-samples/blob/main/samples/camera2-zoomandtorch/src/main/java/com/android/camera2/zoomandtorch/Camera2ZoomAndTorchController.kt
- setZoom 保存 currentZoom 后调用 applyRepeating()，由同一个 repeating builder 写 CONTROL_ZOOM_RATIO，并在 torch 改变后重发同一 request。
- 借鉴：Zoom/Torch 是 request 的实时控制状态；控件改变后更新当前 Session 的 repeating request。
- 应用到本项目：原 UI setter 触发 updatePreview hook，录像 Session 重用同一状态并 setRepeatingRequest。

### 1.4 Camera2SlowMotionController
- 源码：https://github.com/android/camera-samples/blob/main/samples/camera2-slowmotion/src/main/java/com/android/camera2/slowmotion/Camera2SlowMotionController.kt
- 对受限 high-speed Session 使用 createHighSpeedRequestList() 和 setRepeatingBurst()，而不是普通 setRepeatingRequest()。
- 借鉴：high-speed 是单独 API 路径，不能把它与普通录像 request 视作同一能力集合。
- 应用到本项目：普通 1080p60/4K30 使用普通 Session；将来如支持慢动作，再单独为 high-speed 定义可用控制、分辨率与 EIS 限制。

### 1.5 CameraXExposureController
- 源码：https://github.com/android/camera-samples/blob/main/samples/camerax-exposure/src/main/java/com/android/camerax/exposure/CameraXExposureController.kt
- 通过 CameraInfo/CameraControl 设置曝光补偿 index，而不是把 slider 数字直接当成物理曝光时间。
- 借鉴：曝光补偿值的范围和步进应来自硬件公开能力；UI 刻度和实际 request 参数需要严格换算。

### 1.6 CameraXFeatureCombinationController
- 源码：https://github.com/android/camera-samples/blob/main/samples/camerax-featurecombination/src/main/java/com/android/camerax/featurecombination/CameraXFeatureCombinationController.kt
- 构建含 Preview、VideoCapture、ImageCapture 的 SessionConfig，调用 CameraInfo.isSessionConfigSupported() 检查特定 HDR/60fps/stabilization 组合；只有对应组合受支持才 bind。
- 借鉴：单个 FPS 或 EIS key 可用，不代表 Preview + VideoCapture + 其它输出组合同时可用。
- 本项目下一步提升：在得到实际 encoder Surface 后，使用 CameraDevice.isSessionConfigurationSupported（系统版本允许时）进一步验证实际输出 Surface 组合；不能只靠单路 min duration 完全证明组合可配置。

### 1.7 CameraXFlipWhileRecordingController
- 源码：https://github.com/android/camera-samples/blob/main/samples/camerax-flipwhilerecording/src/main/java/com/android/camerax/flipwhilerecording/CameraXFlipWhileRecordingController.kt
- 保留同一个 VideoCapture/Recorder 和 persistent Recording，镜头切换通过 rebind 支持录像继续；并用 CameraControl.startFocusAndMetering() 做触屏区域对焦。
- 借鉴：录制期间 Session 生命周期和控制状态应由一个协调器管理；跨镜头 rebind 会引入片段间隙，不能假装完全无缝。

## 2. Google Jetpack Camera App

- 仓库：https://github.com/google/jetpack-camera-app
- 固定参考 commit：49eebb3972c04ee5008049e9df2b960a55ffe453（2026-12-19）。
- 项目说明：CameraX/Compose camera app，用于验证相机功能实现，面向开发者和 OEM 的参考。
- CameraSession.kt 创建 Recorder、VideoCapture use case，设置 QualitySelector fallback；targetFrameRate 使用 Range(targetFrameRate,targetFrameRate) 的 exact range；视频防抖通过 VideoCapture.Builder.setVideoStabilizationEnabled(true)。
- processTransientSettingEvents 中通过 CameraControl.setZoomRatio() 响应当前 zoom 状态变化；视频录制状态也进入 settings event loop，以便录像期间管理 Torch 等行为。
- 借鉴：视频 use case 和相机控制共享同一 camera/session 状态源；FPS 作为明确的 target range，而不是仅设置 MediaFormat.KEY_FRAME_RATE；录制状态必须参与控制事件逻辑。
- 不照搬：该项目是 CameraX/Compose 架构，当前 Hassle Kam 6.2 原 UI 是自定义 ViewGroup + TextureView；不为使用 CameraX/Compose 而重写整套 UI。

## 3. Open Camera

- 仓库：https://github.com/almalence/OpenCamera
- 固定参考 commit：24b600e7af4487f2a6d245d0e46ae8bda7afbb64（2018-10-02；源码虽较早，但包含成熟的 Camera2 controls 代码路径）。
- Camera2Controller.setZoom() 更新当前 previewRequestBuilder 的 SCALER_CROP_REGION，再调用 setRepeatingRequest()；setVideoStabilizationCamera2() 更新同一 builder 的 CONTROL_VIDEO_STABILIZATION_MODE 后重发 repeating request。
- VideoCapturePlugin.prepareMediaRecorder() 在录制准备期间调用 CameraController.setVideoStabilization(true)，Camera2 模式以 SURFACE 作为视频源。
- 借鉴：变焦/防抖是当前活动 request builder 的实时状态；录像 pipeline 必须显式设置适用于视频的参数。
- 限制：这是较早的 Camera2 实现，当前 Android 高版本、不同厂商 HAL 和现代 output combination 仍需验证；不直接复制其旧代码。

## 4. FadCam

- 仓库：https://github.com/anonfaded/FadCam
- 固定参考 commit：73804ba37395fd4bc7d714f85f394ee7339c1d17（2026-12-08）。
- 代码专门拆出 FrameRateHelper、HighSpeedCaptureHelper、ZoomCapabilities 和 CameraXFrameRateUtil 等能力模块；体现出帧率枚举、high-speed size、变焦能力和设备厂商差异应该各自建模。
- 借鉴：独立 capability helper、显式设备诊断和单元测试结构。
- 不照搬的做法：某些 helper 会把 upper>=target 的范围当成“支持目标 FPS”，或在找不到 exact range 时选择最接近范围；对本项目要求的“固定 60fps”来说过于宽松，因此本分支明确要求 exact [60,60]。部分 vendor-specific frame rate hardcode 也不能当作真实 Camera2 capability。

## 5. WebRTC Camera2Session

- 来源：https://github.com/webrtc-uwp/webrtc/blob/d1b53b61fb41a3aec58668f07e230f0b54560029/sdk/android/src/java/org/webrtc/Camera2Session.java
- 使用 TEMPLATE_RECORD 并设置 AE FPS range、CONTROL_AE_MODE_ON、AE lock off；通过 CaptureResult 回调取状态；AF 优先 CONTROL_AF_MODE_CONTINUOUS_VIDEO。
- 稳定策略先尝试 OIS（LENS_OPTICAL_STABILIZATION_MODE_ON），不可用时尝试 EIS（CONTROL_VIDEO_STABILIZATION_MODE_ON），两者避免同时开启以减少异常。
- 借鉴：视频模板、AF mode、稳定器能力判断和 Camera2 capture callback 结构。
- 不照搬：WebRTC 输出给实时帧处理而不是相机文件录制，编码/封装/音频/MP4 muxer 不在这个 session 类内；它是 video capture session 参考而非完整相机 app。

## 6. 对本项目的具体决策

| 设计点 | 采用的成熟做法 | 本项目实现/决定 |
|---|---|---|
| 控制状态 | 官方 manual controls + Open Camera active builder | 复用原 CameraController.applyCommon/applyZoom |
| 控件实时联动 | Google zoom/torch + CameraX transient settings | 原 updatePreview hook 通知当前录像 repeating request |
| 录像 Session | Camera2TakeAVideo + WebRTC TEMPLATE_RECORD | preview + encoder 两个输出，Session 生命周期单独管理 |
| High-speed | 官方 slow-motion sample | 不用于普通可控 60fps 兜底，慢动作另立路径 |
| FPS | Google Jetpack exact target range + 本项目多输出 duration | 1080p60 exact [60,60]；4K30 exact 30 或 upper=30 |
| 组合检查 | CameraX Feature Combination | 当前先做 preview/encoder durations；下一步可加实际 SessionConfiguration support query |
| Flash | 官方 zoom/torch repeating builder | PHOTO AUTO/pulse 不带入 video；只有 Torch mode 打开 |
| Focus | CameraX FocusMeteringAction | 当前区域已同步，AF_TRIGGER_START 仍待单独桥接 |
| 实际 FPS | 从采集端与最终样本分别测量 | Sensor SENSOR_TIMESTAMP + muxer-written MP4 sample PTS |

## 7. 本项目仍需补齐的能力与试验

1. 通过 Android 29+ CameraDevice.isSessionConfigurationSupported 检查真实 preview + encoder OutputConfiguration 组合（须在实际 encoder Surface 已准备后检查）。
2. 给原版 focusAt 的正常录像路径增加单次 AF_TRIGGER_START request，完成后恢复当前 repeating request。
3. 真机采集 Torch on/off、EV 改变、zoom 改变和 AF result 的日志，以确认 HAL 接受并体现在画面。
4. 从真实 MP4 使用 MediaExtractor 再计算视频 track sample count/PTS，和 VideoRecorder 内部统计交叉校验。
5. 对 low-light、温升、前后镜头和长录制重复测试；Camera2 exact range 与 minFrameDuration 只是必要条件，不是持续达到 FPS 的保证。

## 8. 研究限制

- 案例中存在官方示例、成熟开源相机、实时视频流库和社区录屏工具，职责不同，不应拿一个项目的实现当成所有问题的标准答案。
- 参考代码和版本信息已固定在 commit；复制代码之前必须再次核对许可证、API 兼容和原项目上下文。
- 本文为源码方法比较，不代表本项目新录像在目标手机已经验证。