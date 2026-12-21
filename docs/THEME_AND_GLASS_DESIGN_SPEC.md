# 毛玻璃主题与 UI 设计规范

> 目标：在不改变原相机控件位置、图标、触控区域和功能语义的前提下，重做右侧编辑/设置面板的材质、颜色、层次与交互。此文档是主题设计与研究决策，不代表主题已经实现。

## 1. 两张截图的界面观察

### 截图 A：编辑面板
右侧为竖向编辑面板，包含：
- 顶部“编辑”标题、重置与关闭；
- “保存为滤镜”操作；
- 相机分组标题；
- EV 滑块；
- 快门速度滑块/自动状态；
- ISO 滑块/自动状态；
- 白平衡滑块/自动状态；
- AF/MF 状态行。
左侧预览仍能看到 EV 标尺和取景边框。面板是深色圆角、边缘较厚、橙色强调的玻璃/卡片视觉。

### 截图 B：设置功能网格
右侧为设置抽屉，含多个相机功能图标与两行/三行项目：
- 4:3（X2D II）；
- 相框；
- 拍摄效果与音效；
- High quality；
- HQ RAW；
- UP / Ultra pixel；
- 双重曝光；
- Live Art；
- 定时器；
- Night ART；
- 构图网格。
图标、标题、次级状态组成网格。面板偏暖黑/褐色，透明感不足，功能图标和文字仍是原始布局。
两张图片均以 1536×691 为参考截图画布；主题重做不能据此把所有控件重新排版。

## 2. 固定主题总数：三种现有主题 + 一种新增主题

### 主题 A：黑色繁复主题（重新克制化）
- 继续使用深色外观，但面板要是真正能看到背后预览环境的暗色磨砂。
- 去掉过量科技线、橙色边框、粗亮描边和高对比装饰。
- 保留复杂功能密度与当前信息层级，让视觉更平静、简朴、精致。
- 文字和图标用柔白/中性灰分级；状态强调用灰白/浅银，不用橙色。

### 主题 B：白色繁复主题（主要创作灵感）
- 半透明中性白/微暖白为基础，背景内容经过柔和漫射后仍能辨认。
- 面板边缘很轻，不使用明显白色粗描边；阴影只负责分层，不做浮夸悬浮卡片。
- 主文字使用深灰/近黑，次级文字使用中灰；图标维持原图形、原位置、原尺寸基线。
- 滑块轨道、thumb、选中/禁用状态做细腻明度差，不使用橙色。
- 这是本项目主视觉方向，但不能以增加白色遮罩的不透明度来“假装毛玻璃”。

### 主题 C：极简黑色主题
- 以深黑、低装饰和高可读为目标。
- 隐去不必要的边框、阴影和分割线；功能图标和现有空间位置不变。
- 面板玻璃仍有背景漫射和适当透明度，但视觉层级更轻。
- 不能因为极简就删功能、缩小触控热区或移动按钮。

### 主题 D：新增无框主题
- 去掉相机预览周围的外框线/边框装饰。
- 去掉预览区域四角白色 L 形取景角框（用户截图中可见的白色角标）。
- 让取景画面更加完整、干净、无框。
- 所有原有按钮位置、图标、触控区域保持不变；预览图像本身的尺寸、方向、裁切与相机输出不因装饰隐藏而改变。
- 控件浮在环境上时仍需有足够可读性，不能以移除边框为由损失状态反馈。

## 3. 控件布局与图标的不可变约束

- 每个原有软件按钮的位置不变。
- 图标不换、不重绘成另一套、不改语义。
- 原功能不删。
- 原控件的触控命中区域不缩小。
- 面板可以改背景材质、颜色、阴影、分隔线、圆角、字色和状态动画。
- 主题切换入口进入“设置”面板；不再依赖左下角的小摄像机按钮进行主题切换。左下角摄像机按钮保留其原有相机功能和位置，不应被挪作主题选择。
- 主题选择项本身应放在设置中，并使用新主题的玻璃表面和动效。

## 4. 毛玻璃的材质标准

本项目以用户自己的 `Adaptive-Frosted-Glass` 仓库为第一研究依据。其明确的目标是：
- 真实背景输入，不是静态预模糊图；
- 细腻漫射优先，保留背景的大尺度层次；
- 中性白磨砂为主，不接受厚重、彩色和不透明模糊块；
- 背景亮度、颜色、对比度发生变化时，表面自然响应且无闪烁；
- 微颗粒应低强度、空间稳定，默认关闭，不能随帧随机闪；
- 边缘光与阴影克制，不做塑料描边；
- 折射、色散、液态变形是高级实验，不是默认风格。

