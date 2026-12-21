# 任务完成度与遗漏审计

> 审计日期：2026-12-21  
> 仓库：`q15040934511-commits/ha-su-`  
> 分支：`feature/hk62-video-profiles-60fps`  
> 本报告区分源码检查、代码改动、CI 构建、设备实测和最终文件核验；不能把其中任一项冒充另一项。

## 0. 结论先行

录像方向已经完成一轮实质性代码修复：原相机控制状态可以同步到普通录像 Session，照片闪光模式与录像 Torch 已区分，1080p60 的帧率范围筛选也收紧为固定 `[60,60]`。最新原版 APK 构建工作流成功。

但第一阶段不能标记为“全部完成”。仍有几项 P0/P1 缺口：触屏对焦的一次性 AF 触发没有迁移；Torch 没有 CaptureResult 状态回读；预览+编码器的组合能力没有接入实际 Session 支持探测；编码帧率统计尚未重新打开最终 MP4 独立核验；TextureView 缓冲尺寸没有显式恢复；全部真机验收仍未做。

主题任务目前仍处于设计研究阶段。四套主题、右侧两个面板的实时毛玻璃、设置内主题入口、无橙色主题色和弹性开关/滑块都没有写进运行 UI。

## 1. 仓库、构建和 APK 证据校正

### 1.1 当前分支与最新构建关系

- 本次审计开始时分支 HEAD：`f22c7f703b17fbbf2da2e1288006ff08c056e090`；此后新增审计报告并连续更新录像审计、主题规范、README、交接文档，均为纯文档提交。当前动态 HEAD 请查看 GitHub 分支页面。
- 最新原版 APK 构建：GitHub Actions run `50646931941`，该 run 的 head commit 是 `c8011fb7106fd78f8cd1496030cb5c1c38b577ff`。
- 两者并不完全是同一个 Git commit；不过检查了 `VideoPatchApplication.kt`、`CameraVideoSession.kt`、`VideoRecordingController.kt`、`VideoRecorder.kt`、`CameraFpsPolicy.kt`、`VideoControlPolicy.kt`、`VideoEncoderCapabilities.kt`、`CameraPreviewFpsMonitor.kt`、`AacAudioCapture.kt`、`AacTimestampPolicy.kt` 和 `VideoMediaStorePublisher.kt` 的 blob SHA，构建提交与当前分支 HEAD 的对应源码完全相同。HEAD 后续提交是文档更新，因此最新 APK 对应当前分支的同一套运行时代码。
- Run `50646931941` 的 `build-original-apk` job 及其所有步骤均为 success：基础 APK SHA 校验、helper DEX 编译、原 APK Smali 注入、APK 重打包、签名验证、ZIP 完整性和 Artifact 上传。
- APK 的实际 SHA-256 必须以该 run 的 job log 为准：`fee5321dea751ce627deccd86e29225a478763f1054509b2e184375885c5c684`。
- Artifact ZIP 自身的 digest 是 `2c0d7431451a121e6de9b7567000f360ef8e05f4c47a936a3d99090abeac14ab`，它不是 APK 文件的 SHA-256。此前交接文档中写入的 APK SHA 有抄写差异，以本节 job log 值为准。
- Artifact ID：`17374312028`；页面：https://github.com/q15040934511-commits/ha-su-/actions/runs/50646931941/artifacts/17374312028
- 该构建上传的是保留期 30 天的 Actions Artifact，不是本次新发布的永久 Release。旧 tag `v6.2-camera-experiment-2026-12-20` 指向上一版安装包，不应误认为本次最新包。
- 上一条对话给出的本地 sandbox APK 路径在本次运行环境中不存在；后续只能提供已验证的 GitHub Artifact 页面或重新物化后的真实文件路径，不能继续使用那个失效路径。

### 1.2 源码 CI 与原版 APK CI 必须区分

