# 技术检查记录

## 第一阶段：相机生命周期与资源管理

- CameraLifecycleCoordinator.kt 统一管理 CameraDevice 打开、照片预览、录像启动/停止和关闭。
- 接入 CameraDevice 的 onDisconnected、onError、onClosed。
- 通过打开代次标识过滤旧设备延迟回调。
- 照片/录像模式切换前关闭旧 Session 和 ImageReader。
- 宿主页面停止时关闭相机；恢复请求等待异步关闭完成后重新打开。
- Session 关闭回调幂等化，支持重复关闭和多个等待回调。
- 显式检查 CAMERA 权限；AAC 启动前显式检查 RECORD_AUDIO 权限。
- 照片与录像目标文件使用原子占位，只清理当前流程创建的文件。
- 录像准备成功后立即将 recorder 登记到控制器，避免 Session 构造失败时资源无人管理。
- 录像启动被拒绝时，等 Camera2 Session 的关闭回调到达后再释放编码器 Surface。
- Camera2 stopRepeating 增加超时回退关闭路径。

## 第三阶段：照片质量源码

- 选择 Camera2 公布的最大 JPEG 或 RAW_SENSOR 输出尺寸。
- JPEG quality 设置 100，保存相机提供的 JPEG 数据，不进行二次 JPEG 压缩。
- 设备公开支持时启用高质量降噪、Edge、Hot Pixel 和 Shading 模式。
- RAW_SENSOR 使用 DngCreator 保存为 DNG；保留传感器原始数据路径。
- 前/后摄像头根据传感器方向与设备方向计算拍摄方向，写入 JPEG/DNG 元数据。
- 异步写文件；JPEG ImageReader 缓冲及时释放；DNG 写入完成前保留 ImageReader。
- 切换镜头或格式前先检查目标格式能力，不支持时不拆除现有预览。

## 第四阶段：H.264 + AAC 视频源码

- AacAudioCapture.kt：48kHz PCM16 麦克风输入、AAC-LC 编码、按 PCM 帧数生成音频 PTS。
- VideoRecorder.kt：H.264 与 AAC 共用一个 MediaMuxer；等待两条轨道格式就绪后开始封装；按各轨道时间戳写入样本。
- CameraVideoSession.kt：在设置视频 repeating request 前启动 AAC 输入；停止序列回调超时时关闭 Session。
- VideoRecordingController.kt：集中管理 AAC/H.264 启停和资源释放；麦克风权限拒绝时不启动录像。
- 正常停止顺序：Camera2 停止新帧 -> AudioRecord 停止并提交 AAC EOS -> H.264 EOS -> drain 两轨 -> MP4 封装 -> Camera2 Session 关闭 -> 释放编码器 Surface/codec。
- 失败/取消顺序：先让 Camera2 Session 释放编码器 Surface，再 abort 编码器并删除本次生成的临时 MP4。
- 音频 PTS 以 48kHz PCM 帧数递增；首批 PCM 通过 AudioRecord.getTimestamp 获取对应时钟锚点，Camera2 通过 CaptureCallback.onCaptureStarted 获取首帧锚点。
- Android 13 及以上：REALTIME 相机源的编码输出使用 SENSOR 时间基准并匹配 AudioTimestamp.TIMEBASE_BOOTTIME；UNKNOWN 源使用 MONOTONIC 时间基准并匹配 AudioTimestamp.TIMEBASE_MONOTONIC。
- Android 10–12：MediaCodec 输出走默认 MONOTONIC 时间基准；REALTIME 相机回调锚点通过 BOOTTIME 与 MONOTONIC 的当前偏移换算到同一时钟。
- 两条轨道以共同 origin 计算 PTS，并在 muxer 写入前分别保证轨道内时间戳严格递增。该设计尚未在目标设备上测量真实音画偏差和长期漂移。

## Android 应用源码