材质应拆为互相独立的层：
1. Backdrop source：真实后方内容输入。
2. Diffusion：细腻、可控、可测的背景漫射。
3. Neutral surface tint：中性白/暗色表面色调。
4. Adaptive response：背景亮度/对比度驱动的连续参数映射与时间平滑。
5. Microtexture：空间固定的轻颗粒；如果不改善质量则关闭。
6. Edge response：轻微的内侧边缘光/暗部，不使用粗描边。
7. Optional optics：极轻 lens/refraction 实验，默认关闭。

不能把模糊、染色、纹理、边缘光放在一个不可解释的大 Shader 里一次性同时调参。每层要可独立开关、可进行 A/B 对照。

## 5. “三种面板形态”的状态

用户记得右侧面板毛玻璃有三种形态，但当前两张截图和研究库不能唯一确定该三种形态的名字。已核对的参考记录：
- Haze 将 Blur 与 Glass 作为不同效果家族；它不是用户所说的三种面板形态清单。
- Backdrop 的 Blur、Lens、Progressive Blur 是不同效果/遮罩机制，也不能简单算成三款面板材质。
- Telegram GlassCaptureSourceCanvas 有四类 SourceIndex：BLURRED、GLASS、FROSTED_GLASS、FROSTED_FILTERED；这是捕获输出类型，不等于四种主题。
因此暂不把任何三类写成“用户已确认”。可用于研究的候选分档是：
- 形态 1：标准细腻磨砂（基础漫射）。
- 形态 2：自适应磨砂（环境亮度/对比度响应）。
- 形态 3：精细边缘光学磨砂（轻边缘响应，可关闭折射）。
这三类是待确认的试验分档，而不是已定稿要求。

## 6. UI 框架与背景采集现状

原版 `CameraLayout` 是自定义 `ViewGroup`，创建原生 `TextureView` 作为相机预览；同一层级还拥有 `DrawerView`、`PalettePanel`、`EvView`、`ZoomLadderView`、`IconButtonView`、`FrameOverlayView` 等自定义控件。因此：

- 不能把 Compose 专用库当作可直接插入的 View 背景方案。
- 需要先确定截图 A/B 分别对应的 View 节点和绘制边界。
- 玻璃层采集输入必须来自相机预览后方的正确层级，不能捕获自己的最终效果导致递归。
- 相机预览是 TextureView，和 SurfaceView 不是同一类合成路径；第三方模糊库对 TextureView 的支持条件必须逐条核验。
- 必须测试面板打开、滚动、拖动滑块、动态取景和主题变化时背景采样是否更新；也要测绘制延迟和 UI jank。

## 7. 外部参考项目比较

### 7.1 用户自己的 Adaptive-Frosted-Glass
仓库：https://github.com/q15040934511-commits/Adaptive-Frosted-Glass  
当前主分支基线 commit：`202bae369693cbf22a5d5db7a4dbb4ece32cb36e`

采用其研究方法与原则：
- 先验证背景采集，再做 Shader；
- 背景 source、玻璃效果和前景内容分层；
- 采样区域、亮度统计和时间平滑独立；
- 模糊与 tint 分开；
- 性能记录 frame-time、内存、温度和设备状态；
- 失败模式与 fallback 有记录。
此仓库是本项目毛玻璃的首要研究来源，但并不是已经集成到 Hassle Kam 的 Android 代码。

### 7.2 BlurView
仓库：https://github.com/Dimezis/BlurView  
本次检索的 README 明确说明它面向 Android View 层级，使用 BlurTarget 和 BlurView；API 31+ 使用 RenderNode/系统渲染路径，API 29–30 使用 OpenGL；它对 TextureView 的支持限定为 API 31+，SurfaceView-based 内容则不能模糊。当前相机使用 TextureView，所以它是值得优先做原型验证的 View 路线，但不能直接宣布已适配相机帧。

待做：锁定 release tag/commit、阅读 BlurView 4.0.0 的具体实现/许可证、在原 CameraLayout 的 TextureView 上验证背景完整性、动态更新、边缘、尺寸和性能。

