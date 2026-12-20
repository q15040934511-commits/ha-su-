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
