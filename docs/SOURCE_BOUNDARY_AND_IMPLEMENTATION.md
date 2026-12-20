# 源码边界与独立改造实现说明

## 1. “上游代码”指什么

本研究中提到的“上游代码”，指原相机作者公开在 GitHub 的项目仓库：

- 上游仓库：<https://github.com/minhdat5122010-dev/XPAN-MODE.>
- 用户的中文研究仓库：<https://github.com/q15040934511-commits/ha-su->

上游仓库属于原相机软件作者的项目资料，不是 Android 官方 Camera2 示例，也不是用户上传的 6.2 APK 的完整源码镜像。

必须明确：
- 用户手中的 6.2 APK 是已经编译、签名的应用包。
- 上游仓库公开的源码快照与 6.2 APK 的版本关系尚未逐文件验证。
- 上游仓库 README 对项目用途有限制性描述，当前读取的仓库文件树没有发现明确 LICENSE 文件。
- 因此不能把“GitHub 上能看到部分源文件”解释成“整个相机软件完全开源且允许任意复制、修改和再发布”。

## 2. 本仓库采用的实现方式

本仓库不复制上游完整类文件，而是独立编写新的 Kotlin 模块，调用 Android 公共 API 完成所需能力：

- Android Camera2：创建预览 / 拍照 / 录像会话；API 29 的 `CameraDevice.isSessionConfigurationSupported()` 用于预检查输出组合。
- CameraCharacteristics 与 StreamConfigurationMap：读取设备镜头、输出尺寸和帧率能力。
- CaptureRequest 与 SessionConfiguration：请求 AE FPS range，并在设备把该键公开为 Session Key 时提供初始 Session 参数。
- CaptureResult.SENSOR_TIMESTAMP：测量相机实际输出帧间隔。
- MediaCodec Surface input：接收相机视频帧并进行 H.264 压缩。
- MediaMuxer：封装独立 MP4。
- MediaStore：保存完成的 MP4 到系统视频库。

这些模块的设计来自公开 Android API 规范和对应用行为的分析，不是把上游私有实现伪装成原创代码。

## 3. 当前独立模块

| 文件 | 职责 | 当前边界 |
|---|---|---|
| CameraFpsPolicy.kt | 选预览尺寸和 FPS 请求 | 尚需目标机元数据验证 |
| CameraPreviewFpsMonitor.kt | 统计 Sensor 时间戳 | 尚未接入真实 CaptureCallback |
| CameraPhotoPreviewSession.kt | 创建拍照预览 Session | JPEG / RAW 多输出组合需实测 |
| CameraVideoSession.kt | Preview + Encoder Session | 第一版录像会话不包含 JPEG / RAW |
| VideoEncoderCapabilities.kt | 探测 AVC 编码器规格 | 编码器支持不代表 Camera2 支持 |
| VideoRecorder.kt | H.264 / MP4 编码封装 | 当前没有 AAC 音轨 |
| VideoRecordingController.kt | 协调录像生命周期 | 需完整 app 生命周期和 UI 接入 |
| VideoMediaStorePublisher.kt | 发布 MP4 到相册 | 需在成功封装后调用 |
| Camera2Diagnostics.kt | 导出设备能力报告 | 尚未在 iQOO Z9 上运行 |
| CameraSessionSupportProbe.kt | 检查 Camera2 多 Surface Session 组合 | 仅检查组合可配置性，不保证真实 FPS |

## 4. 拍照预览与录像切换原则

拍照和录像不应共用一个杂乱的状态变量。建议由相机会话协调层管理同一 CameraDevice 的不同 Session：

### 拍照模式
- 创建 Preview Surface 与必要的 JPEG / RAW 输出 Surface。
- 预览 repeating request 设置可用的 FPS range。
- 用 SENSOR_TIMESTAMP 统计帧率。
- 保留原有静态拍照请求及照片处理器。

### 录像模式
- 先结束拍照 Session。
- 创建 MediaCodec encoder input Surface。
- 创建 Preview + Encoder 的独立 Camera2 Session。
- repeating request 同时 target 预览和编码器 Surface。
- 停止时先结束相机 repeating sequence，再让编码器收到 EOS 并排空输出。
- 等相机 Session 关闭、编码器和 muxer 完成后，再通知 UI 文件已保存。
- 之后恢复拍照 Session。

### 两种照片输出策略待实测

1. **组合 Session：** Preview + JPEG + 可选 RAW 一直配置在同一个 Session。快门响应较直接，但所有输出流的组合能力和最慢帧间隔都可能影响预览。
2. **分离 Session：** 平时使用 Preview 优先的 Session，按下快门时切换到含 JPEG / RAW 的拍照 Session，拍完再恢复预览。可能更有利于维持拍照前的高帧率，但快门瞬间预览会暂时停止，且 Session 重建会增加延迟。

不能只依据单流最短帧间隔就保证多流 Session 一定 60 FPS。必须查询/验证输出组合并在设备上测量。

## 5. 为什么尚未直接修改 6.2 APK

当前研究仓库只有研究资料与独立模块，不包含 6.2 的完整 Android Studio 工程。用户所持 APK 的 DEX 可供分析类名、方法调用和参数使用情况，但不能直接像 Kotlin 项目那样无损地改写、重编和验证。

当前不选择把 APK 反编译出的全部实现复制到仓库。直接进行 Smali 级改动也会遇到：
- Kotlin 编译产物、协程和内部类的复杂调用关系。
- Camera2 Session 创建和关闭需要跨类协调。
- APK 的签名需要重新签名，原签名无法保留。
- 版本资源、Manifest、混淆符号和反射调用可能相互影响。
- 没有可运行的完整工程时，难以做系统性的构建和回归测试。

因此，优先建立独立、可检查、可替换的相机实现模块，再寻找与 6.2 版本一致且有合法修改权的工程基线。若最终无法取得完整工程，则需要明确决定是开发独立相机应用，还是只做范围受限的 APK 补丁；两者不是同一条路线。

## 6. 交付状态

目前交付的是独立 Kotlin 代码原型、集成说明和独立编译检查配置，不是已经合并进原相机的完整改造版。

独立原型已通过 GitHub Actions 的 Android Library Kotlin 编译任务：
- 工作流：`Kotlin Prototype Compile Check`
- 任务：`:prototype-compile:compileDebugKotlin`
- Run：`50607925369`
- 编译提交：`ea2b2540866c88ec594a1419ec34eba01ef6cb0`
- 日志结果：`BUILD SUCCESSFUL in 31s`

该任务只编译 `prototype/` 下的 Kotlin 源码，没有执行 APK / AAB 打包。

仍未完成：
- Android Lint、单元测试和静态分析；
- 将模块集成进与用户 6.2 APK 对应且有合法修改权的完整工程；
- Camera2 Session 组合的目标设备验证；
- iQOO Z9 真实 60 FPS 取景；
- 1080p60 长时间录像；
- MP4 真机播放和媒体库回读；
- RAW / DNG 原片完整性验证。

## 7. 下一步优先级

1. 把 Camera2Diagnostics 集成到临时诊断页面，在 iQOO Z9 导出设备报告。
2. 验证预览 + JPEG + RAW 组合的 Session 最短帧间隔和实际 FPS。
3. 验证 Preview + Encoder 双输出 Session。
4. 把 VideoRecordingController 和 VideoMediaStorePublisher 串起来，先完成无音轨 1080p30 / 60。
5. 为视频增加 AAC 音轨和麦克风权限，完成音画同步。
6. 在确认源码授权与版本匹配后，做原应用的正式集成和完整回归。
