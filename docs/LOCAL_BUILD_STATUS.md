# 本地编译与验证记录

> 日期：2026-12-21  
> 分支：feature/hk62-video-profiles-60fps

## 本轮执行方式

用户明确要求优先使用助手侧本地 Linux，不把 GitHub Actions 当作默认构建环境。本轮按此要求检查本地工具并运行可执行的本地验证。

## 本地环境检查

| 工具/条件 | 结果 |
|---|---|
| Linux shell | 可用 |
| Git | 已安装 |
| JDK | OpenJDK 21.0.12 |
| Kotlin 编译器 | kotlinc 1.9.0 |
| Gradle | 未安装 |
| Android SDK / ANDROID_HOME | 不存在 |
| Android SDK android.jar | 未找到 |
| Android build-tools / apksigner | 未找到 |
| apktool | 未找到 |
| GitHub 外网 DNS | 本机执行 `git clone` 时解析 github.com 失败 |

所以当前本地容器能执行纯 Kotlin/JVM 编译和可运行测试，但无法完整运行 Android Gradle 构建、D8、Apktool、zipalign、apksigner，也无法从外网自行补齐 Android SDK。

## 本地实际完成的验证

### 1. 纯 Kotlin 策略编译与断言

把当前分支的 `CameraThemePolicy` 与 `VideoControlPolicy` 逻辑置入本地检查目录，使用本地 kotlinc 编译并运行断言。

**结果：11 项断言全部通过。**

覆盖内容：
- 四套主题 key 完整且唯一；
- 未知主题回退白色繁复；
- 无框主题属性正确；
- 新主题强调色不再使用旧橙色；
- PHOTO AUTO 不会被错误映射为 Torch；
- Torch 模式映射正确；
- `[30,60]` 不会被判断为固定 60fps；
- `[60,60]` 固定帧率判断正确；
- 30fps 上限范围识别正确；
- 多路输出的最短帧时长边界判断正确；
- 通过样本数与 PTS 计算平均 FPS 的纯逻辑正确。

### 2. 毛玻璃核心类的本地 Kotlin 语法检查

将主题策略和 `AdaptiveFrostedPanelDrawable` / `FrostedBackdropSampler` 核心代码使用最小 Android API 形状的本地 stub 编译。

**结果：Kotlin 编译通过，无 error。**

这一步只验证 Kotlin 源码结构、类型调用关系和线程处理代码能通过编译；stub 不是 Android SDK，不代表已经完成官方 `android.jar` 下的完整构建。

### 3. 原版 Smali 对焦入口检查

对本地已有的原版 `CameraController.smali` 执行正则匹配和插入检查：
- 确认方法签名 `focusAt(FFFZ)V` 存在；
- 方法体只有一个 `return-void`；
- 原代码先向 Handler post 对焦更新；
- 在 return 前插入的 hook 使用 `p0` 原控制器实例；
- 本地生成文本中 hook 成功插入一次。

**结果：入口匹配、顺序与寄存器使用检查通过。**

未运行 Smali assembler，因此不把这项说成 DEX 最终组装成功。

## 本轮代码修复

- `FrostedBackdropSampler` 的像素模糊计算从主线程移到单线程后台 Executor，限制并发只处理一帧，使用 generation token 避免停止/重启后的旧任务覆盖新帧。
- 设置界面中残留的两块固定黑色规格卡片背景已移除，避免白色日间页面仍出现纯黑卡片。
- 移除了未再使用的橙色常量。
- 录像代码新增双输出 Session 能力探测、tap focus AF_START、CaptureResult FLASH_STATE 读取和最终 MP4 MediaExtractor 复核。
- 新的四主题选择和毛玻璃 Drawable 在当前分支源码中；当前分支的源码不是已成功构建 APK 的那个旧 commit。

## GitHub Actions 的处理

- 本轮早些时候为了尽快构建曾修改过 Actions；之后按用户要求恢复为没有新加 Maven 重试/镜像/并发控制的原构建方式。
- 自动删除旧预发行版的 `publish-camera-replacement.yml` 已从 feature branch 和默认分支 main 删除。
- 由于该工作流在删除前已经触发，GitHub Releases 列表出现了三条同名新预发行版；两条旧测试发行版已经被替换。
- 当前连接的 GitHub 工具不提供删除 Release 对象的动作，所以未声称已清理这三条新预发行版。后续保留最靠后的候选作为临时包，等待真正由当前源代码生成的新 APK 后再整理发行记录。

## 当前状态

- 本地 JVM 级策略检查：完成。
- 毛玻璃 Kotlin 核心类（stub API）编译检查：完成。
- 原版 AF hook 入口静态检查：完成。
- 完整 Android helper DEX 构建：受本地缺少 Gradle/Android SDK 阻塞。
- 修改后原版 APK 构建、签名、zipalign：尚未完成。
- 当前代码没有被误标成“本地 APK 构建成功”。

## 下一步本地运行条件

要在此容器完成真正 APK 构建，至少需要本地提供/挂载：
- Gradle 8.7；
- JDK 17（或确认 AGP 8.5.2 在 JDK 21 下工作）；
- Android SDK Platform 34；
- Android Build Tools 34.0.0；
- Apktool 2.10.0；
- 原版基础 APK（已有 checksum 校验值）。

一旦这些工具和基础 APK 在本地可见，就能直接运行仓库的 build 命令和 Smali/D8/签名步骤，不需要把任务交给 Actions。


## 后续主题修订补充

- 低分辨率图像 blur 移到单线程后台执行。
- 应用主题时读取 MainActivity 与 CameraLayout 内字段，收集 View 类型的原生面板。
- 相机主界面底色和设置容器跟随黑/白主题；原 FrameOverlayView 可被无框主题隐藏。
- 设置主题强调色用主题中性 accent。