- Run `50646250156` 成功：`:prototype-compile` / `:app` Kotlin 编译、JVM 单元测试、Android Lint、项目自己的 `:app:assembleDebug` 均通过。
- 这是仓库中独立原型 App 与共享库的 CI，不是原版 Hassle Kam 6.2 补丁 APK 的构建。
- 原版 Hassle Kam 6.2 补丁 APK 是 run `50646931941` 构建的。该 run 编译并打包 helper DEX，但没有运行真实相机设备测试；也不能把另一条 workflow 的 Lint 结果说成 helper DEX 代码经过同一套 Lint。

## 2. 录像控制：当前代码确实做了什么

### 2.1 已有代码联动（源码级确认）

| 功能 | 当前实现 | 证据边界 |
|---|---|---|
| 变焦 | 原版 `updatePreview()` Smali hook 通知补丁；录像 request 反射调用原版 `applyZoom(builder)`，随后更新 repeating request | 代码路径已存在，真机响应未验证 |
| EV | 原版 `applyCommon(builder)` 把当前 EV 状态写入录像 request | 自动 AE 下生效；手动 AE 时 EV 补偿不等同于快门/ISO，需核对原 UI 状态 |
| 手动快门 / ISO | 复用原版 `applyCommon()` 中的 AE_OFF、`SENSOR_EXPOSURE_TIME`、`SENSOR_SENSITIVITY` | 真机值、曝光稳定性与 60fps 兼容性未验证；没有证据证明所有快门档都能维持 60fps |
| 手动对焦 MF | 复用原版镜头焦距和 AF_OFF 状态 | 代码路径存在，真机未验证 |
| 自动视频 AF | 非手动对焦时优先设置 `CONTROL_AF_MODE_CONTINUOUS_VIDEO` | 真机连续对焦效果未验证 |
| 触屏对焦区域 | 原版 AF/AE metering regions 可经 `applyCommon()` 写入录像 request | 只同步区域还不等于执行了一次对焦扫描 |
| 触屏对焦触发 | 原版 `focusAt()` 的一次性 `AF_TRIGGER_START` 仍会尝试走已关闭的照片 Session | **未完成**；同时录像代码可能把原版 AUTO AF 状态覆写为 CONTINUOUS_VIDEO |
| WB | 复用原版 `applyCommon()` 写入 AWB/WB 参数 | 真机色温变化未验证 |
| 闪光 OFF | 映射到 `FLASH_MODE_OFF` | 真机状态未验证 |
| 照片 AUTO / 单次 pulse | 录像中刻意映射为 OFF，避免照片闪光脉冲变成持续亮灯 | UI 是否清晰提示“录像中 AUTO 不可用”尚未实现/确认 |
| Torch 常亮 | 原版 flashMode=2 且设备报告有闪光灯时，request 设置 `FLASH_MODE_TORCH` | request 已写入；没有读取 `CaptureResult.FLASH_STATE` 作实际状态确认，真机切换未验证 |
| EIS | 普通录像 request 与可用的 session 参数设置 EIS，并从 CaptureResult 读回视频防抖模式 | 只证明请求状态回读，不等于画面视觉防抖有效 |
| OIS | 没有独立设置/回读 OIS | **未实现** |

### 2.2 闪光灯专项遗漏

当前三种映射规则在代码中有明确实现：

- 原版 mode 0（OFF）→ 录像 OFF。
- 原版 mode 1（PHOTO AUTO/单次 pulse）→ 录像 OFF。
- 原版 mode 2（持续照明）→ 设备有闪光灯时请求 TORCH。

但它仍然不等于“闪光灯问题已彻底解决”：
1. CaptureCallback 目前回读 EIS 状态和 SENSOR_TIMESTAMP，没有回读/记录闪光灯状态。
2. 没有录像专用的闪光灯状态反馈；如果原图标仍显示 PHOTO AUTO，用户可能看到 AUTO 图标但录像 request 实际为 OFF。
3. 没有在设备上连续切换 OFF/AUTO/TORCH，检查录像前、录像中、停止后和异常退出后的灯光行为。
4. 当前 gear/settings 入口在录像中会被拦截。需要确认闪光灯控件实际所在位置，保证需要的录像 Torch 控件仍可访问。

