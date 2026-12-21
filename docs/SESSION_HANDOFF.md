# Session Handoff — Hassle Kam 6.2 Camera Project

## 1. Current repository
- Repo: q15040934511-commits/ha-su-
- Branch: feature/hk62-video-profiles-60fps
- Latest code commit at this handoff: bd2f1fb3729711b4ca23a9870c7c0c82a1e6df59 (after documentation updates).
- Latest runtime source commit: 10b0c5a0daf12a790d3f75bad139ddee7c3890c8.
- CI workflow update commit: 12ca97ea80aa04522c1f2473545b3d9bd1b72723.
- Original base: Bai-2008/Hassle-Kam-CN commit 4dd5c4752a9a9e4e62d7c735a30a9e074ba6af6b.

## 2. Must-read docs
1. docs/PROJECT_MASTER_BRIEF.md — user’s full wording and unshortened objectives.
2. docs/VIDEO_RECORDING_CONTROL_AUDIT.md — video bug history, control-link matrix, current implementation state.
3. docs/THEME_AND_GLASS_DESIGN_SPEC.md — both screenshots, frosted glass design, theme requirements and research.
4. docs/THREE_PASS_CROSS_REVIEW.md — three review passes and limitation statement.
5. RESEARCH_LOG.md, docs/CODE_AUDIT.md, docs/UPGRADE_ROADMAP.md.

## 3. User's original priorities
- P0: solve video recording controls and frame rate; include zoom, EV/exposure, focus, manual shutter/ISO, WB, flash/Torch, EIS/OIS, output profile and actual MP4 FPS.
- 3 existing themes: black elaborate but less techy/more restrained; white elaborate with white frosted glass as primary inspiration; minimal black.
- Add fourth borderless theme: remove white corner brackets and outer frame decoration around camera preview.
- Both right-side panels (Edit panel and Settings grid) should become real translucent frosted glass.
- Preserve every button position, icon, function and touch area; no silent layout changes.
- Move theme selection into Settings. Bottom-left camera icon keeps original job and position.
- Settings should not use orange as primary accent; switches/sliders need natural elastic, interruptible motion.
- User remembers three panel/material forms, but names were not established by screenshots or the glass research repo. Do not invent confirmed names.

## 4. Video code changes

### Commit 39b42a51e606ccd3b5b4ecd045ec6f2139b9ee82
Purpose: connect original camera state and flashlight semantics to the active video request.
- prototype/CameraVideoSession.kt: receives original CameraController; rebuilds TEMPLATE_RECORD request by reusing the original private applyCommon(builder) and applyZoom(builder); adds updateOriginalControls to replace repeating request without rebuilding the session; maps PHOTO AUTO pulse to OFF and only the original Torch mode to TORCH.
- prototype/VideoRecordingController.kt: passes original camera controller and forwards UI control changes.
- video-patch/VideoPatchApplication.kt: adds static onOriginalCameraControlsChanged(Object), checks active controller identity, and passes original controller to recording controller.
- build-hasslekam-62-video.yml: copies VideoControlPolicy to DEX and inserts a Smali hook at the original CameraController.updatePreview() entry, before old Session null checks.
- Adds prototype/VideoControlPolicy.kt and VideoControlPolicyTest.kt.
Reason: the old UI still updated the original CameraController after its photo session was closed; the new video Session was not receiving those state changes.

### Commit 43eb916334ff7c3d588ac38fe5d63188d02c2efe
Purpose: strict frame-rate profile checks and final MP4 timing statistics.
- prototype/CameraFpsPolicy.kt: chooses SurfaceTexture preview size based on output min frame duration.
- video-patch/VideoPatchApplication.kt: requires an advertised normal AE range; checks encoder output and preview output duration; sets preview buffer size.
- prototype/VideoRecorder.kt: counts successful H.264 samples muxed into MP4 and measures final sample PTS, effective FPS, P50/P95 interval and long gaps.
- prototype/VideoRecordingController.kt: stores encoded stats after stop.
Reason: Camera2 sensor cadence and MediaFormat.KEY_FRAME_RATE alone do not prove the MP4 file’s frame cadence.

### Commit 10b0c5a0daf12a790d3f75bad139ddee7c3890c8
Purpose: preserve legitimate 4K30 camera capabilities without weakening the 60fps guarantee.
- 1080p60 requires normal AE range exactly [60,60], not [30,60].
- 4K30 prefers [30,30]; if unavailable, it may use a range capped at 30, such as [15,30], but not [30,60].
- The recording request validates the 60 and 30 cases differently.

