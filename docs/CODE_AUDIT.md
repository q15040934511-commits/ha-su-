# 代码冲突审计与修复记录

## 审计范围

本次交叉检查覆盖：

- CameraDevice 与照片/录像 CameraCaptureSession 的生命周期。
- MediaCodec、AudioRecord、MediaMuxer 和 Surface 的资源所有权。
- 照片与录像模式切换、前后台恢复和相机镜头切换。
- AAC/H.264 两条编码轨道的启动、停止、时间戳和 MP4 写入。
- Android Application 模块与共享 Camera2 源码的工程关系。

## 已发现并修复的冲突

### 1. 录像启动被拒绝时，编码器 Surface 可能提前释放
旧流程在 Camera2 Session 已创建、但控制器状态变更导致启动被拒绝时，同时调用 session.close() 和 recorder.abort()。两个操作并行，可能在 Camera2 仍持有编码器 Surface 时释放该 Surface。

**修复：** 先请求 Camera2 Session 关闭，只在 onClosed 完成回调后执行编码器 abort。

### 2. 编码器准备成功但 Session 构造失败时，资源可能脱离控制器
旧流程在构造 CameraVideoSession 后才将 VideoRecorder 保存到控制器字段。如果编码器 prepare 成功后，Session 构造抛异常，统一 fail 流程可能找不到该 recorder。

**修复：** 先将已 prepare 的 recorder 登记到控制器，再构造 Camera2 Session。任何后续异常都能从控制器状态中找到资源。

### 3. abort 可能保留不完整或失败的临时 MP4
旧版 abort 用 recordingFinished 推断是否保留文件。异常路径可能留下不可播放的临时文件。

**修复：** 正常结束走 releaseAfterSessionClosed() 保留完成文件；abort 专门用于失败/取消，始终删除 recorder 自己原子创建的临时文件。

### 4. AAC 与 H.264 不能分别启动两个 muxer
如果音频和视频使用不同的 muxer，最终无法在一个 MP4 中得到同步的两个媒体轨道。

**修复：** H.264 和 AAC 共用一个 MediaMuxer 和一个 drain worker。等待两个编码器都返回输出格式后才启动 muxer；在两种格式都到达前缓存编码样本，随后按时间戳顺序写入各自轨道。

### 5. 音频和视频开始/停止时序容易错开
如果麦克风在 UI 回调之后才启动，或视频 EOS 先于 AAC EOS，可能引入无谓的起止偏差或截断音频尾部。

**修复：** 麦克风在 Camera2 提交 repeating request 前启动；停止录像时先停止 AudioRecord 并向 AAC 编码器提交 EOS，再通知视频编码器 EOS，最后等待两条轨道结束和 MP4 封装完成。

**精度边界：** 音频时间戳由 48kHz PCM 帧数换算，视频时间戳以编码输出首帧归零。这形成统一的零起点媒体时间线，但不是设备实测后的硬件级同步证明。麦克风启动延迟、传感器时间源与音频采样时钟偏差仍需最终真机验收。

### 6. 麦克风停止时阻塞读取会拖慢 EOS
旧流程先等待读取线程结束，超时后才停止 AudioRecord。处于 READ_BLOCKING 的线程可能因此多等一段时间。

**修复：** stop 请求到来时先调用 AudioRecord.stop() 解开阻塞读取，再等待捕获线程提交 AAC EOS。

### 7. AudioRecord 权限检查与静态检查不一致
**修复：** Activity、生命周期协调器、录像控制器和 AAC 输入模块均有 RECORD_AUDIO 检查；AAC 类对已执行运行时权限校验的构造路径增加 Lint 标注。实际权限拒绝仍会作为启动错误返回，不会绕过系统权限。

### 8. Camera2 stopRepeating 回调可能迟迟不到
**修复：** 增加停止序列超时保护；超时后关闭 CameraCaptureSession，使用 onClosed 作为后续收尾入口，避免控制器无限等待序列回调。

### 9. RAW 格式不支持时可能先拆掉正常预览
**修复：** 在协调器及应用镜头切换入口预先检查目标格式能力；不支持时保留当前照片预览，不切换到失效状态。

### 10. SurfaceTexture 销毁时的所有权与释放时机冲突
**修复：** SurfaceTexture 销毁回调返回 false，明确由 Activity 继续持有并负责释放；Activity 暂存 Texture，等 Camera2 Session 完全关闭后再统一释放 Surface 和 SurfaceTexture。