因此，正确状态应写成“闪光灯 request 映射已实现；状态回读、UI 反馈、真机状态机验收尚未完成”。

### 2.3 60fps 与录像 Session 的缺口

当前 profile 选择已收紧：

- 1080p60 只接受普通 Camera2 AE range 精确 `[60,60]`，不把 `[30,60]` 当固定 60。
- 4K30 优先 `[30,30]`；否则允许上限恰好为 30 的范围，例如 `[15,30]`。这种范围可能运行在低于 30fps，界面或报告不得把它说成固定 30fps。
- 预览 SurfaceTexture 和 MediaCodec 输出各自的最短帧时长都会参与筛选，编码器也会检查尺寸/帧率能力。

仍然缺少：
1. 上述检查分别证明单路输出能力，不自动证明 Preview + Encoder 的组合 Session 受设备支持。
2. 仓库已有 `CameraSessionSupportProbe.kt`，它能调用 `CameraDevice.isSessionConfigurationSupported()` 探测具体 Surface 组合；但它没有接入当前 `VideoPatchApplication.chooseProfile()` / 录像启动流程，也不在原版 APK helper DEX 的复制清单中。
3. 录像 Session 仍要真实创建；create session 成功/失败才是实际设备组合的进一步反馈。
4. `enforcePreview60()` 只检查是否存在 `[60,60]` 并设置请求，没有对当前照片预览 Surface 的最短帧时长和实际 SENSOR_TIMESTAMP 做持续测量。
5. 当前 1080p60/4K30 两个 Profile 都返回 `highSpeed=false`；受限 high-speed 分支是保留代码路径，不是当前普通视频档位的兜底。该分支也没有完整原版控制桥接。
6. 手动快门可能长于 60fps 的单帧时间预算；目前没有发现完整的 UI 限制或清晰告警，需测试是否让传感器帧节奏下降或产生长间隔。

### 2.4 FPS 测量的表述必须准确

- `CameraPreviewFpsMonitor` 从 Camera2 `CaptureResult.SENSOR_TIMESTAMP` 测量相机交付帧的节奏。
- `VideoRecorder` 在 `MediaMuxer.writeSampleData()` 成功后记录视频样本数和传给 muxer 的 PTS，并计算平均有效 FPS、P50/P95 间隔和长间隔数。
- 这是一组 **muxer 写入样本的统计**，不是重新打开最终 MP4 后独立读取文件轨道所得的验证结果。PTS 在进入 muxer 前还经过时钟偏移和单调递增处理。
- 尚未在停止录像后使用 `MediaExtractor` 重读最终 MP4 的视频轨道，对 sample count、首末 PTS、帧间隔和时长做独立核对。

因此，当前 Toast 显示的“MP4 约 xx fps”应理解为 muxer 写入样本的估算值，不能冒充 MP4 文件独立验收。

### 2.5 会话生命周期遗漏

- 录像开始前将原 `TextureView.SurfaceTexture` 的默认 buffer size 改为 profile 的 previewSize。
- 停止后通过原 Activity 的 `maybeOpen()` 恢复照片相机。
- 当前补丁没有显式保存并恢复 TextureView 原有 buffer size。原相机重开流程是否会自行重设它尚未证明；应当主动保存原尺寸并在恢复照片 Session 时恢复，或通过原版 Smali 明确证明重开过程必定覆盖。
- 未完成设备上的快速开始/停止、启动失败回滚、录制异常退出、切后台/恢复、连续多次录制和长录稳定性测试。

## 3. 原相机功能与录像的联动边界

