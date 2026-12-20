# 技术检查记录

## 本轮新增代码

1. 新增 `CameraLifecycleCoordinator.kt`，统一管理 CameraDevice 打开、照片预览、录像启动/停止和关闭流程。
2. 加入 CameraDevice 的 `onDisconnected`、`onError`、`onClosed` 处理，异常时进入资源收尾流程。
3. 照片与录像模式切换前，先关闭旧 CameraCaptureSession，再关闭其 ImageReader；模式转换期间阻止重复关闭抢跑。
4. 关闭请求支持录像准备阶段取消、录制中正常停止，以及正在停止时等待收尾。
5. 新增 `CameraPhotoQualityPolicy.kt`：选择相机公开支持的最大 JPEG 或 RAW_SENSOR 输出尺寸；JPEG quality 设为 100；只在设备公开支持时启用高质量降噪、锐化、热像素与 shading 模式。
6. 新增 `CameraPhotoCapturePipeline.kt`：实际采集 JPEG 并直接保存 ImageReader 输出；RAW_SENSOR 通过 `DngCreator` 保存为 DNG；写文件放在独立执行器，失败时清理不完整文件。
7. 新增 `VideoRecordingController.cancel()`，供设备断开和宿主关闭时结束录制准备或丢弃未完成临时文件。
8. CameraDevice 打开前以及读取特征前显式检查 CAMERA 权限，防止权限被拒绝或运行中撤销时继续访问。

## 先前已修复

- Camera2 配置失败时等待 `onClosed()`，避免提前释放编码器 Surface。
- 无可用预览尺寸时返回空结果，不伪造 1280×720 默认尺寸。
- MediaCodec EOS 排空增加 10 秒超时。
- MediaStore 发布完成时检查 `IS_PENDING=0` 更新结果。
- 正常停止录像时先停止 repeating request，完成 EOS 与 MP4 封装，再关闭 Session，最后释放编码器 Surface。
- 录像启动前拒绝已存在的目标文件，避免初始化失败时误删旧文件。
- Session 关闭回调幂等化，支持重复关闭及多个等待回调。
- 录像 Session 意外关闭时通知控制器执行资源清理。

## CI 记录

- `50610051986`：照片质量策略 Kotlin 编译与 Android Lint 成功。
- `50610055095`：JPEG / RAW-DNG 采集管线 Kotlin 编译与 Android Lint 成功。
- `50610159225`：生命周期协调器 Kotlin 编译成功，但 Android Lint 因缺少显式 CAMERA 权限检查失败。
- 后续提交 `5ce191bf6f7e278b5b5156fdebc70f1d26b81f23` 已补上权限检查；该版本的 CI 结果以 GitHub Actions 最新运行记录为准。
- Kotlin 编译、Android Lint、真机运行是不同层级的检查，不互相替代。

## 当前明确未完成的源码

- AAC 音频采集、音画同步与录像暂停/恢复。
- 完整相机应用 UI、权限申请界面、相机切换控件和安装包工程。
- 自动化状态机测试仍需补充；目标设备实测统一放在源码开发完成之后。

## 最终设备验收

等源码和应用接入全部完成后，再集中检查目标设备的镜头选择、照片保存、DNG 文件可读性、视频播放完整性、模式切换和异常恢复。不在当前开发阶段安排重复的长时间帧率跑分。
