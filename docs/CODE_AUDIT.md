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

**修复：** 先将已 prepare 的 recorder 登记到控制器，再构造 Camera2 Session。任何后续异常都能从控制器状态中找到资源并回收。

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

旧流程只有在替换 Session 时才发现目标镜头不支持 RAW。

**修复：** 在协调器及应用镜头切换入口预先检查目标格式能力；不支持时保留当前照片预览，不切换到失效状态。

### 10. SurfaceTexture 销毁时的所有权与释放时机冲突

旧版回调返回值与“相机关闭后由 Activity 释放 Texture”策略不一致，可能出现框架提前释放或重复释放。

**修复：** SurfaceTexture 销毁回调返回 false，明确由 Activity 继续持有并负责释放；Activity 暂存 Texture，等 Camera2 Session 完全关闭后再统一释放 Surface 和 SurfaceTexture。

### 11. AAC 与 Camera2 的媒体时间戳不能各自独立归零

旧版音频按 PCM 帧计时、视频轨道单独把首个编码 PTS 归零。两条轨道即使都从 0 开始，也不能反映麦克风实际启动和相机第一帧之间的真实偏移。

**修复：** AudioRecord 首批 PCM 通过 AudioTimestamp 取得锚点；Camera2 通过 onCaptureStarted 取得首帧锚点。两者按相机时间戳源选择共同的 BOOTTIME / MONOTONIC 时钟域，再计算音频与视频在 MP4 中各自的起始偏移。Android 13+ 显式配置 SENSOR 或 MONOTONIC output timestamp base；Android 10–12 对 REALTIME 相机回调使用 BOOTTIME 到 MONOTONIC 的偏移换算。

**边界：** 共同时间基准和 PTS 算法已有源码及 JVM 测试，但真实麦克风/相机固定延迟、编码器 priming 和长时间漂移仍需要目标设备实测。
## 当前 Android 工程结构

- app/ 是 Android Application 模块，包含应用 Manifest、CAMERA/RECORD_AUDIO 权限声明、原生 MainActivity 与预览/拍照/录像按钮。
- PhotoMediaStorePublisher 将已拍摄 JPEG/DNG 放入 Pictures/Hassle Kam；VideoMediaStorePublisher 将完成 MP4 放入 Movies/Hassle Kam。
- app/build.gradle.kts 直接编译共享的 prototype/ 源码，避免维护两份核心实现。
- prototype-compile/ 继续独立编译核心模块并运行纯 JVM 单元测试。
- CI 执行两个模块的 Kotlin 编译、Lint 和 app:assembleDebug。CI 会构建 Debug APK，但当前工作流不上传 APK Artifact。

## 尚未宣称完成的内容

- AAC 音画同步偏差尚未在目标设备上测量。
- AAC 输入、H.264 输出、MP4 播放完整性和不同播放器兼容性尚未做真机验收。
- 暂停/恢复录像、录像中拍照、码率档位与长时存储空间处理尚未接入。
- 应用的 Activity/TextureView 生命周期和镜头切换代码已进入工程，但仍需目标设备做完整用户流程验收。
- 未完成的真机验证不以 CI 通过替代。