### 7.3 Haze
仓库：https://github.com/chrisbanes/haze  
Haze 是 Compose Multiplatform/Jetpack Compose 的 Blur/Glass 框架，采用显式 source/effect 分离。2.3.0 发布于 2026-12-16；该版本要求 Android API 24+、compile SDK 37.1+ 和 Compose Multiplatform 1.13.0。当前相机原版 UI 是自定义 ViewGroup，因此 Haze 可作为架构/材质参考，暂不作为可直接加入旧 UI 的依赖。

### 7.4 Backdrop / AndroidLiquidGlass
仓库：https://github.com/Kyant0/AndroidLiquidGlass  
研究版 2.0.2，源码 commit `28df770f7a7b4e5aec58b3a27e4e242c72739625`。它提供 drawBackdrop、Blur、ColorMatrix、Lens、AdaptiveLuminanceGlass、Progressive Blur 和 Shader/SDF 机制。对本项目最重要的是亮度自适应和效果链分层；强折射不作为默认样式。它是 Compose/AGSL 路线，不能不经工程适配就直接复制到 View。

### 7.5 Telegram Android
仓库：https://github.com/TelegramMessenger/Telegram-Android  
研究提交：`4a0740dc2a41e53bbb563eee9dafdcf3999bb8d7`。其 GlassEngine 管理玻璃区域、capture invalidation、多玻璃区域合并；GlassCaptureSourceCanvas 提供不同处理输出；GlassRimRenderer 分层绘制并缓存边缘 mask。它最值得借鉴的是产品级架构和资源管理，不是直接复制整套实现。

## 8. 主题色与表面设计方向

以下是设计方向，不是尚未渲染验证的最终 RGBA 数值：

| 主题 | 面板表面 | 文字 | 强调状态 | 边缘/阴影 |
|---|---|---|---|---|
| 黑色繁复 | 中性烟黑半透明磨砂，必须能看见后方内容 | 柔白/中灰 | 浅银/高明度中性灰 | 极弱内边缘和柔和投影 |
| 白色繁复 | 中性或微暖白透明磨砂 | 炭灰/中灰 | 深浅中性差值，不用橙色 | 极弱亮边、轻微环境阴影 |
| 极简黑色 | 低装饰暗玻璃，不做厚重卡片 | 白/灰 | 低饱和亮灰 | 少量或无边线 |
| 无框主题 | 无取景角框；面板继续保持透明磨砂 | 根据背景自适应对比 | 极少中性强调 | 不再画相机四周装饰框 |

精确透明度、模糊半径、采样比例、边缘高光和阴影参数必须通过截图对照和真实设备帧时间测试选出，不能先凭感觉写一组数字并声称最优。

## 9. 开关、滑块和动态交互

- 现有控件位置、图标和语义不变。
- 交互使用当前值和速度进行中断式动画，不使用固定时长 tween 把每次点击硬排队。
- 若继续使用原生 View 控件，可评估 AndroidX `SpringAnimation` / `SpringForce`；它支持持续位置与速度的弹簧运动，目标变化时可用 `animateToFinalPosition()` 更新目标。
- 若将来有明确 Compose 层，再用 Compose `spring`；Compose 官方文档说明 spring 会考虑当前速度，因此可以中断并自然转向新目标。
- 不能只做“开关 thumb 变快”，还要检查轨道、thumb scale、触觉反馈、disabled/pressed/focused 状态和 reduce-motion。
- 动画不影响触控命中与逻辑状态；逻辑状态应先更新，视觉弹性随后跟随。

## 10. 主题实施顺序

1. 定位截图 A/B 的具体 View、Drawable、尺寸、绘制入口及主题状态来源。
2. 为三个现有主题建立同布局视觉 token 和截图基线；同时建立无框主题基线。
3. 验证 TextureView 背景可否被捕获/模糊；做 BlurView 原型与应用自有 pipeline 对照。
4. 做三种候选材质的并排对照（基础磨砂、自适应磨砂、精细边缘磨砂），保留可关闭选项。
5. 选择质量最好且真实设备帧时间、内存、热状态可接受的方案。
6. 实现主题设置入口、持久化、圆角裁切、背景采样、fallback、弹性开关和主题预览。
7. 逐屏对照截图：位置、图标、文字层级、控件 hit rect、浅/暗背景对比度。
8. 最终真机录屏和长时间滚动/打开面板测试。

## 11. 当前未完成项