### 11. AAC 与 Camera2 的媒体时间戳不能各自独立归零
**修复：** AudioRecord 首批 PCM 通过 AudioTimestamp 取得锚点；Camera2 通过 onCaptureStarted 取得首帧锚点。两者按相机时间戳源选择共同的 BOOTTIME / MONOTONIC 时钟域，再计算音频与视频在 MP4 中各自的起始偏移。Android 13+ 显式配置 SENSOR 或 MONOTONIC output timestamp base；Android 10–12 对 REALTIME 相机回调使用 BOOTTIME 到 MONOTONIC 的偏移换算。

**边界：** 共同时间基准和 PTS 算法已有源码及 JVM 测试，但真实麦克风/相机固定延迟、编码器 priming 和长时间漂移仍需要目标设备实测。

## 当前 Android 工程结构
- app/ 是单独的 Android Application 最小验证模块。
- prototype/ 是可复用 Camera2/编码源码。
- prototype-compile/ 提供独立编译与 JVM tests。
- 原版 Hassle Kam 6.2 录像补丁由 video-patch/ 与 Actions Smali patch workflow 构建。

## 尚未宣称完成的内容
- AAC 音画同步偏差尚未在目标设备上测量。
- AAC 输入、H.264 输出、MP4 播放完整性和不同播放器兼容性尚未做真机验收。
- 暂停/恢复录像、录像中拍照、码率档位与长时存储空间处理仍未完成。
- 原版相机真实 Camera2 行为须在设备验收。

## 第二轮生命周期复审与修复（2026-12-20）

### 12. 录像会话可能在关闭回调之后才被排队启动
**问题：** 录像控制器先登记 CameraVideoSession，之后才调用 start()。如果取消/关闭恰好发生在中间，close() 可能先在 cameraHandler 上完成，而后到达的 start() 仍有机会创建 Camera2 会话。

**修复：** 新增 CameraSessionStartGate。start、close 与关闭完成在 Camera Handler 队列上仲裁；关闭一旦登记，后续启动永久被拒绝。录像控制器还把 PREPARING 状态检查、VideoRecorder.start() 和 CameraVideoSession.start() 放入同一个状态锁内。

### 13. 编码器 abort 失败后可能被错误标记为 IDLE 并丢失资源引用
**修复：** abort 失败时保留 recorder 和输出文件所有权，维持 ERROR 状态并开放 retryCleanup()；协调器自动重试一次。

### 14. 视频方向提示未结合摄像头传感器方向
**修复：** 录像入口复用 CameraPhotoQualityPolicy.computeCaptureOrientation()，结合传感器方向、屏幕方向和镜头朝向生成 orientationHint。

### 回归测试边界
- CameraSessionStartGateTest.kt 的 4 个用例覆盖关闭/启动竞态。
- 既有 CI run 50616472774：Kotlin 编译、16 项 JVM tests、Lint、app:assembleDebug 全部成功。
- 这些测试没有在真实 Camera2 HAL 上触发回调竞态。

## 第三轮复核：录像控制与用户新需求（2026-12-20）

### 15. 原相机的控制请求与录像请求分离
**根因：** 原版 CameraController.updatePreview() 只将原 previewBuilder 的状态提交给原 session；原 session 在 beginRecording() 中被关闭。新 CameraVideoSession 则创建独立 TEMPLATE_RECORD builder，没有从原控制器读取 zoom、EV、CamParams、WB、AF/AE regions 或 flashMode。

**用户可见后果：**
- 变焦阶梯和双指缩放只更新旧 controller，不改变录像 request。
- EV 修改仍写到旧 controller，录像 request 没应用 EV。
- 快门/ISO/MF/WB 仍只更新照片 builder。
- focusAt 更新的 AF/AE region 没有进入录像 request，触发请求仍指向旧 session。
- Flash OFF / Photo AUTO pulse / Torch 状态也没有复制到录像 request。

**建议修复：** 在旧 updatePreview() 的 session 空值判断之前调用一个空闲安全 hook；录像期间由 CameraVideoSession 在 Camera Handler 上用原版 applyCommon(builder) 和 applyZoom(builder) 构建新的 recording request，并只更新 repeating request，不重建 CameraCaptureSession。必须覆盖 PHOTO AUTO pulse：录像时映射 OFF；仅 mode 2 映射持续 Torch；mode 0 维持 OFF。