### Commit 12ca97ea80aa04522c1f2473545b3d9bd1b72723
Purpose: validation workflow and accurate build notes.
- Updates the original APK build notes to explain actual controls, flash state and fps checks.
- Adds the current feature branch to prototype-compile.yml so Kotlin compilation, JVM tests, Android Lint and app debug assembly also run on this feature branch.

## 5. Current video state and remaining limits
- Normal recording request applies the original CameraController state through applyCommon/applyZoom; UI changes notify the active recording Session through updatePreview hook.
- Original flash mode mapping: 0 OFF -> OFF; 1 PHOTO AUTO/pulse -> OFF; 2 Torch -> TORCH if FLASH_INFO_AVAILABLE.
- 1080p60 requires exact [60,60]; 4K30 allows exact [30,30] or another range whose upper bound is exactly 30.
- Preview SurfaceTexture and MediaCodec encoder outputs are both checked for minimum frame duration. Selected preview size is applied to the TextureView SurfaceTexture before recording Session configuration.
- Camera2 SENSOR_TIMESTAMP and successful MP4 muxed sample PTS are measured separately.
- AF/AE regions are copied and automatic focus prefers CONTINUOUS_VIDEO; manual focus AF_OFF is preserved.
- Important gap: focusAt's one-shot AF_TRIGGER_START may still target the closed photo Session. If tap-to-focus fails on device, add a one-shot AF trigger to the active normal video Session and restore repeating.
- high-speed constrained recording does not mirror all original controls; normal 1080p60/4K30 profiles do not use it as fallback.
- EIS request/CaptureResult state exists, but actual visual stabilization is unverified; OIS is not independently implemented.
- None of the camera controls, Torch, 60fps or MP4 FPS have been validated on the user’s phone after these fixes.

## 6. Build evidence
| Run | Purpose | Result |
|---|---|---|
| 50644831644 | First controls and flash bridge APK | success |
| 50645386365 | Strict FPS and MP4 PTS APK | success |
| 50645550278 | 4K30 upper-30 profile APK | success |
| 50646250050 | Original APK UI render inspection | success |
| 50646250156 | Feature branch Kotlin compile/JVM tests/Lint/app assemble | in progress at time of this handoff; re-check |
| 50646250058 | Latest original APK build with corrected notes | in progress at time of this handoff; re-check |
- Built artifact ID: 17373119579.
- Artifact page: https://github.com/q15040934511-commits/ha-su-/actions/runs/50645550278/artifacts/17373119579
- APK size: 8,152,246 bytes.
- APK SHA-256: 329a6986106909108ba466b6e5541df04e9f54461caed911d8a9972bad652c45.
- Package: com.xpanmode.app.cn.video, can install alongside original app.
- GitHub workflow passed DEX build, Smali patch, APK rebuild, zipalign, apksigner verify and ZIP integrity.
- The latest APK is an Actions artifact, not a newly published permanent GitHub Release.

## 7. Glass research and theme status
- Primary source: q15040934511-commits/Adaptive-Frosted-Glass at main commit 202ae369693cbf22a5d5db7a4dbb4ece32cb36e.
- BlurView 4.0.0 (tag version-4.0.0, released 2026-10-25): View-based; TextureView blur support only on API31+; first prototype candidate, not integrated.
- Haze 2.2.0 (released 2026-12-02): Compose-only, Blur and refraction Glass; five preset blur levels, not the user's remembered three shapes.
- AndroidLiquidGlass/Backdrop 2.0.2 (released 2026-12-02): Compose Multiplatform; reference only for material/interaction, not direct old-UI integration.
- Telegram Android: reference for capture invalidation, multi-region merge and edge mask cache; four capture output modes do not mean four user themes.
- Current camera UI is a custom ViewGroup + TextureView. Do not replace it with Compose just to use a Compose glass library.
- No UI code has changed, no glass dependency is integrated, and no frosted panel has been implemented yet.

## 8. Three review passes and subagent limitation
- Pass A: original Smali method signatures, reflection call and hook placement.
- Pass B: cameraHandler ordering, request/session lifecycle and OFF/AUTO/TORCH flash behavior.
- Pass C: exact fps, 4K30 cap, preview/encoder durations and actual muxed sample PTS.
- Current tool environment has no independent subagent dispatch interface. These are three internal review perspectives, not three real subagents or external reviewers. Do not claim otherwise.

