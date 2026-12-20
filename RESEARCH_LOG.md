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
- 两条轨道以共同 origin 计算 PTS，并在 muxer 写入前分别保证轨道内时间戳严格递增。该设计尚未在 iQOO Z9 上测量真实音画偏差和长期漂移。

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
- CameraSessionStartGateTest.kt：新增 4 项测试，覆盖 start/close 顺序门控、重复关闭和关闭后拒绝启动。\n- 当前纯 JVM 测试共 16 项。

## 最新自动构建结果

- GitHub Actions：`50614392557`
- 本次构建使用的应用源码提交：`3389da94e65da8ec5c8ead1d8586ed70ba5c7593`
- Kotlin 共享源码与 Android app 编译：成功。
- 12 项 JVM 单元测试：成功。
- prototype-compile 与 app Android Lint：成功。
- app:assembleDebug：成功，CI 已实际组装 Debug APK。
- 当前 main 后续只有 README、研究记录、代码审计和路线文档更新，没有再修改应用源码。
- 工作流没有上传 APK Artifact；因此本次结果证明 Android 应用工程可以构建，不代表已经发布可下载 APK。
- [查看成功的完整 CI 运行](https://github.com/q15040934511-commits/ha-su-/actions/runs/50614392557)。

## 已知边界

- AAC 与视频轨道已有源码时间线对齐策略，但没有 iQOO Z9 实测音画偏差，不能宣称已经证明无漂移。
- 暂停/恢复、录像中拍照、码率档位与长时文件管理仍未完成。
- 原生 Activity 已接入预览/拍照/录像路径，但 Camera2 真机行为与媒体播放须最后验收。

## 最终设备验收

所有源码和 Android 应用接入完成后，再集中检查 iQOO Z9 的预览、照片/DNG、1080p60 H.264 + AAC、音画同步、模式切换和异常恢复。不把重复长时间帧率跑分作为本阶段开发前置条件。
