# 三轮交叉审查记录

> 用户要求“三次来回检查，再开 3 个子人再次交叉检查”。当前可用工具中没有独立子代理启动/委派接口。本轮没有谎称启动了三个真实子代理；已按三个独立审查视角进行复核并记录。未来可由真实子代理或人类 reviewer 再执行一次并附上对应报告。

## 审查轮次一：原版相机控制链 / 新录像会话
审查人角色：Camera2 控制链审查视角（本轮内部代码审查，不是独立子代理）。

检查范围：
- 原版 `CameraController.applyCommon()`。
- 原版 `CameraController.applyZoom()`。
- 原版 `CameraController.updatePreview()`。
- 原版 `setZoom()`、`setEv()`、`setParams()`、`focusAt()`、`applyFlashMode()`。
- 新 `VideoPatchApplication.beginRecording()` 和 `CameraVideoSession.startRepeating()`。

确认项：
1. 录像关闭原 session 后，原 UI 仍调原 CameraController。
2. 新 request 没复制 zoom、EV、CamParams、WB、AF/AE region、flashMode。
3. 新 request 只创建 continuous video AF；原 touch focus 的一次性 capture 仍走旧 session。
4. 原 applyCommon 的 flashMode 0/1/2 与 flashPulse 语义已可从 Smali 证实。
5. 所以变焦、EV、手动曝光、MF、WB、触屏区域和 Torch 不可能只靠界面保持原样就自动工作。

结果：根因方向一致，录像控制统一状态桥接应列为 P0。

## 审查轮次二：FPS、多输出流、编码与闪光灯安全
审查人角色：Media pipeline / timing / illumination 审查视角（本轮内部代码审查，不是独立子代理）。

检查范围：
- `chooseProfile()` 的 normalExact / highExact / normalUpper / highUpper 顺序。
- `enforcePreview60()`。
- `CameraFpsPolicy.kt`。
- `CameraPreviewFpsMonitor.kt`。
- `VideoRecorder.kt`。
- `CameraVideoSession.applySessionParameters()` 和 high-speed 分支。

确认项：
1. FPS 选择允许 30–60 等非固定范围作为 60 候选。
2. `CameraFpsPolicy.kt` 已存在但当前 profile 路径没有调用，是策略文件与运行路径脱节。
3. 多路输出 FPS 由 Camera stream combination 和最慢输出持续能力约束；不能只查 codec。
4. CameraPreviewFpsMonitor 测量 SENSOR_TIMESTAMP，不是编码器 MP4 样本。
5. MediaFormat KEY_FRAME_RATE 不能单独证明文件真正达到 60 个不同 PTS 的视频样本每秒。
6. 新录像 request 未明确同步 flash mode；照片 pulse、Torch 常亮和 OFF 必须拆分。
7. high-speed 路径有自己的 session/request 列表限制，不能假设它同时保留 EIS 和全部手动 controls。

结果：60fps 和闪光灯必须有严格的能力矩阵、运行时状态读回和文件级测量；不再以“编码器支持”作为 60fps 成功标准。

## 审查轮次三：主题需求、UI 框架、毛玻璃输入与交接完整性
审查人角色：UI/material/design-system 审查视角（本轮内部代码与仓库审查，不是独立子代理）。

检查范围：
- 两张截图的右侧面板与相机预览框。
- 原版 `CameraLayout`、TextureView、自定义 View 字段。
- 用户的 `Adaptive-Frosted-Glass` 研究库。
- Haze、Backdrop、Telegram、BlurView 与 SpringAnimation 的来源说明。

确认项：
1. 原相机界面为自定义 ViewGroup + TextureView 路线；Compose 玻璃库不能被当作直接替换。
2. 用户自己的 Adaptive-Frosted-Glass 是首要参考，不应该重新发明为 Liquid Glass 默认风格。
3. BlurView 的 View 路线与 TextureView 有潜在适配点，但必须在 API31+ 和相机动态画面中测试；不能以 README 宣称替代真机结果。
4. Haze 与 Backdrop 的 Compose 生态价值高，但与当前旧 UI 接入成本不同。
5. Telegram 值得借鉴其 capture manager、region merge、invalidations 与边缘缓存，而非整套复制。
6. 三种主题 + 第四个无框主题的数量明确；“三种面板形态”名称在研究仓库并未有唯一证据，必须作为待确认项。
7. 无论主题如何变化，控件位置/图标/触控区域不可改变；主题切换入口位于设置；橙色强调色要清除。

结果：主题工程应先做 TextureView backdrop feasibility prototype，再进入 UI 大面积改造。

## 总结与限制

三轮内部审查之间未发现相互矛盾的根因结论。它们不是三位独立工程师的评审，也不是设备测试；本文件明确记录了工具能力限制，避免虚构“子人已审查”的证据。

下一轮真正代码变更后，应再次按三条路径做审查：
1. Camera2 request state 和 session lifecycle。
2. camera/encoder timestamp、flash Torch 与媒体轨道。
3. View hierarchy、backdrop capture、theme geometry 和动画。
每轮应记录具体 commit、被审文件、发现、修复、测试命令与 reviewer 身份。

## 四、代码修复后的第二轮三视角复核（2026-12-20）

说明：当前工具环境没有独立子代理派发入口；以下是三种独立工程视角的复核，不是三个真实子代理或外部人员签字。没有虚构子人已完成任务。

### 复核 A：原版 Smali / 反射匹配
- 核对原版 applyCommon(CaptureRequest.Builder)、applyZoom(CaptureRequest.Builder)、getFlashMode()I、updatePreview()V。
- 反射名称/参数匹配原版 Smali；getFlashMode 为 public final int。
- updatePreview hook 位于 previewBuilder/session 空值检查之前。
- 原 APK DEX 编译与 Smali patch 在 CI 成功；实际手机运行时行为仍未知。

### 复核 B：状态更新、Session 和 Torch
- 原 UI setter 更新 CameraController 状态后调用 updatePreview；hook 转发当前 Controller 对象给 patch bridge。
- bridge 检查 active controller identity，然后在 cameraHandler 更新正在录制的 repeating request。
- OFF/AUTO pulse 映射 OFF；Torch 映射 TORCH；更新不重建 Session。
- high-speed 路径不做完整 controls mirror；当前标准录制档位不选择 high-speed fallback。
- 单次触屏 AF_TRIGGER_START 尚未迁移，是明确未完成项。

### 复核 C：帧率/多输出与 MP4
- 1080p60 exact [60,60]；拒绝 [30,60]。
- 4K30 exact [30,30] 优先，否则允许 upper=30 的 bounded range，不允许 upper=60。
- 预览 SurfaceTexture 和编码器 MediaCodec 输出最短帧时长均参与筛选。
- Camera2 SENSOR_TIMESTAMP 与 MP4 muxer 成功写入的 sample PTS 分开统计。
- 三次原版 APK build success；当前 feature branch compile/tests/lint workflow 的最终状态需要复核。

### 结果与限制
- 三条源码审查线结论一致：当前代码比问题版完整，但 Camera2 HAL 输出和操作体验须由真机验收。
- 本轮未启动真实子代理；后续如有真实多代理工具或人类 reviewer，再附对应 reviewer 身份和报告。