## 9. Next work order
1. Check final results of runs 50646250156 and 50646250058.
2. Install the latest APK and test zoom/EV/manual shutter/ISO/MF/WB/Torch during recording; test flash OFF/AUTO/TORCH before, during and after recording.
3. Test 1080p60 and 4K30; compare sensor FPS and MP4 FPS; inspect an exported MP4’s sample timestamps externally.
4. Verify touch focus; if needed, add one-shot AF_TRIGGER_START to the active video Session and restore repeating.
5. Verify EIS result and visual effect, photo-session restoration, audio sync and long recording stability.
6. Only after P0 is stable, prototype live backdrop capture on the original TextureView using BlurView vs the user’s adaptive-glass pipeline.
7. Implement four themes without moving button positions/icons/hit areas; add theme selector in Settings, remove orange primary accent, and implement natural spring-like interruptible switch/slider motion.

## 10. Explicitly unchanged this round
- No CameraLayout, DrawerView, PalettePanel, button, icon, theme color or layout modifications.
- No BlurView/Haze/Backdrop dependency added.
- No four theme implementation, no Settings theme entry, no borderless UI yet.
- No user phone tests on the new APK.
- No invented answer to the unknown three material forms.
## 11. Mature video architecture comparison
- Read docs/VIDEO_ARCHITECTURE_CASE_STUDIES.md before choosing another recording architecture.
- It compares official Android Camera2/CameraX samples, Google Jetpack Camera App, Open Camera, FadCam and WebRTC with fixed source commits and specific classes/methods.
- It documents which patterns are adopted (single source-of-truth controls, repeating request update, exact fps policy, CameraX feature-combination query, muxed sample PTS) and which approaches are too loose (range upper>=target as fixed FPS).
## 12. Final CI and APK handoff (2026-12-20)

- Latest repository branch HEAD: use the current feature branch head; this handoff intentionally does not hardcode a commit hash that may be superseded by documentation-only follow-up commits.
- Kotlin/source validation run 50646250156: success. Steps compile sources, run JVM tests, run Android Lint and assemble debug APK all succeeded.
- Final original Hassle Kam 6.2 APK run 50646931941: success. Download/verify exact Chinese base APK, compile helper DEX, patch original APK, write build notes and upload installable APK all succeeded.
- Final Artifact ID: 17374312028.
- Final Artifact URL: https://github.com/q15040934511-commits/ha-su-/actions/runs/50646931941/artifacts/17374312028.
- Final APK SHA-256: fee5321dea751ce627deccd86e29225a478763f1054509b2e184375885c5c684.
- APK size: 8,152,246 bytes; package: com.xpanmode.app.cn.video.
- Final build notes correctly distinguish fixed 1080p60 [60,60] from 4K30 bounded ranges (e.g. [15,30]); the latter can run below 30fps and must not be labeled fixed 30fps.
- Local extracted file path during this session: /mnt/data/hk62-final-release-candidate/HassleKam-6.2-Video-Test.apk.
- This is a GitHub Actions artifact, not a permanent GitHub Release. The workflow's apksigner verify and zip integrity steps passed.
- Device acceptance remains outstanding: zoom/EV/MF/ISO/shutter/WB, focus trigger, Torch switching, 60fps, 4K30, EIS, MP4 PTS external cross-check, audio sync and long recording.

## 13. 完成度审计补充（2026-12-21，优先阅读）

最新全面审计见 [docs/COMPLETION_GAP_AUDIT.md](COMPLETION_GAP_AUDIT.md)。若本文件较早章节中的摘要与该报告不同，以该审计中按源码与 Actions 日志复核后的信息为准。

关键纠正：
- 原版 APK 最新构建 run `50646931941` 成功；job log 记录的 APK SHA-256 是 `fee5321dea751ce627deccd86e29225a478763f1054509b2e184375885c5c684`。旧记录中的 `fee5321ed8d...` 是抄写错误。
- Actions Artifact digest `2c0d7431...` 是 ZIP 包摘要，不是 APK 摘要。Artifact ID `17374312028`，页面：https://github.com/q15040934511-commits/ha-su-/actions/runs/50646931941/artifacts/17374312028
- run `50646931941` 的构建 head 是 `c8011fb...`，当前 branch HEAD 是 `b80d29ec361632b7bd58d514504a9b39696a736a`。后续提交为文档更新；核心录像源码文件 blob SHA 与构建提交相同，所以运行时代码一致。
- 录像 request 已桥接 zoom、EV、手动曝光/ISO、MF、WB 和 Torch 映射；触屏 AF_TRIGGER_START、Torch CaptureResult 回读、SessionConfiguration 双输出探测、SurfaceTexture 原 buffer size 恢复、MediaExtractor 最终文件核验仍未完成。
- 1080p60 和 4K30 仅代表经过静态能力筛选后的请求档位，仍然没有用户手机实测；4K30 若采用 `[15,30]` 等范围，不保证实际固定 30fps。
- 主题任务仍未进入运行 UI：四套主题、两个实时毛玻璃面板、设置主题入口、移除橙色、开关滑块弹性动效均未实现。
- 三个独立子代理没有启动；目前只有三个内部审查视角。
- 上次回复中的本地 sandbox APK 路径在本次运行环境不存在，后续不要继续引用。使用上方 GitHub Artifact 页面，或先重新下载/物化并验证文件。