- 新增 app/ Android Application 模块。
- 新增 Manifest：声明 CAMERA、RECORD_AUDIO 和 Launcher Activity。
- 新增原生 MainActivity.kt：TextureView 预览、拍照、JPEG/RAW 切换、镜头切换、1080p60 带 AAC 录像、权限申请和 MediaStore 保存。
- 新增 PhotoMediaStorePublisher.kt，将完成的 JPEG/DNG 照片发布到 Pictures/Hassle Kam；发布失败时保留应用私有源文件供恢复。
- TextureView 销毁回调返回 false，Activity 在 Camera2 Session 关闭后再释放 SurfaceTexture，遵循 Android SurfaceTextureListener 的所有权约定。
- 应用模块直接编译 prototype/ 共享源码。
- GitHub Actions 已扩展为编译 app、运行 lint 并执行 app:assembleDebug。CI 不上传 APK Artifact。

## 单元测试

- CameraPhotoQualityPolicyTest.kt：4 项方向计算与非法输入测试。
- CameraPreviewFpsMonitorTest.kt：3 项传感器时间戳统计测试。
- AacTimestampPolicyTest.kt：5 项测试覆盖 PCM 时间换算、音频先启动、相机先启动、REALTIME 到 MONOTONIC 换算和非法输入。
- CameraSessionStartGateTest.kt：新增 4 项测试，覆盖 start/close 顺序门控、重复关闭和关闭后拒绝启动。
- 当前纯 JVM 单元测试共 16 项。

## 既有自动构建记录

