# 相机升级路线

## 开发原则

先完成源码模块、资源所有权、错误恢复、自动化测试和 Android 应用接入。目标设备实测统一安排在最后，不把 30 秒、2 分钟或 10 分钟帧率跑分作为当前代码开发前置条件。

当前录像源码以 1080p60 为目标。帧率监测只负责记录实际帧间隔，不会自动优化掉帧；只有最终验收定位出可复现的软件瓶颈，才针对具体原因修改。

## 阶段一：相机生命周期与稳定性源码

- [x] CameraDevice 打开、关闭、断开和错误处理。
- [x] 过滤旧设备异步回调，避免影响新一轮打开。
- [x] 协调照片/录像 Session 切换与 Surface 生命周期。
- [x] 宿主页面停止/恢复相机。
- [x] Session 关闭幂等化、多个关闭回调。
- [x] 录像启动失败、取消、编码器异常时安全回收。
- [x] 录像控制器先登记编码器，再创建 Camera2 Session。
- [x] stopRepeating 超时回退，避免无限等待。
- [x] Camera/麦克风运行时权限检查。
- [x] 原子占位临时文件，仅清理本次资源。
- [x] 增加 12 项 JVM 单元测试，覆盖共同音画时间原点和时钟转换。
- [ ] 最终设备验收后台恢复、镜头切换、重复关闭与异常退出。

## 阶段二：60 FPS 预览源码

- [x] 以 60 FPS 作为默认开发目标。
- [x] 根据 Camera2 公开 AE FPS 范围选择目标范围。
- [x] 通过 SENSOR_TIMESTAMP 提供帧间隔统计。
- [ ] 最终设备验收不同镜头和输出组合的实际效果。
- 本阶段不安排重复长时间跑分。

## 阶段三：照片质量源码

- [x] 选择最大公开 JPEG 输出尺寸。
- [x] 检查 RAW capability，选择最大 RAW_SENSOR 尺寸并保存 DNG。
- [x] JPEG quality 设置为 100，不进行二次 JPEG 压缩。
- [x] 设备支持时启用高质量降噪、Edge、Hot Pixel、Shading。
- [x] 设置 JPEG/DNG 方向元数据。
- [x] 异步保存与 ImageReader/Image 安全释放。
- [x] 切换格式/镜头前预检格式能力。
- [ ] 最后验收 JPEG/DNG 可读性、EXIF、细节与颜色保留。

## 阶段四：录像能力源码

- [x] H.264 Surface 输入编码。
- [x] AAC-LC 麦克风 PCM 输入。
- [x] H.264 和 AAC 共用一个 MediaMuxer。
- [x] 按 PCM 帧数生成 AAC PTS，并采集 AudioRecord 首批 PCM 时钟锚点。
- [x] 采集 Camera2 首帧时间戳，并按 SENSOR_INFO_TIMESTAMP_SOURCE 匹配 BOOTTIME / MONOTONIC 时钟。
- [x] Android 13+ 配置 SENSOR 或 MONOTONIC 输出时间基准；Android 10–12 对 REALTIME 相机时间戳做 MONOTONIC 偏移换算。
- [x] 音频和视频按共同时间原点生成 MP4 PTS，写入时保持轨道内单调递增。
- [x] 两轨格式均就绪后启动 muxer，停止时完整排空 EOS。
- [x] 录像停止、错误和取消时处理 Surface、codec 与临时文件。
- [ ] 目标设备验证音画同步偏移与长时间漂移。
- [ ] 增加暂停/恢复、录像中拍照和码率档位。

## 阶段五：Android 应用源码

- [x] 建立 app Android Application 模块。
- [x] Manifest 声明相机/麦克风权限和 Launcher Activity。
- [x] 原生 TextureView 预览页面。
- [x] 接入拍照、JPEG/RAW 格式选择、镜头切换。
- [x] 接入 1080p60 H.264 + AAC 录像入口。
- [x] 接入运行时权限申请与 MediaStore 录像发布。
- [x] CI 编译 app、执行 Lint，并组装 Debug APK。
- [ ] 完善计时、存储空间提示、预览方向适配和用户可读错误提示。
- [ ] 最后进行真机完整流程验收。

## 最后阶段：目标设备验收

- 相机打开、关闭、后台恢复和镜头切换。
- JPEG 原图质量、RAW/DNG 可读取性、方向和元数据。
- 1080p60 MP4 播放、AAC 录音和实际音画同步偏差。
- 正常停止、快速停止、异常退出和录像文件完整性。

## 验收原则

源码编译、JVM 单元测试、Android Lint、Debug APK 组装和目标设备验收分别记录。CI 通过不代表设备运行或音画同步已经实测通过。