## 14. 2026-12-21 主题与录像运行时代码更新

### 已接入源码
- `video-patch/AdaptiveFrostedPanelDrawable.kt`：共享 TextureView 低分辨率背景采样、两轴 box blur、实时面板采样区域映射、中性 Tint、轻微 sheen 和边缘。
- `prototype/CameraThemePolicy.kt`：固定四个主题键：`black_complex`、`white_complex`、`minimal_black`、`borderless`。
- `video-patch/VideoPatchApplication.kt`：设置中增加四主题选择器；主题背景应用到 settings 根和已识别的 Palette/Edit/Drawer 根；日间系统默认白繁复、夜间默认黑繁复；设置卡片跟随主题；开关/分段选择器采用带轻微回弹的中断式 settle。
- 无框主题会通过自定义 View 类名、资源 ID、tag 和 description 识别取景框/角标装饰，并隐藏匹配的装饰 View；原按钮与点击区域不动。
- `prototype/VideoFileVerifier.kt`：最终 MP4 重新用 MediaExtractor 读取视频轨道的帧样本和 PTS。
- `CameraSessionSupportProbe.kt` 已加入原 APK helper DEX 复制清单；录制 Surface 准备后在启动 Session 前探测 Preview + Encoder 组合。
- 原 `focusAt(FFFZ)` 增加 Smali hook，原始 AF/AE 区域状态排队更新后触发视频 Session 的单次 AF_START。
- `CaptureResult.FLASH_STATE` 已在录像回调读取；原闪光状态 0/1/2 对应录像 OFF/OFF/TORCH。

### 版本发布流程
- 新版构建成功后自动验证 APK、删除旧 tag `v6.2-camera-experiment-2026-12-20` 和 `v6.2-video-profiles-60fps-test`，再创建新的预发行版。
- `.github/workflows/publish-camera-replacement.yml` 已同时放在 feature branch 与默认分支 main；workflow_run 要在默认分支存在才能被 GitHub 调度。

### LUT
- 已新增 `docs/LUT_CURATED_CATALOG.md`，整理星空、银河、极光、霓虹夜景、暖色路灯、自然风景、人像和科幻氛围 LUT。全部按 `.cube` 导入；ZIP 需先解压。
- 用户应从原版 LUT 面板的 `+添加 LUT` 导入；本轮没有把第三方受版权限制的 LUT 原文件捆绑进 APK。

### 需要继续验收 / 可能需调整
- 无框 View 匹配依赖运行时 View 类名、资源名和 tag；若原版取景线是直接由 CameraLayout Canvas 绘制而非独立 View，仍需对 CameraLayout 绘制路径加专门开关。
- 面板玻璃采样使用 TextureView 实时图像并映射到面板与预览的屏幕重叠区域；预览区域以外使用自适应中性底色。
- 需在后续构建日志中确认 Kotlin/D8/Smali/APK 全链路通过，并根据渲染截图调整玻璃透明度、采样频率和文本对比度。


## 15. 用户要求本地优先构建（2026-12-21）

- 用户明确要求：能不用 GitHub Actions 就不用，优先在助手侧本地 Linux 运行源码编译、单元测试、APK 打包。
- 本地环境实查：JDK 21、Kotlin 1.9.0 可用；Gradle、Android SDK、android.jar、Android build-tools、Apktool 均缺失；容器访问 GitHub 的 DNS 解析失败。
- 本地已经完成 11 项纯 Kotlin 策略断言，主题与录像纯策略全部通过。
- 毛玻璃核心 Drawable/Sampler 使用最小 Android API stub 的 Kotlin 语法/类型形状检查通过。
- 原版 CameraController.smali 的 focusAt(FFFZ)V 签名、Handler post 顺序与 hook 插入静态检查通过。
- 上述并非 Android SDK 完整编译或 APK 打包。必须先取得本地 Android SDK/Gradle/Apktool 才能完成完整离线构建。
- 自动替换旧发行版的 workflow 已从 main 与 feature branch 删除。后续代码提交使用 [skip ci]，避免默认触发 Actions。
- 详细记录：`docs/LOCAL_BUILD_STATUS.md`。

