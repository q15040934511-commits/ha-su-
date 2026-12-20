# Session Handoff — 相机项目新对话接手

> 新对话先读本文件，再读 [项目总任务书](PROJECT_MASTER_BRIEF.md)、[录像控制审计](VIDEO_RECORDING_CONTROL_AUDIT.md)、[主题设计规范](THEME_AND_GLASS_DESIGN_SPEC.md) 和 [三轮交叉审查](THREE_PASS_CROSS_REVIEW.md)。不要只依赖聊天上下文。

## 1. 当前仓库状态
- 仓库：`q15040934511-commits/ha-su-`
- 分支：`feature/hk62-video-profiles-60fps`
- 当前基线：原版 Hassle Kam 6.2 中文 APK + Kotlin 视频补丁 + Smali hook。
- 用户已安装过旧版测试包；用户确认显影瞬间捕捉成功。
- 用户报告：录像中变焦不可调、曝光不可调、达不到 60fps；录像时闪光灯表现异常/抽风。
- 这一次任务中已写入完整设计和审计文档；尚未提交任何 Kotlin/Smali 运行代码修复，也未构建新版 APK。

## 2. 已写入 GitHub 的交接文档
- `docs/PROJECT_MASTER_BRIEF.md`：完整用户原始目标、P0/P1/P2、四主题要求、三种玻璃形态未确认、长期证据纪律。
- `docs/VIDEO_RECORDING_CONTROL_AUDIT.md`：原版控制器方法、录像 request 根因、录像期间功能联动矩阵、闪光灯状态规则、60fps 和编码测量要求、文件职责表。
- `docs/THEME_AND_GLASS_DESIGN_SPEC.md`：两张截图组件观察、四主题视觉约束、毛玻璃结构、研究参考、动画与验收要求。
- `docs/THREE_PASS_CROSS_REVIEW.md`：三个内部审查视角及发现；明确当前没有真实子代理接口，未冒称启动三个独立 reviewer。
- `RESEARCH_LOG.md`：本轮源代码发现、用户反馈、未改代码与下一步。
- `docs/CODE_AUDIT.md`：第三轮录像控制断裂/闪光灯/FPS审计。
- `docs/UPGRADE_ROADMAP.md`：P0 录像、P1 主题、P2 后续功能路线。
- `README.md`：将以上文件放到项目入口，避免下次漏读。

## 3. 当前已确认的技术根因

### 原控制链
- 原 `CameraController.applyCommon(builder)` 负责 AF/MF、手动 AE、shutter/ISO、EV、WB、AF/AE regions、flash。
- 原 `CameraController.applyZoom(builder)` 负责 CONTROL_ZOOM_RATIO 或 SCALER_CROP_REGION。
- 原 `CameraController.updatePreview()` 只把原 builder 发给原 Session；当 Session 为 null 直接 return。
- 原 UI setter 在 handler 上更改控制器状态并调用 updatePreview。
- 新录像关闭原 Session，建立独立 `CameraVideoSession`，但 request 未应用原控制器状态。
- 修复方向：updatePreview 的旧 Session 空值返回前加入静态通知 hook；录像中由 CameraVideoSession 重建同一 TEMPLATE_RECORD repeating request，应用原 applyCommon + applyZoom；仅更新 request，不重建 Session。

### 闪光灯
原版 `flashMode`：
- 0：OFF；
- 1：照片 AUTO/单次 pulse，通过 `flashPulse` 暂时发光；
- 2：Torch 常亮。
新录像 request 没有迁移这些字段。录像期间应将 mode 0/1 明确映射 OFF，mode 2 映射 TORCH；不允许残留照片 pulse 变成连续照明。

### FPS
- `chooseProfile()` 当前允许 upper==target 的非固定范围，60fps 会接受 [30,60]。
- `CameraFpsPolicy.kt` 存在但没有完整接入 profile 选择。
- 预览 SurfaceTexture 和编码器输出是同时存在的 Camera2 outputs，要检查组合能力，不只看 MediaCodec。
- `CameraPreviewFpsMonitor` 统计 SENSOR_TIMESTAMP；它不是最终 MP4 编码帧率。
- `VideoRecorder` 需要增加编码样本数量和 PTS 统计。
- 普通视频目标只接受 exact [60,60] / [30,30] normal AE range；若不支持应明确报告不支持，而不是误标。

## 4. 实施的建议顺序

