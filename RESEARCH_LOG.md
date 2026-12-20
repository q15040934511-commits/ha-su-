# 技术检查记录

## 已实现的第一阶段：生命周期与资源管理

1. 新增 `CameraLifecycleCoordinator.kt`，统一管理 CameraDevice 打开、照片预览、录像启动/停止和关闭流程。
2. 接入 CameraDevice 的 `onDisconnected`、`onError`、`onClosed` 处理；异常时进入资源收尾流程。
3. 通过打开代次标识过滤旧 CameraDevice 回调，避免旧设备的延迟回调影响新设备。
4. 照片与录像模式切换前先关闭旧 CameraCaptureSession，再关闭 ImageReader，完成后才创建新模式。
5. 增加宿主停止/恢复接口；恢复请求若遇到旧设备仍在关闭，会等待关闭完成后重新打开。
6. 录像准备阶段取消、录制中正常停止、设备错误时取消和编码器资源回收。
7. 照片、录像 Session 关闭回调幂等化；支持重复关闭和多个关闭等待回调。
8. 相机打开前检查 CAMERA 权限，处理权限未授予或运行中撤销。
9. 照片 JPEG 缓冲在 Camera Handler 上复制后立即释放；RAW/DNG 写入期间保留 Image，直到异步 DNG 保存结束后才关闭 ImageReader。
10. 照片与录像目标文件使用 `createNewFile()` 原子占位，只清理当前流程明确拥有的文件，避免初始化失败时误删用户已有文件。

## 已实现的第三阶段：照片质量源码

1. 新增 `CameraPhotoQualityPolicy.kt`，选择 Camera2 公布的最大 JPEG 或 RAW_SENSOR 输出尺寸。
2. JPEG 请求设置 quality 100；直接保存 Camera2 JPEG 输出，不进行二次 JPEG 压缩。
3. 设备公开支持时启用高质量降噪、Edge、Hot Pixel 和 Shading 模式。
4. RAW_SENSOR 输出使用 `DngCreator` 保存为 DNG，不把 RAW 转成有损 JPEG。
5. 根据前/后摄像头传感器方向与设备方向计算照片方向，写入 JPEG 或 DNG 元数据。
6. 文件异步写入；写入失败、拍摄失败、关闭中断时清理未完成的自有文件。
7. 延迟 ImageReader 关闭，避免 DNG 异步写入期间图像缓冲被提前释放。

## 其他录像源码

- H.264 / MP4 Surface 输入编码原型，默认目标 60 FPS。
- 编码器能力查询、码率与分辨率参数。
- 正常停止、EOS 排空超时、Session 关闭后释放编码器 Surface。
- 当前仍无 AAC 音轨；音画同步、暂停/恢复和录像中拍照属于后续源码任务。

## 自动化测试与 CI

- `CameraPhotoQualityPolicyTest.kt`：方向转换、前后摄像头旋转方向和非法输入。
- `CameraPreviewFpsMonitorTest.kt`：60 FPS 时间戳统计、超时帧间隔计数、传感器时间戳回退重置。
- 当前纯 JVM 单元测试共 7 项。
- 第 21 次运行 `50610827374`，对应提交 `9a62820b4f02673b4c21e43000fbb0f27abb60b3`：Kotlin 编译、7 项 JVM 单元测试和 Android Lint 全部成功。
- 后续 ImageReader 延迟关闭和宿主恢复时序修复已提交，最新运行需单独确认；不能沿用旧提交的成功结论。

## 当前工程边界

- 当前仓库是 Android Library 原型编译工程，不包含实际相机应用 `app` 模块、Activity、界面和完整安装配置。
- 源码模块可以直接在本仓库维护与 CI 编译；要生成用户可安装 APK，还需要接入完整 Android application 工程。
- Camera2 设备状态回调与实际镜头输出的自动化验证需要最终设备或 instrumentation 环境，统一放在源码开发完成后的验收阶段。
- 不把帧率监测模块描述为掉帧优化器；只有最终验收定位出可复现的软件瓶颈，才针对原因修复。

## 最后阶段设备验收

源码和完整应用接入结束后，再集中检查目标设备的相机开关、后台恢复、照片/录像模式切换、JPEG/DNG 文件、视频完整性和异常恢复。