本建议尚未被写入运行代码，本轮源码修改状态仍为“未修改”。

### 16. 固定帧率与多输出组合
**问题：** chooseProfile() 允许 upper==60 的范围作为目标 60；[30,60] 不是固定 60。CameraFpsPolicy.kt 已存在但当前 profile path 没有连接。仅检查 MediaCodec 的最短帧时长不够，Preview SurfaceTexture 和 Encoder Surface 两个输出的组合也会约束有效帧率。

**建议修复：** 普通录像只接受 exact [target,target] FPS range；检查 Preview SurfaceTexture size/duration 与 MediaCodec output size/duration；不足时明确拒绝固定 60，而不是用非固定范围冒充。CaptureResult.SENSOR_TIMESTAMP 和 MP4 编码样本 PTS 分开计数。

### 17. 闪光灯的录像状态模型
**原版状态：**
- 0 = OFF；
- 1 = PHOTO AUTO / 单次闪光脉冲，脉冲时由 flashPulse 控制；
- 2 = 持续 Torch。

**新录像请求当前状态：** 未复制原版 flashMode / flashPulse，录像开始后旧 UI 仍更新被关闭的 session。当前用户已报告闪光灯行为异常，尚无逐项复现日志。

**建议修复：** 视频 request 显式采用 OFF / TORCH 两态；PHOTO AUTO 在录像中映射 OFF，防止照片 flashPulse 误变常亮；mode 2 映射 TORCH。结束/异常路径确保关闭 Torch 后再恢复照片模式的状态。

### 18. 主题和毛玻璃工程
本轮已检查两张用户截图、原版 CameraLayout 的 ViewGroup / TextureView 结构和用户自己的 Adaptive-Frosted-Glass 研究仓库。尚未更改 UI 运行代码，也未集成 BlurView/Haze/Backdrop。

## 当前分支补丁后的状态（2026-12-20）

旧审计章节保留为问题版基线；本节描述当前代码提交后的状态。

### 已改代码
1. prototype/CameraVideoSession.kt：接收原 CameraController；复用原 applyCommon/applyZoom；增加 live request update；录像 flash OFF/AUTO/TORCH 映射。
2. prototype/VideoRecordingController.kt：透传原 controller；增加 control update 和 encoded stats。
3. video-patch/VideoPatchApplication.kt：静态控制 bridge、活动实例身份检查、严格 profile 选择、预览尺寸设置、Sensor/MP4 FPS 分开显示。
4. prototype/CameraFpsPolicy.kt：预览 SurfaceTexture 的 FPS range/输出帧时长选择。
5. prototype/VideoControlPolicy.kt：纯策略函数及其测试。
6. prototype/VideoRecorder.kt：统计真正写入 MP4 的 H.264 samples 和 PTS。
7. build-hasslekam-62-video.yml：编译 helper 并将状态通知 hook 插入原 updatePreview。
8. prototype-compile.yml：当前 feature branch 也会执行 Kotlin compile、JVM tests、Android Lint 和 debug assemble。

### 原版入口已核对
- 原版 Smali 包含 applyCommon(CaptureRequest.Builder)、applyZoom(CaptureRequest.Builder)、getFlashMode()I 和 updatePreview()V。
- applyCommon/applyZoom 私有实例方法参数为 CaptureRequest.Builder；getFlashMode 为公开 int getter。
- updatePreview hook 位于 previewBuilder/session null checks 之前。
- 三次原版 APK build 成功证明 DEX 编译、Smali 修改、重打包和签名步骤可通过；仍不等同于手机运行时行为已验证。

### 尚未完成或未验证
- 反射在目标手机上的运行行为未知。
- touch focusAt 单次 AF_TRIGGER_START 未单独迁移。
- 录像中 zoom/EV/MF/shutter/ISO/WB 实际画面、Torch 物理行为和恢复状态需真机验证。
- EIS 防抖效果、OIS、音画偏差与长录制热稳态未验证。
- 外部解析最终 MP4 PTS 尚未完成。
- 本轮未修改任何 UI 主题、毛玻璃材质、按钮图标或布局。