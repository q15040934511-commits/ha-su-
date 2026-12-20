# 相机改造代码审查与集成记录

## 1. 研究对象与边界

- 用户提供的目标 APK：此前称为 6.2 中文版。
- 原相机作者公开项目：`minhdat5122010-dev/XPAN-MODE.`。
- 私人研究仓库：`q15040934511-commits/ha-su-`。

“上游代码”指原相机作者公开项目仓库，不是 Android 官方源码，也不等于用户持有的 6.2 APK 的完整逐版本源码。当前公开快照中未发现明确 LICENSE 文件。为避免将部分公开源码误当成可自由复制的完整开源项目，本仓库改造模块均独立编写，使用 Android 官方公开 API，不将上游整份实现复制进来。

## 2. 上游源码快照审查

### CameraController.kt

1. `createSession()` 创建常规 Camera2 会话，输出包含预览 Surface、JPEG ImageReader；RAW 启用时再加入 RAW_SENSOR ImageReader。
2. `startPreview()` 使用 `TEMPLATE_PREVIEW`，把预览 Surface 作为 repeating request 的目标。
3. 当前快照的 `startPreview()` 未主动设置 `CONTROL_AE_TARGET_FPS_RANGE`。
4. 当前快照创建 Session 前未提供 FPS session parameters。
5. `capture()` 会运行 AF / AE 预捕获流程，再提交静态拍摄请求；它不能说明持续预览帧率。
6. `busy` / `pending` 面向单次拍照，不应拿来管理长时间录像。

### LensRepository.kt

1. `previewSize()` 根据预览尺寸上限和目标画幅比例筛选，再选择像素面积较大的尺寸。
2. 当前快照没有用 `getOutputMinFrameDuration()` 参与预览尺寸选择。
3. 应按当前镜头读取 FPS 范围和所有 Session 输出流的帧间隔，不能把主摄能力套用到其他镜头。

### MainActivity.kt / Manifest

1. 当前快照的 UI 以拍照快门为主，没有独立录像状态机。
2. Manifest 只声明 CAMERA 权限；现有代码没有普通录像麦克风采集流程。
3. 首版静音录像不需要 RECORD_AUDIO；加入声音时再增加麦克风权限、AudioRecord 与 AAC 编码。

## 3. Android Camera2 关键规则

- 固定 `[60,60]` AE FPS range 是最明确的 60 FPS 请求；`[30,60]` 只允许范围达到 60，不保证每帧都是 60。
- `getOutputMinFrameDuration()` 是单输出流在特定条件下的最短帧间隔。
- 多输出流组合的最短帧间隔受各输出流的最慢值限制；JPEG / RAW 的 stall duration 还需要单独考虑。
- `SessionConfiguration.setSessionParameters()` 只能传设备公开的 Session Keys；因此原型会先检查 `getAvailableSessionKeys()`，再决定是否设置。
- repeating request 仍要设置 AE FPS range；Session 参数和 per-frame request 是两个不同层次。
- `CameraDevice.isSessionConfigurationSupported()` 可在相机已打开时检查输出 Surface 组合，但它不能证明 60 FPS 实际交付率或长时间热稳定性。

## 4. 已写入仓库的独立 Kotlin 模块

| 文件 | 已实现的职责 | 仍需验证 |
|---|---|---|
| `CameraFpsPolicy.kt` | 查询 AE FPS ranges；结合预览 / JPEG / RAW 输出的最短帧间隔选尺寸；仅在 FPS 是 Session Key 时设置 Session 参数 | iQOO Z9 的 Camera2 元数据 |
| `CameraPreviewFpsMonitor.kt` | 根据 SENSOR_TIMESTAMP 统计平均 FPS、P50 / P95 帧间隔和掉帧区间 | 接入真机 CaptureCallback |
| `CameraPhotoPreviewSession.kt` | 创建预览 + 静态拍照输出的 Session；设定 FPS request；提供关闭完成回调 | 与原拍照 capture 流程集成 |
| `CameraVideoSession.kt` | 创建 Preview + Encoder Surface 双输出 Session；管理 repeating request 和停止 / 关闭顺序 | 设备多 Surface 支持和长时间运行 |
| `CameraSessionSupportProbe.kt` | 用 `isSessionConfigurationSupported()` 预检输出组合 | 目标手机逐镜头运行 |
| `VideoEncoderCapabilities.kt` | 查询 AVC 编码器能否支持目标宽高和 FPS | 目标机返回数据 |
| `VideoRecorder.kt` | MediaCodec Surface 输入、AVC 编码、MediaMuxer MP4、EOS drain 与资源释放 | MP4 真机播放、编码失败和温控测试 |
| `VideoRecordingController.kt` | 协调录像创建、开始、停止、排空、Camera2 Session 关闭和异常清理 | UI / Activity 生命周期集成 |
| `VideoMediaStorePublisher.kt` | 将已完整封装的 MP4 发布到 Movies/Hassle Kam | 目标设备媒体库回读 |
| `Camera2Diagnostics.kt` | 输出机型、镜头、AE FPS ranges、Session Keys、预览/JPEG/RAW 尺寸、帧间隔、编码器规格 | 在 iQOO Z9 上运行并导出报告 |