- 还没有修改原版 UI 颜色或面板代码。
- 还没有集成任何毛玻璃库。
- 还没有在目标机上验证 BlurView 对 TextureView 相机预览的采样质量。
- 还没有完成三个候选玻璃形态的对照原型。
- 还没有确定“三种面板形态”的用户原始定义。
- 还没有开发三个现有主题和第四个无框主题。
- 还没有把主题切换入口移到设置。
- 还没有替换橙色强调色。
- 还没有实现具有弹簧中断能力的开关/滑块动效。

## 12. 验收要求

- 截图 A/B 的所有按钮坐标和图标不变。
- 三个旧主题和新无框主题都能打开两个右侧面板。
- 无橙色主强调色。
- 玻璃背景能随 TextureView 后面的相机画面动态更新，不是静态蒙版。
- 无边缘漏色、自捕获递归、明显拖影或闪烁。
- 滑块拖动连续、开关有弹性且可中断。
- 关闭主题/玻璃效果时相机功能仍工作，低版本/不支持场景有清楚 fallback。
- 性能数据必须与设备/API、构建 commit、场景和温度一起记录。

## 13. 最新外部参考版本校准（2026-12-20）

本轮按 GitHub Releases/tag 重新核对版本，不用旧 README 的版本号推断当前版本。

### BlurView 4.0.0
- 仓库：https://github.com/Dimezis/BlurView
- Release tag：version-4.0.0，发布于 2026-10-25，Apache-2.0。
- 原生 Android View 层级动态模糊；BlurTarget 提供背景 source，BlurView 绘制采样结果。
- 官方 README 明确 TextureView 仅 API31+ 支持模糊，SurfaceView-based 内容无法模糊。API31+ 使用系统 RenderEffect/RenderNode 路径；API29–30 使用 OpenGL；更旧路径使用 RenderScript。
- 与当前 ViewGroup + TextureView 最接近，因此作为第一原型候选；尚未验证当前相机 TextureView 的具体合成输出能否完整采到，不得称为已集成/已兼容。

### Haze 2.2.0（历史研究快照，已不是最新版本）
- 仓库：https://github.com/chrisbanes/haze
- Release 2.2.0，发布于 2026-12-02；Compose Multiplatform / Jetpack Compose。
- Haze 2 提供 source-backed Blur 与 refraction-driven Glass 两个效果家族；Blur Materials 预设有 ultraThin、thin、regular、thick、ultraThick 五档。
- README 相机指南要求预览像素处于同一个 Compose graphics layer 的 hazeSource；CameraX PreviewView 要 COMPATIBLE implementation；SurfaceView 无法 capture。
- 当前旧相机是自定义 ViewGroup，因此 Haze 作为材质/架构参考，不直接作为旧面板运行时依赖。之前草稿出现 2.3.0 属于错误，本文件以实际 release 2.2.0 为准。

### AndroidLiquidGlass / Backdrop 2.0.2
- 仓库：https://github.com/Kyant0/AndroidLiquidGlass
- Release 2.0.2，发布于 2026-12-02；Compose Multiplatform。
- 提供 LiquidButton、LiquidToggle、LiquidSlider、LiquidBottomTabs 等组件样例及玻璃、折射与 Shader 能力。
- 可参考交互组件与光线/材质层；但用户希望整体简朴、白色磨砂为主，强折射不作为默认方向。当前 UI 非 Compose，因此不直接接入。

### “三种形态”核实结果
- 用户自己的 Adaptive-Frosted-Glass 研究仓库没有唯一列出用户记忆里的三种面板形态名称。
- Haze 五档 Blur Material、Backdrop 的效果机制、Telegram 的四类 capture output 都是不同概念，不能冒充用户要求的“三种面板形态”。
- 当前仅把基础磨砂、自适应磨砂、精细边缘磨砂作为研究候选；它们不是用户已确认的名称。
- 本轮没有集成 BlurView/Haze/Backdrop，也没有修改主题运行代码。

## 14. 外部项目版本校准（2026-12-21）

此前文档主要按 Haze 2.2.0 记录，但它已不是当前最新版本。Haze 官方 CHANGELOG 记录 **2.3.0 于 2026-12-16 发布**。2.3.0 调整了 Android 最低 API 与编译环境要求，并改进 Progressive Blur、多层 Glass 的性能实现。官方记录：https://github.com/chrisbanes/haze/blob/main/CHANGELOG.md

