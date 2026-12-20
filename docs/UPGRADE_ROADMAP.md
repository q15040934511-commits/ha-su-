# 相机升级路线

## 开发总原则

先修复原版照片控制与新录像 Session 的状态断裂，再做视觉主题。每次记录清楚源码检查、代码修改、CI 构建与真机验证四类证据。不能将桌面模拟或 CI 成功说成目标机功能成功。

## P0：录像控制闭环（当前最高优先级）

- [x] H.264 + AAC 两轨共用 MediaMuxer。
- [x] AAC 时间戳锚点、Camera2 首帧锚点和共同时间原点代码。
- [x] 录像启动/停止/取消、Surface 与 encoder 资源所有权管理。
- [x] 用户真机确认显影瞬间捕捉成功；必须保留这条照片 hook。
- [x] 已从源码确认录像控制故障的主要原因：旧 CameraController 继续更新已关闭 Session，新 CameraVideoSession 未复制控制状态。
- [x] 已从源码确认原版 Flash 状态 OFF / Photo pulse / Torch 三态，而新录像 request 没有状态桥接。
- [ ] 安全桥接 zoom、EV、MF/快门/ISO/WB 和 AF/AE regions 至录像 repeating request。
- [ ] 录像期间 Photo AUTO / flashPulse 与 Torch 行为分离；视频模式只允许 OFF/TORCH。
- [ ] 触屏 focus 触发请求迁移至当前录像 Session。
- [ ] 仅使用 exact 固定 FPS range，不再将 [30,60] 当成固定 60。
- [ ] 同时检查 SurfaceTexture 预览与 MediaCodec 编码输出组合的最短帧时长。
- [ ] 在 VideoRecorder 中统计已编码 MP4 样本数/PTS/有效 FPS，与 Camera2 SENSOR_TIMESTAMP 分开报告。
- [ ] EIS/OIS 请求、CaptureResult 状态和真实画面效果分别记录。
- [ ] 增加控制状态映射、闪光灯映射、帧率策略和 stop/close 竞态的 JVM 回归测试。
- [ ] 新版 APK CI 构建、签名和 ZIP 验证通过。
- [ ] 目标手机验证变焦、EV、焦点、MF、快门/ISO、WB、Torch、60fps、4K30、EIS、音画同步和退出恢复。

## P1：新主题与毛玻璃

- [ ] 确认截图中编辑面板与设置网格对应的 View 节点、Drawable、按钮坐标和控件命中区域。
- [ ] 用原版 ViewGroup + TextureView 建立背景采集可行性原型。
- [ ] 对照用户 Adaptive-Frosted-Glass 研究库；BlurView 作为 View 路线候选，先查确切版本/许可证/TextureView 路径。
- [ ] 对比基础磨砂、自适应磨砂、精细边缘磨砂三种临时材质候选；不要宣称它们就是用户记忆里的三种形态。
- [ ] 实现三个原有主题：黑色繁复、白色繁复、极简黑色，面板均使用真实动态背景磨砂。
- [ ] 新增第四主题：清除预览边框和白色角标，按钮坐标/图标不变。
- [ ] 主题入口放入设置，保留左下角摄像机按钮原功能/位置。
- [ ] 替换橙色强调色；重新设计面板、开关、滑块状态和弹性动效。
- [ ] 设备上检查动态背景、滚动、调节滑块、主题切换、内存、热状态与 jank。

## P2：其他录像完善

- [ ] 暂停/恢复。
- [ ] 录像中拍照。
- [ ] 码率/存储空间管理。
- [ ] 持续录制、异常文件恢复和长时热状态。
- [ ] 视频滤镜/相框是否需要烧录进 MP4，先逐个确认功能语义与性能边界。

## 本轮交接状态（2026-12-20）

- 文档：完整用户目标、录像功能矩阵、主题设计规范、三轮内部交叉审查已写入。
- 代码：本轮没有修改 Kotlin/Smali 运行代码。
- 构建：本轮未运行新的 APK 构建；最近用户测试的是旧版 build 50639009721。
- 真机：瞬间捕捉成功；变焦/曝光/60fps/录像闪光灯待修复。
- 后续详细执行顺序见 [SESSION_HANDOFF.md](SESSION_HANDOFF.md)。

## 2026-12-20 最新进度覆盖

- [x] 原版 CameraController 控制状态桥接进入 normal video request。
- [x] 录像 Flash OFF / PHOTO AUTO pulse / TORCH 状态映射。
- [x] 1080p60 exact [60,60]。
- [x] 4K30 exact 30 优先，允许 upper=30 的 bounded range。
- [x] 预览 SurfaceTexture 和编码器输出最短帧时长检查。
- [x] MP4 实际写入 H.264 样本的 PTS/FPS 统计。
- [x] 三次原版 APK build success。
- [ ] 触屏 AF_TRIGGER_START 单次触发桥接。
- [ ] 当前分支 Kotlin/JVM tests、Lint、app assemble 最终结果（run 50646250156 待读）。
- [ ] 最新 APK build notes 更新后的 APK build 最终结果（run 50646250058 待读）。
- [ ] 用户手机验证 zoom/EV/MF/ISO/shutter/WB/Torch/FPS/EIS/音画同步。
- [ ] 主题 UI、毛玻璃、设置页主题选择、无框主题尚未修改运行代码，仍属 P1。
## Video case-study reference
Before modifying the recording architecture again, read docs/VIDEO_ARCHITECTURE_CASE_STUDIES.md. It provides specific source paths, fixed commit references and adoption decisions for the official Android camera samples, Jetpack Camera App, Open Camera, FadCam and WebRTC.
## Final CI status (2026-12-20)
- [x] Current feature branch Kotlin compilation, JVM unit tests, Android Lint and standalone Debug APK assemble — run 50646250156 success.
- [x] Final original 6.2 APK DEX compilation, Smali patch, APK rebuild, signature check and ZIP integrity — run 50646931941 success.
- [x] Build notes distinguish fixed 1080p60 [60,60] and bounded 4K30 (upper=30) correctly.
- [ ] User device validation remains outstanding.