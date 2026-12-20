# 研究结论校正与证据边界

## 为什么需要本次校正

此前初步方案把 APK 反编译观察与公开源码观察放在一起讨论，容易让人误以为两者属于同一版本。本文件将证据分层，后续以此为准。

## 一、两套材料不能直接等同

### 用户提供的 APK

用户此前提供的 APK 被称为 6.2。APK 是编译产物，DEX 反编译能显示类、方法和常量引用，但不能替代原始 Kotlin 源码，也不能单凭某个字段在 DEX 中出现就证明该参数已应用于持续预览请求。

### 上游公开源码

本轮读取的上游仓库为 `minhdat5122010-dev/XPAN-MODE.`。其 README 示例包含 Hassle Kam v5.1；默认分支快照的源码可见：
- `CameraController.createSession()`
- `CameraController.startPreview()`
- `LensRepository.previewSize()`
- `MainActivity.maybeOpen()`

当前快照的 `startPreview()` 使用 `TEMPLATE_PREVIEW` 并提交 repeating request，但没有设置 `CONTROL_AE_TARGET_FPS_RANGE`；创建 session 前也没有设置 FPS session parameters。当前 `previewSize()` 根据宽高限制、画幅比例和面积选择，没有使用最短帧间隔筛选。

因此，**“上游当前源码快照的预览流程未主动请求固定 60 FPS”** 是源码可支持的结论；不能自动推导成“用户的 6.2 APK 与该源码完全相同”。

## 二、关于帧率控制的准确理解

- `CONTROL_AE_TARGET_FPS_RANGE` 约束自动曝光算法可调整的帧率范围；它不是无条件的硬件帧率保证。
- Android 官方说明，实际最大帧率还取决于所有输出流中最大的最短帧间隔。
- 例如请求 `[60,60]`，但一个输出流的最短帧间隔为 33ms，最终仍可能被限制在约 30 FPS。
- Android 官方建议：如果希望 session 使用不同于模板默认值的 FPS range，应在创建会话前通过 `SessionConfiguration.setSessionParameters()` 提供。
- `getOutputMinFrameDuration()` 返回 0 时表示该设备未提供该项时长信息，不能将 0 当成“无限快”或“确定支持 60 FPS”。

## 三、关于录像架构的准确理解

推荐 `Camera2 -> Preview Surface + MediaCodec input Surface`，由 `MediaCodec` 输出压缩视频样本，再由 `MediaMuxer` 封装 MP4。

必须分别确认：
1. 当前镜头的 Camera2 输出流组合支持 Preview + Encoder Surface。
2. 编码器支持所选分辨率和帧率组合。
3. Camera HAL 的实际输出时间戳接近目标帧率。
4. 长时间录制时设备不会因温控而明显降帧。

只检查编码器支持 1080p60，不能证明 Camera2 也能持续给出 60 FPS；反过来也一样。

## 四、代码原型状态

已加入：
- `prototype/CameraFpsPolicy.kt`
- `prototype/VideoRecorder.kt`

代码经过多轮人工逻辑复核，并修正了录像 EOS 只发送一次、编码失败时释放资源及 Camera2 Session 关闭后才释放编码器 Surface 等问题。独立 Kotlin 原型已通过 GitHub Actions 的 `:prototype-compile:compileDebugKotlin` 编译任务（run `50607925369`，提交 `ea2b2540866c88ec594a1419ec34eba01ef6cb0`，日志 `BUILD SUCCESSFUL in 31s`）。该任务没有打包 APK。代码仍未集成进与用户 6.2 APK 对应的完整工程，也尚未通过 Android Lint 或真机测试，不能称为完整应用改造或可安装成品。

## 五、上游许可证边界

上游 README 说明项目用于个人 / 学习用途；本轮仓库树未发现 LICENSE 文件。没有明确许可证或作者授权时，不把上游源文件整体复制到本仓库，也不把衍生源码当作可公开再发布内容。继续开发前应获得明确授权或使用用户拥有权利的源代码工程。

## 六、官方 Android 文档

- CaptureRequest / AE FPS range：https://developer.android.com/reference/android/hardware/camera2/CaptureRequest
- StreamConfigurationMap / 最短帧间隔：https://developer.android.com/reference/android/hardware/camera2/params/StreamConfigurationMap
- SessionConfiguration / session parameters：https://developer.android.com/reference/android/hardware/camera2/params/SessionConfiguration
- MediaCodec / input Surface 与 EOS：https://developer.android.com/reference/android/media/MediaCodec
- MediaMuxer：https://developer.android.com/reference/android/media/MediaMuxer
- 编码器尺寸帧率能力：https://developer.android.com/reference/android/media/MediaCodecInfo.VideoCapabilities

## 七、当前结论

当前已完成的是：上游源码快照的关键路径审查、预览 FPS 选择策略原型、独立 Surface 编码录像原型、集成指南和研究日志。

尚未完成的是：取得可合法修改且与 6.2 对应的完整工程、确认 APK 与源码版本关系、将原型接入 CameraController / LensRepository / MainActivity、完成 Android Lint 和目标手机真机测试。独立 Kotlin 编译已通过。