| 原相机功能 | 录像相关性 | 当前状态 |
|---|---|---|
| 变焦、EV、手动快门/ISO、MF、WB | 直接控制视频画面 | 已接 request 桥接；真机验证未做 |
| 触屏点按对焦 | 直接控制视频焦点 | 区域部分联动，单次 AF trigger 未联动 |
| 闪光灯 | 录像补光 | OFF/AUTO/TORCH request 映射已做；状态读回和真机切换未做 |
| EIS | 视频防抖 | EIS 请求/模式回读已做；效果未测 |
| OIS | 视频防抖 | 未独立实现 |
| 照片比例 4:3 / 16:9 | 决定输出画幅 | 当前视频预设均为 16:9；未跟随照片比例选项 |
| 构图网格 | 预览辅助 | 可以作为预览 UI 辅助；当前没有 GPU 合成器将网格写入 MP4 |
| 相框 / Frame Overlay | 视频装饰 | 未接入视频合成器，不会自动写进 MP4 |
| 照片滤镜 / LUT / 反相效果 | 视频颜色处理 | 录像直接输出 Camera2 帧到 encoder Surface；没有视频 GPU 滤镜合成链 |
| 定时器 | 延迟拍照 | 当前仍是照片流程；没有录像倒计时/延迟开始 |
| Live Art、Night ART、双重曝光、HQ RAW、UP/Ultra Pixel | 以照片处理或照片分辨率为主 | 未接入视频处理流水线 |
| 拍摄效果与音效 | 拍照反馈 | 没有统一映射到视频录制 |
| 显影瞬间捕捉 | 拍照后冻结/反相帧替换照片 | 用户已确认照片功能成功；它不是视频滤镜，必须保留原行为 |
| AAC 音轨 / MP4 封装 | 视频录制本身 | 编码与 muxer 代码已构建；设备音画同步和长录未测 |

## 4. 主题与毛玻璃完成度

**已完成的是需求记录和设计研究，不是主题代码。**

未完成项目：
- 黑色繁复主题：没有运行时重做。
- 白色繁复主题：没有运行时重做。
- 极简黑色主题：没有运行时重做。
- 新增无框主题：没有移除白色取景角框和外框。
- 两个右侧面板（编辑面板、设置功能网格）：仍是原版外观，没有真正采样相机画面并动态漫射的毛玻璃。
- 设置里的主题选择入口：尚未添加。已有的照片/录像模式选择器是另一个功能，不是主题选择器。
- 设置橙色强调色：尚未替换；补丁代码仍有 `ORANGE = 0xFFFF8A3D` 的旧色值。
- 开关、滑块的可中断弹性动画：尚未实现。
- 原按钮坐标、图标、触控热区：本轮没有改动；这是保持原状，不是完成新主题。

### 4.1 自己的 Adaptive-Frosted-Glass 仓库是否真正用上

主研究仓库：  
https://github.com/q15040934511-commits/Adaptive-Frosted-Glass

本次复核读到的重点包括：
- `PRIVATE_LAB_MEMORY.md`：项目方向、输入优先原则、GlassLightField 和研究交接约束。
- `android/BACKDROP_CAPTURE.md`、`android/IMPLEMENTATION_BLUEPRINT.md`：普通 View、SurfaceView、TextureView、Camera 预览输入差异；RenderEffect 自身模糊不能冒充 backdrop capture。
- `algorithms/BLUR_ALGORITHMS.md`、`algorithms/ADAPTIVE_SURFACE.md`、`materials/MATERIAL_EVALUATION.md`：漫射算法、环境响应和材质评价方法。
- `references/REFERENCE_DEEP_DIVE.md`、`docs/DEVELOPMENT_MEMORY.md`：Haze、Backdrop、Telegram、liquid-glass-react 源码研究线。

主题设计文档此前把 Haze 2.2.0 写成最新版本，这个信息已过时。Haze 官方 changelog 显示 2.3.0 于 2026-12-16 发布；因此 2.2.0 应保留为历史研究快照，当前版本对照必须加入 2.3.0。官方 changelog：https://github.com/chrisbanes/haze/blob/main/CHANGELOG.md

