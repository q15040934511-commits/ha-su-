# 相机改造代码审查与集成记录

## 本轮实际核查对象

- 私人研究仓库：`q15040934511-commits/ha-su-`，默认分支 `main`，当前只有研究文档，没有 Android 工程。
- 上游参考仓库：`minhdat5122010-dev/XPAN-MODE.`，当前默认分支源码快照。
- 上游 README 将项目描述为个人 / 学习用途，但仓库树中未发现 LICENSE 文件。未获得明确许可前，不将上游源码文件整份复制进私人研究仓库，也不将其作为可自由再发布的代码。

## 源码级发现

### CameraController.kt

1. 预览由 `createSession()` 创建常规 Camera2 会话，输出包括 TextureView Surface、JPEG ImageReader，RAW 开启时再加 RAW_SENSOR ImageReader。
2. `startPreview()` 使用 `TEMPLATE_PREVIEW`，只将预览 Surface 加入 repeating request。
3. 当前预览请求没有设置 `CONTROL_AE_TARGET_FPS_RANGE`。
4. `createSession()` 没有调用 `SessionConfiguration.setSessionParameters()`。
5. `capture()` 会触发 AF / AE 预捕获流程，再进入静态拍照；这是静态拍摄链路，不能代表预览持续帧率。
6. 现有 `busy` / `pending` 用于拍照状态，录像应有独立状态机，不能复用为长时录像状态。

### LensRepository.kt

1. 当前 `previewSize()` 按宽高上限和画幅比例筛选，选择面积最大的候选。
2. 当前没有结合 `getOutputMinFrameDuration(SurfaceTexture::class.java, size)` 判断尺寸能否满足 60 FPS。
3. 应按当前物理 / 逻辑镜头读取 FPS 范围和输出尺寸；镜头之间不能共用一个结论。

### MainActivity.kt / Manifest

1. UI 当前只有拍照快门逻辑；录像需要新增模式状态、录制时长和停止入口。
2. Manifest 目前只声明 CAMERA 权限；首版无声录像不需要麦克风权限。若加入音轨，再声明 RECORD_AUDIO 并运行时申请。
3. 当前应用面向 API 29+，可以使用 MediaStore 的 scoped storage 保存 MP4。

## 本轮新增的独立代码原型

- `prototype/CameraFpsPolicy.kt`：根据 Camera2 FPS ranges、SurfaceTexture 输出尺寸和最短帧间隔挑选预览参数。
- `prototype/VideoRecorder.kt`：基于 MediaCodec Surface 输入和 MediaMuxer 的 H.264 / MP4 录像核心，无音频版本。

这两个文件是可供集成的独立原型，不是已经接入现有相机 UI 的完整补丁，也未在 Android Gradle 工程中编译运行。必须先纳入有明确源码使用权的工程，再完成编译和真机测试。

## CameraFpsPolicy 的设计理由

- 精确的 `[60,60]` AE range 优先。
- `[30,60]` 只代表范围允许到 60，不能保证每帧都以 60 输出。
- 对每个 SurfaceTexture 尺寸读取最短帧间隔；若数值非零且超过 1/60 秒，则不把它当作 60 FPS 合格尺寸。
- 最终仍需统计 CaptureResult SENSOR_TIMESTAMP 的相邻差值；理论能力不等于 HAL 实际输出。

## VideoRecorder 的设计边界与待审项

- 使用 `MediaCodec.createInputSurface()`，相机可将同一帧送到预览 Surface 和编码器 Surface，避免 Bitmap 往返。
- 此版本只编码视频，不含麦克风音频、MediaStore 发布、暂停 / 继续、录像中拍照和动态码率调整。
- 相机必须先停止 repeating request，再调用 stop 发送 EOS；随后 drain 完成并封装 MP4。
- 必须在调用方保证：编码器尺寸 / 帧率组合受支持、Camera2 会话允许预览与编码器 Surface 同时输出。
- 任何异常路径都要关闭 codec、surface、muxer，并清理未完成临时文件。
- 本原型仍需通过目标 compileSdk 的 Kotlin 编译器与真机验证；当前不能标记为 production-ready。

## 推荐集成顺序

1. 把 `CameraFpsPolicy` 接入镜头能力诊断和预览尺寸选择。
2. 在 Camera2 Session 创建前构建 session parameters，并将所选 AE FPS range 同时写入 repeating request。
3. 在 CaptureCallback 中统计 `SENSOR_TIMESTAMP`，记录每秒真实帧率和 P50 / P95 帧间隔。
4. 先单独测试无 RAW 的预览 + 编码器双 Surface 会话。
5. 再测试预览 + JPEG + RAW + 编码器四输出会话；不支持时明确降级，不能牺牲照片质量。
6. 最后接入录像 UI、MediaStore 保存、音轨和恢复逻辑。

## 照片保存策略

- JPEG quality 100 仍然是有损 JPEG。
- DNG / RAW 是保留传感器数据的首选；DNG 容器可能采用无损压缩，仍然不丢失原始样本。
- Android DngCreator 的接口不提供“强制完全不压缩”的通用开关。
- 推荐 RAW DNG + JPEG 双存储；将“无有损压缩”作为照片保真目标，而不是将文件体积无限扩大作为目标。
- HQ / 夜景 / 多帧处理输出是计算摄影结果，应与原始 RAW 分开保存，不能覆盖 RAW 原片。

## 验证矩阵

| 检查 | 通过条件 |
|---|---|
| FPS range | 当前镜头存在精确 60-60，或明确报告不支持固定 60 |
| SurfaceTexture 尺寸 | 最短帧间隔不超过约 16.67 ms |
| 预览实测 | CaptureResult 时间戳窗口统计接近 60 FPS，记录掉帧 |
| 编码器 | AVC encoder 支持目标宽高与帧率 |
| 双 Surface 会话 | Preview + encoder Surface 可配置并持续输出 |
| RAW 拍照 | DNG 能保存，RAW 内容不被录像流程替换 |
| 四输出会话 | 若设备支持则验证；失败则采用会话切换 / 降级 |
| MP4 | 文件可被系统媒体框架读取，时长与帧数合理 |
| 温控 | 连续 10 分钟无异常退出，记录热降频与 FPS 变化 |

## 交叉检验结论

本轮进行了源码路径与职责交叉核对：CameraController 的实际会话输出，与 LensRepository 的尺寸选择，以及 MainActivity 的快门调用路径彼此一致。关键限制已写入本日志。

尚未完成的项目：Kotlin / Gradle 编译、单元测试、目标手机 Camera2 能力读取、真机录像播放与音画同步测试。没有这些结果，不宣称代码已通过编译或录像已可用。