### 第 1 次代码提交：控制桥接与闪光灯
1. `CameraVideoSession` 接收原 CameraController 对象。
2. 在同一 cameraHandler 上安全调用原私有 `applyCommon(CaptureRequest.Builder)` 和 `applyZoom(CaptureRequest.Builder)`，必要时将非手动 AF 改为 CONTINUOUS_VIDEO。
3. 在 `TEMPLATE_RECORD` builder 上强制应用视频闪光语义：OFF / TORCH；照片 AUTO pulse 一律 OFF。
4. 增加 `CameraVideoSession.updateOriginalControls()`，根据新状态重建 builder 并调用 setRepeatingRequest。
5. `VideoRecordingController.updateOriginalControls()` 只在 RECORDING 状态转发。
6. `VideoPatchApplication` 增加 `@JvmStatic onOriginalCameraControlsChanged(Object)`，再把 Smali hook 放在原 updatePreview() 的旧 session null 检查之前。
7. 对 high-speed constrained session 不宣称同样的控制能力；普通视频档优先使用常规 session。

### 第 2 次代码提交：严格 FPS 与双输出预览
1. normal session 精确要求 target FPS range。
2. 检查 `MediaCodec.class` 输出最短帧时长。
3. 从 `SurfaceTexture.class` 的可用尺寸中选择同时满足目标 FPS 的预览 size。
4. 在新 Session 配置前设置 SurfaceTexture default buffer size；停止并重开原预览时确认原 controller 恢复原尺寸。
5. 不支持固定 60 则明确报告，不降级伪装。

### 第 3 次代码提交：编码端 FPS/PTS 统计
1. VideoRecorder 计数每一个有效 H.264 output sample。
2. 记录 first/last PTS、interval histogram/p50/p95、总样本。
3. 另保留 Camera2 SENSOR_TIMESTAMP 统计。
4. 保存时同时报告 Sensor cadence 和 encoded MP4 cadence。
5. 补充 JVM tests。

### 第 4 次代码提交：真机试验与控制细节
- 变焦、EV、AF/AE 区域、MF、快门/ISO、WB、Torch。
- 固定 60/30；暗光中 manual exposure 对帧率的限制。
- EIS/OIS 回读与画面比较。
- 音画同步、停止/后台退出/闪光状态恢复。
任何未经过用户设备测试都明确保留“未验证”。

### 第 5 次：毛玻璃最小原型
- 精确映射原 CameraLayout 中两个右侧面板的 View 和绘制入口。
- 用户研究库 `Adaptive-Frosted-Glass` 为首要依据。
- BlurView (API31+ TextureView path) 做实际原型；不得直接认定完美支持相机。
- 对比基础磨砂、自适应磨砂、精细边缘磨砂三个候选分档；用户记忆里的三种形态目前不明确，不当作已经确认。
- 不先替换 Compose，不改变控件几何。
- 测动态背景是否真的采样、是否有拖影/递归/闪烁。

### 第 6 次：四主题设计与实现
- 黑色繁复（简朴克制版）
- 白色繁复（主视觉白色自适应磨砂）
- 极简黑色
- 新增无框主题（隐藏白色取景角框与周边线）
- 按钮位置、图标、功能和触控热区全部保持；主题切换放入设置；左下角相机按钮原位原功能保留；设置不使用橙色主强调色。
- 开关/滑块使用可中断 spring 交互；逻辑状态先于装饰动效。
- 完成后做截图 pixel/坐标核对和动态录屏验收。

## 5. 用户的玻璃研究仓库
- `q15040934511-commits/Adaptive-Frosted-Glass`
- 当前基线 commit：`202bae369693cbf22a5d5db7a4dbb4ece32cb36e`
- 先读 `PRIVATE_LAB_MEMORY.md`、`docs/DEVELOPMENT_MEMORY.md`、`references/REFERENCE_DEEP_DIVE.md`、`docs/SESSION_HANDOFF.md`。
- 目标是 Adaptive Frosted Glass：真实背景采样 + 细腻漫射 + 环境自适应 + 稳定微纹理 + 克制边缘层；Liquid Glass 折射不是默认风格。
- 本项目并未集成玻璃库，也没有完成设备玻璃效果测试。

## 6. 证据标签不可混用
- 源码已核对：读过 smali/Kotlin/官方源码或文档。
- 已修改：commit 中有对应代码变更。
- CI 通过：Gradle、tests、lint、APK build 实际通过。
- 真机已验证：用户明确在真实手机操作并反馈。
当前本轮：文档已提交；代码修改 = 0；新 CI = 未运行；真机 = 未新增测试。