对 Hassle Kam 现有 UI 的初步适配判断：
- 原应用是自定义 ViewGroup + TextureView，不是 Compose。
- BlurView 4.0.0 是较接近现有 View 架构的基线候选；其 README 说明 TextureView 模糊仅 API 31+，因此本项目 minSdk 29 的 API 29–30 必须有兼容 fallback。README：https://github.com/Dimezis/BlurView
- Haze 2.3.0 与 Backdrop 2.0.2 都主要是 Compose/Compose Multiplatform 效果体系，不能当作旧 View 面板的直接替换组件。
- Telegram Android 的 GlassEngine / capture source 适合作为多玻璃区域采集、缓存和失效管理的架构参考。
- 最终材质应以用户自己的 Adaptive Frosted Glass 研究为主：先证明 TextureView 相机画面能稳定采样，再调 Diffusion、Tint、Noise、Edge/Rim 和环境响应。不能在背景输入还没验证前就宣布某个库是“最终最佳”。

### 4.2 “三种面板形态”名称仍未确认

当前自己的研究仓库并没有找到一个明确命名、且与用户截图右侧面板一一对应的“三种形态”列表：
- Haze 的 Blur Materials 是多个厚度档位，不等于三种面板设计。
- Backdrop 的 Blur 与 Glass 是效果家族，不等于三种面板形态。
- Telegram 的 capture source 类型也不等于用户要的主题数量。
- 当前“基础磨砂 / 自适应磨砂 / 精细边缘磨砂”只能作为待比较候选，不能写成用户已经确认的名称。

## 5. 三轮审查和三个子代理要求

- 已按原版 Smali/反射调用、Camera2 状态/闪光灯、FPS/编码与 UI/材质三个视角做内部交叉复核。
- 当前工具环境没有独立子代理启动/委派能力，因此没有真实启动三个独立子代理，也没有三个外部 reviewer 的签字报告。
- `docs/THREE_PASS_CROSS_REVIEW.md` 已诚实记录限制。此要求不能标记为“由三个子代理完成”。
- CI 通过不等于独立代码审查；内部三视角复核也不等于设备验收。

## 6. 下一阶段建议顺序

### P0：先封闭录像链路
1. 给 `CameraVideoSession` 增加真正的视频 tap-to-focus：在普通录像 Session 对当前 preview + encoder targets 发一次 AF_TRIGGER_START，再恢复 repeating；保留原 tap-focus 状态，不能被 CONTINUOUS_VIDEO 无条件覆盖。
2. 给 Torch 增加 CaptureResult 回读与明确的视频 UI 状态；检查 mode 0/1/2 在开始、录制中、停止、异常和切后台时的转换。
3. 将 `CameraSessionSupportProbe` 接入实际选档流程，在 encoderSurface 已准备后检查 preview + encoder 的 SessionConfiguration；记录“不支持”的具体原因。
4. 保存并恢复 SurfaceTexture 原始 buffer size，测试照片预览比例和几何是否恢复。
5. 增加 `MediaExtractor` 最终 MP4 独立核验，明确区分 sensor FPS、muxer sample FPS 和 file track FPS。
6. 增加 `CameraFpsPolicy` / `chooseProfile` / request bridge / Torch 状态相关测试；对手动快门超过帧预算提供限制或提示。
7. 真机测试 1080p60、4K30、zoom、EV、shutter、ISO、MF、tap focus、WB、Torch、EIS、audio sync、快速启停、1/5/15 分钟录制和温度变化。

### P1：主题材质可行性原型
1. 先搭一个只测试真实 TextureView camera backdrop 的小实验，不动原按钮。
2. 以 BlurView 4.0.0 做 API 31+ View 路线基线，同时测试 API 29–30 fallback；对比用户自己的 Adaptive-Frosted-Glass 漫射算法。
3. 研究 Telegram capture/region cache 管理，测背景采样延迟、帧率损失、GPU 时间和内存。
4. 选定材质后才重做两个右侧面板，再实现四套主题、设置入口、颜色和弹性控件。
5. 所有主题必须经过原按钮坐标、图标、触控热区和相机预览几何的截图/自动化差分验收。

## 7. 明确不能写成已完成的事项