当前工程适配结论：
- `video-patch/patch` 使用 `compileSdk = 34`、`minSdk = 29`，原相机 UI 是 ViewGroup + TextureView。
- Haze 2.3.0 属于 Compose/Compose Multiplatform 效果体系，并要求更新的 compile SDK / Compose 版本；不能直接当作现有 View 面板的即插即用依赖。Haze 继续作为源码和材质设计参考。
- Backdrop 2.0.2 同样是 Compose Multiplatform/AGSL 路线，适合借鉴背景采样、环境亮度映射、Blur/Tint/Lens 分层，不应直接套用强折射默认风格。
- BlurView 4.0.0 是现有 View 架构中最值得先做兼容性基线的候选，但其官方 README 明确说明 TextureView 模糊只在 API 31+ 可用；本项目 minSdk 29，因此 API 29–30 必须设计降级方案。它只是第一轮可行性候选，不是最终材质定案。
- Telegram Android 的 GlassEngine / CaptureSource 作为区域采集、缓存和失效管理参考；真正难点仍是可靠、低延迟地取得相机 TextureView 背景，而不是给面板加一个半透明白色 Drawable。

版本链接：
- Haze 2.3.0：https://github.com/chrisbanes/haze/blob/main/CHANGELOG.md
- BlurView 4.0.0：https://github.com/Dimezis/BlurView/releases
- Backdrop 2.0.2：https://github.com/Kyant0/AndroidLiquidGlass/releases/tag/2.0.2

“三种面板形态”的具体名称仍然没有从用户自己的研究库或截图中确认。本文中的基础磨砂、自适应磨砂、精细边缘磨砂均为待比较候选，不是已确认的用户命名。


## 15. 2026-12-21 主题运行时代码现状

已新增四主题策略并接入原相机扩展：
- 黑色繁复：暗色中性磨砂，低装饰。
- 白色繁复：中性白磨砂，作为日间默认方向。
- 极简黑色：深黑低装饰。
- 无框：沿用当前中性磨砂参数，关闭可识别的 viewfinder/frame/corner 独立装饰 View。

运行时新增一个共享 TextureView 背景采样器：320px 量级缩小、两轴 box blur、约 90ms 更新一次；所有面板共享同一张模糊快照，避免每个面板重复采样。Drawable 按 panel 与 TextureView 的屏幕坐标交集绘制背景采样，并叠加主题 Tint、sheen 和边缘。

当前接入位置：
- settings 根容器；
- 原始 UI 类名/字段可识别的 PalettePanel / EditPanel / DrawerPanel；
- 本项目新增的拍摄模式、录像规格、显影瞬间和主题卡片。

**重要边界：** 如果某条取景框线是直接在 CameraLayout.onDraw(Canvas) 中绘制，而不是独立 View，本版基于 View/资源 ID 的识别不会自动消除那一段；需继续检查 CameraLayout 的实际 draw 路径并加专门开关。该项已作为后续代码审查重点。

## 16. 主题验收基准

- 四个主题键有 JVM 单元测试。
- 面板背景必须是真实 TextureView 输入的动态漫射，不接受纯色白蒙版冒充。
- 采样只对预览/面板重叠部分重采样；预览以外区域使用统一的中性磨砂底色。
- 不能移动原始按钮、图标或触控区域。
- 不改变 LUT、编辑面板、取景曝光尺和快门的原有布局关系。
- 所有设置面板强调色改用主题中性调色，不再以橙色作为本次新增控件主强调色。


## 17. 本地复核后的主题接入修正（2026-12-21）

- `collectThemePanelRoots()` 已从只接受 `ViewGroup` 改为收集 `View`，避免原版的 `DrawerView`（若不是 ViewGroup 子类）漏掉背景层。
- 反射查找会同时遍历 MainActivity 和其 `ui` / CameraLayout 对象；已从原版 CameraLayout Smali 确认存在字段 `palette: PalettePanel`、`drawer: DrawerView`、`frame: FrameOverlayView`。
- 主题会设置 CameraLayout 的整体底色；PalettePanel、DrawerView 和 Settings 根控件都可以绑定磨砂背景。
- 通过 `FrameOverlayView` 类名识别原白色取景边框装饰并隐藏，而不改变快门、缩放、EV、LUT 等控件的位置。
- 背景采样维持 320px 级别低分辨率；像素 blur 已改由独立单线程 Executor 执行，主线程只负责 TextureView 快照和应用结果；AtomicBoolean 限制队列最多积压一帧，generation token 防止暂停/重启后的旧结果覆盖新帧。
- 原设置中的两块黑色硬编码录像卡片已去除；主题强调色均为中性灰/暖灰，不再使用旧橙色色值。