- GitHub Actions：`50616472774`
- 应用源码提交：`87350d81279f8869bbbd8d0e507029c6e9ba25a2`
- Kotlin 共享源码与 Android app 编译、16 项 JVM 单元测试、Lint、app:assembleDebug：成功。
- [查看既有成功构建](https://github.com/q15040934511-commits/ha-su-/actions/runs/50616472774)。

## 2026-12-20：原版 6.2 录像控制链复审与主题需求归档

### 用户真机反馈
- “显影瞬间捕捉”成功，必须保留。
- 录像期间变焦和曝光不可调节。
- 视频达不到 60fps。
- 录像期间闪光灯表现不稳定，需先定义 OFF / PHOTO AUTO / TORCH 三种语义并联动新 Session。

### 原版源码已核对
- 原版 CameraController.applyCommon(builder) 写入 AF/MF、手动 AE、快门、ISO、EV、WB、AF/AE meter regions、FLASH_MODE。
- 原版 CameraController.applyZoom(builder) 写 CONTROL_ZOOM_RATIO 或 SCALER_CROP_REGION。
- 原版 updatePreview() 在旧 CameraCaptureSession 不存在时直接返回；录像切换后旧 Session 已关闭。
- 原版 setZoom、setEv、setParams、focusAt、applyFlashMode 都在相机 Handler 上更新原控制器状态并尝试更新旧 Session。
- 原版 flashMode：0=关闭；1=照片闪光脉冲（由 flashPulse 控制）；2=持续 Torch。新录像 Session 不迁移这些值。

### 新录像代码已核对
- VideoPatchApplication.beginRecording() 关闭照片 Session，然后新建 VideoRecordingController。
- CameraVideoSession.startRepeating() 创建 TEMPLATE_RECORD request，目标为预览和编码器 Surface。
- 新 request 默认 AE ON、AWB AUTO、continuous AF、FPS 和 EIS，没有读取原版 controls、zoom 或 flash mode。
- chooseProfile() 可接受 upper=60 的非固定 range，可能把 30–60 显示为 60。
- CameraPreviewFpsMonitor 测的是 Camera2 SENSOR_TIMESTAMP，不是 MP4 编码样本。
- MediaFormat.KEY_FRAME_RATE 是编码目标，不是实际文件帧率证明。
- CameraFpsPolicy.kt 已存在，但当前录像 profile 选择没有真正使用它，形成“策略代码存在但运行路径未连接”。

### 本轮代码状态
- 本轮新增并提交四份文档：PROJECT_MASTER_BRIEF、VIDEO_RECORDING_CONTROL_AUDIT、THEME_AND_GLASS_DESIGN_SPEC、THREE_PASS_CROSS_REVIEW。
- 本轮没有修改 Camera2 / Kotlin / Smali 运行代码。
- 本轮尚未触发新的 APK build；目前的构建基线仍是用户已安装测试的旧 APK。
- 本轮没有对用户手机执行任何远程/自动化测试。
- 三轮审核是三个独立的内部审查视角；当前工具没有真实子代理启动能力，未假称已启动三个独立子人。

### 必须执行的下一步
1. 在原 CameraController.updatePreview() 的旧 Session 空值返回之前插入一个无副作用 hook，通知 VideoPatchApplication 当前原控制状态已变更。
2. 将原控制器作为对象传给 VideoRecordingController / CameraVideoSession；在同一 Camera Handler 上对新 TEMPLATE_RECORD builder 安全复用原 applyCommon() 和 applyZoom()。
3. 录像 request 中把 PHOTO AUTO/flashPulse 与 Torch 明确分离：mode 0/1 -> OFF；mode 2 -> TORCH（仅设备支持时）。
4. 录像中 controls 改变时仅重新提交当前 repeating request，不重建 Session，不释放 Encoder Surface。
5. normal recording 的帧率只接受 exact [target,target] 范围；同时检查 SurfaceTexture 预览输出和 MediaCodec 编码输出最短帧间隔；不要用 high-speed fallback 冒充普通 60fps。
6. 在 VideoRecorder 中统计编码视频样本数量、首末 PTS 和间隔分位数；不能用 CameraPreviewFpsMonitor 代替 MP4 fps。
7. 增加 JVM tests：FlashMode mapping、FPS exact-range、双输出帧时长、录像请求状态映射、更新请求和 stop/close 的并发门控。
8. 先 GitHub Actions 编译/签名验证，通过后才给用户新 APK；再让用户真机测试 zoom/EV/focus/MF/WB/flash/Torch/60fps/EIS。
9. 视频控制稳定后再开始 UI 背景捕获原型和四主题的 View-based 实现。

## 最终设备验收
源码、JVM tests、Android Lint、APK build 和真机验收分别报告。任何未在目标设备实测的音画偏差、60fps、闪光灯状态、EIS/OIS 和玻璃动态效果都要写明“未验证”。

## 2026-12-20：录像修复提交与跨对话交接更新

### 运行代码提交
1. 39b42a51e606ccd3b5b4ecd045ec6f2139b9ee82：原相机控制状态桥接与录像闪光灯语义。
2. 43eb916334ff7c3d588ac38fe5d63188d02c2efe：严格帧率策略、多输出最短帧间隔检查、MP4 样本 PTS 统计。
3. 10b0c5a0daf12a790d3f75bad139ddee7c3890c8：修正 4K30 上限为 30 的可变范围兼容。
4. 12ca97ea80aa04522c1f2473545b3d9bd1b72723：更新 APK 构建说明，并把当前功能分支加入 Kotlin/JVM/Android Lint 验证工作流。

### 文件级变化、代码代表什么、为什么修改

| 文件 | 本轮修改 | 代表什么 / 修改原因 |
|---|---|---|
| prototype/CameraVideoSession.kt | 接收 originalCameraController；反射调用原版 applyCommon/applyZoom；增加 updateOriginalControls；Flash mode 0/1 -> OFF，mode 2 -> TORCH | 让原照片控制逻辑进入录像 request；更新同一 Session，不释放编码 Surface |
| prototype/VideoRecordingController.kt | 透传原相机控制器；增加 controls update 转发；保存最终编码统计 | 作为录像状态机与 Camera2 Session/编码器之间的控制桥 |
| video-patch/VideoPatchApplication.kt | 静态 bridge、当前控制器身份判定、严格 profile 选择、预览 buffer 尺寸、Sensor/MP4 FPS 分开显示 | 将原 UI 更新连接到新录像 Session；拒绝不合规格的帧率组合 |
| prototype/CameraFpsPolicy.kt | 支持 target FPS，选择 SurfaceTexture 预览尺寸并检查最短帧时长 | 预览输出也约束 Camera2 同时输出组合，不能只检查编码器 |
| prototype/VideoControlPolicy.kt（新增） | Flash、exact FPS、capped FPS、输出时长与 PTS FPS 纯策略 | 抽离可单测的判断逻辑 |
| prototype/VideoRecorder.kt | 对成功写入 muxer 的 H.264 sample 统计 PTS、sample count、有效 FPS、P50/P95 和长间隔 | 最终 MP4 真实帧率要来自实际文件样本 |
| prototype-compile/.../VideoControlPolicyTest.kt（新增） | 闪光灯、帧率范围、输出时长与 PTS 算法测试 | 防止 AUTO 变 Torch、[30,60] 冒充固定 60 |
| build-hasslekam-62-video.yml | helper DEX 编译与原 CameraController.updatePreview Smali hook | 原 UI 参数变化要通知活动录像 Session |
| prototype-compile.yml | 当前 feature branch 加入 push 验证 | 确保新分支也执行 compile/tests/lint/assemble |

### 原版 6.2 方法签名复核
- 原版 Smali 存在 applyCommon(CaptureRequest.Builder)、applyZoom(CaptureRequest.Builder)、getFlashMode()I 和 updatePreview()V；当前 Kotlin 反射名称/参数与原版一致。
- updatePreview hook 位于 previewBuilder/session 空值判断之前。
- 这证明方法名、参数和插入位置匹配原版 APK；反射真实运行和 HAL 接受状态仍需目标手机验证。

### 三次原版 APK 构建
| GitHub Actions run | 对应改动 | 结果 |
|---|---|---|
| 50644831644 | 控制桥接与闪光灯 | success |
| 50645386365 | 严格帧率、多输出预览选择、MP4 PTS | success |
| 50645550278 | 4K30 upper=30 兼容边界 | success |
- 最新已构建 APK Artifact ID：17373119579。
- Artifact 页面：https://github.com/q15040934511-commits/ha-su-/actions/runs/50645550278/artifacts/17373119579。
- APK 大小 8,152,246 bytes；SHA-256 329a6986106909108ba466b6e5541df04e9f54461caed911d8a9972bad652c45。
- 包名 com.xpanmode.app.cn.video，可与原版并存。

### 最新 CI 验证状态（commit 12ca97ea 触发）
- run 50646250156：Android Camera Source Build；待确认 Kotlin compile、JVM tests、Lint 与 debug assemble 最终结果。
- run 50646250058：更新说明后的原版 APK build；待确认最终结果。
- run 50646250050：原版 UI 渲染细节检查，success。
- queued/in_progress 不能写成通过；下一对话必须重新读取结果。

### 当前明确未完成
- 没有在用户手机测试新 APK。
- 触屏 focusAt 的单次 AF_TRIGGER_START 还未迁移到新 Session；目前只同步 AF/AE 区域并采用 CONTINUOUS_VIDEO（如设备支持）。
- 变焦、EV、手动快门/ISO、MF、WB、Torch 的画面效果和状态恢复仍待真机确认。
- 1080p60、4K30 的真实 Sensor FPS 与 MP4 FPS 已有独立统计，但目标机实际值未知，尚未外部抽取 MP4 核对。
- EIS request/result 可读但防抖画面未验证；OIS 没有独立实现。
- 音画时间线有代码策略，但目标手机偏差和长时间漂移未测。
- 本轮没有改 CameraLayout、DrawerView、PalettePanel、主题 Drawable/颜色/布局；没有集成毛玻璃库。

### 新对话第一步
先确认 run 50646250156 和 50646250058；若 build 通过，再安装最新 APK 做真机测试。若控制失败，根据日志区分 setter、Smali hook、反射、CaptureResult 和画面效果，做小范围修复，不要直接重写整个相机 UI。
## 最终构建状态复核（2026-12-20，最新）

- Kotlin / Camera 源码验证 run 50646250156：success。Compile、16+ JVM unit tests（含新增 VideoControlPolicyTest）、Android Lint、app Debug APK assemble 全部成功。
- 最终说明版原版 6.2 APK run 50646931941：success。精确中文 6.2 base APK 下载/校验、patch helper DEX 编译、原 APK Smali patch、APK rebuild、build notes、installable artifact 上传均成功。
- 最终 Actions Artifact ID：17374312028。
- Artifact URL：https://github.com/q15040934511-commits/ha-su-/actions/runs/50646931941/artifacts/17374312028。
- 最终 APK SHA-256：fee5321ed8d352a5cf19e07a9c47bd46c8e74aead9f37d89b0a37d739270a7dc。
- APK 体积：8,152,246 bytes；包名 com.xpanmode.app.cn.video。
- 最新说明已准确写明：1080p60 必须 [60,60]；4K30 优先 [30,30]，若只有 [15,30] 等 upper=30 的范围，实际 AE 帧率可能低于 30，不再称为固定 30。
- 构建通过是代码/DEX/Smali/签名和 ZIP 完整性证据；仍未在用户手机安装并验收。