- 没有任何新的真机录像控制验收。
- 没有证明设备可持续输出真正 1080p60 或固定 4K30。
- 没有独立 MediaExtractor 文件核验。
- 没有证实 Torch 的物理开关状态与 UI 状态一致。
- 没有实现 tap-to-focus 的 AF_TRIGGER_START。
- 没有实现 OIS。
- 没有显式恢复原始 TextureView buffer size。
- 没有完成四套毛玻璃主题或主题设置入口。
- 没有真正启动三个独立子代理。


## 8. 2026-12-21 后续代码落地补充

本节记录本轮从缺口清单实际落地的代码，不将 CI 未完成的项目提前标记为构建成功：

| 修改 | 文件 | 代码作用 |
|---|---|---|
| 录像单次触屏对焦 | `CameraVideoSession.kt`、`VideoRecordingController.kt`、Smali build hook | 利用原 `focusAt()` 更新的 AF/AE 区域，向当前录像 Session 发一次 AF_TRIGGER_START |
| 闪光状态读取 | `CameraVideoSession.kt`、`VideoRecordingController.kt` | 从 CaptureResult 读取 FLASH_STATE 并转发到补丁层日志 |
| 双输出能力探测 | `VideoRecordingController.kt`、`CameraSessionSupportProbe.kt`、build DEX copy list | Encoder Surface 准备后调用 isSessionConfigurationSupported |
| MP4 最终文件重读 | `VideoFileVerifier.kt`、`VideoRecordingController.kt` | muxer stop 后以 MediaExtractor 独立读取视频轨道 PTS、样本数、尺寸与平均帧率 |
| 预览尺寸恢复 | `VideoPatchApplication.kt` | 录制前缓存原 CameraController.previewSize，照片相机会话恢复前重设 SurfaceTexture buffer |
| 四主题运行时 | `CameraThemePolicy.kt`、`AdaptiveFrostedPanelDrawable.kt`、`VideoPatchApplication.kt` | 四主题选择、共享 TextureView 动态采样、模糊、Tint、设置与可识别右侧面板换肤 |
| 触控动画 | `VideoPatchApplication.kt` | 分段选择器使用阻尼弹性 settle 曲线，允许连续中断 |
| LUT | `docs/LUT_CURATED_CATALOG.md` | 实际可下载 `.cube` 资源与适用主题清单 |

最新构建请查看 GitHub Actions 分支历史；若有编译失败，应先按 job log 修复再发布。旧版发行版的删除由 `publish-camera-replacement.yml` 在新 APK 成功生成并校验后执行。


## 9. 本地优先执行后的最新修订（2026-12-21）

- `AdaptiveFrostedPanelDrawable.kt`：低分辨率 blur 已移出主线程；单线程 Executor + AtomicBoolean 只允许一个 blur 任务在途；generation token 丢弃暂停或 TextureView 重建前的陈旧计算结果。
- `VideoPatchApplication.kt`：主题 panel root 扩大到任意 View，避免 DrawerView 不是 ViewGroup 时漏接；CameraLayout 根背景随主题切换；白色日间设置不再保留两张固定黑色录像规格卡。
- `FrameOverlayView` 已在原版 CameraLayout 字段中确认，borderless 主题按该类名隐藏框线装饰。
- 本地策略断言 11/11 通过；玻璃 Drawable 核心 Kotlin 代码使用最小 Android API stub 编译通过；原 focusAt Smali hook 静态匹配检查通过。
- 完整 Android APK 构建仍受本地没有 Gradle/Android SDK/android.jar/Apktool 阻塞；不得将上述本地纯 JVM/stub 检查说成 APK 构建成功。
- 用户要求以后本地优先；自动发布删除工作流已移除，后续只在本地确有构建条件时打包。发行版中出现的 3 条新预发行记录是此前自动 workflow 已运行造成的中间产物，并不完全对应当前 branch HEAD。
- 详细本地环境和验证明细见 `docs/LOCAL_BUILD_STATUS.md`。