## 5. 重要实现取舍

### 预览与照片 Session

预览 Session 可配置 JPEG / RAW 输出，也可以不带静态输出流。是否保留一个组合 Session，还是拍照时切换到单独 still session，要根据 iQOO Z9 的真实输出组合与 FPS 测量决定：

- 组合 Session 可能降低快门触发时的重配置延迟，但多输出流可能影响预览帧率。
- 分离 Session 可能让拍照前的预览更容易维持高帧率，但按下快门时要重建 Session，画面会短暂中断。

不能在没有测试之前选定其中一种并宣称最佳。

### 录像 Session

录像第一阶段独立使用 Preview + Encoder Surface，不把 JPEG / RAW ImageReader 塞入录像 Session。录制时暂不允许切镜头或静态拍照。停止顺序必须是：

1. 停止 Camera2 repeating request。
2. 等待 Camera2 的重复请求序列完成 / 中止。
3. 向 MediaCodec 输入 Surface 发出 EOS。
4. drain 直到编码输出 EOS。
5. 停止并释放 MediaMuxer / MediaCodec。
6. 关闭 Camera2 Session。
7. 确认文件完整后才回调保存成功。

### 视频音轨

当前 `VideoRecorder` 是静音视频原型，尚无 AAC 音轨。音频不能草率地把 AudioRecord 输出直接混入现有 muxer；需要额外设计音频编码、两轨启动同步、时间戳和 muxer 多线程协调。

## 6. 照片保真策略

- JPEG quality 100 仍是有损 JPEG。
- RAW_SENSOR + DngCreator / DNG 是保留传感器数据的主要路线。
- DNG 容器可以使用无损压缩；“无损”指数据可完全恢复，不等于文件完全没有压缩。
- Android DngCreator 没有通用的强制“完全不压缩”开关。
- 推荐 RAW DNG + JPEG：DNG 保存原始数据，JPEG 用于快速查看、分享和保存滤镜效果。
- HQ / 夜景 / 多帧处理结果应作为额外成片，不覆盖 RAW 原片。

## 7. 交叉检查记录

已进行的人工交叉检查：
- CameraFpsPolicy 通过 CameraCharacteristics 读取 AE FPS ranges。
- CameraFpsPolicy 同时查询当前预览尺寸与附加 JPEG / RAW 尺寸的 min frame duration。
- Session 参数写入前检查 Available Session Keys。
- CameraPhotoPreviewSession 与 CameraVideoSession 都会把帧率设置写入 repeating request。
- 两个 Session 模块都使用 SENSOR_TIMESTAMP 监测相机帧率。
- VideoRecordingController 先关闭相机录像 Session，再释放 encoder Surface。
- VideoRecorder 只在 EOS 排空成功后停止 muxer，并对失败 / 空文件做清理。

上述是源码逻辑审查。独立 Kotlin 原型随后已通过 GitHub Actions 的 Android Library 编译任务 `:prototype-compile:compileDebugKotlin`（run `50607925369`，提交 `ea2b2540866c88ec594a1419ec34eba01ef6cb0`，日志为 `BUILD SUCCESSFUL in 31s`）。该任务只编译 Kotlin 源码，没有执行 APK 打包。

## 8. 未完成项

- 没有完整 Android Studio 工程和可确认对应 6.2 APK 的源码基线。
- 独立原型已通过 Kotlin / Android Library 编译；尚未完成 Android Lint、单元测试和静态分析。
- 还没有在 iQOO Z9 上运行 Camera2Diagnostics。
- 尚未测量拍照预览的真实 60 FPS。
- 尚未测量 Preview + Encoder 的 1080p60 持续录像。
- 尚未加入 AAC 音轨。
- 尚未验证 RAW DNG 输出完整性、JPEG / RAW 多输出与 60 FPS 的共同可行性。
- 尚未接入原应用 UI、Activity 生命周期和媒体缩略图流程。

因此当前准确状态是：**独立 Camera2 / MediaCodec 改造代码原型已经写入私人仓库，主要生命周期经过人工交叉复核，并通过独立 Kotlin 编译；尚未集成进与 6.2 APK 对应的完整相机工程，也尚未完成 Lint、真机验收或 APK 打包。**
