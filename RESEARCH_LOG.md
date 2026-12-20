# 技术检查记录

## 代码模块
- Camera2 预览策略与帧率监测
- 照片预览 Session
- 录像 Preview + MediaCodec Surface Session
- H.264 / MP4 编码与保存
- Camera2 设备能力与输出组合诊断

## 已修正的问题
1. Camera2 配置失败时，关闭流程必须等待 `onClosed()`，不能提前释放编码器 Surface。
2. 预览策略没有可用尺寸时，不再返回未经设备能力确认的 1280x720 假默认值，改为 `size = null`。
3. MediaCodec EOS 排空增加 10 秒上限，避免编码器不返回 EOS 时工作线程无限等待。
4. MediaStore 发布完成时检查 `IS_PENDING=0` 更新结果，失败时删除未完成媒体项。
5. 录像正常停止时先停止 repeating request、发送 EOS、完成 MP4，再关闭 Camera2 Session，最后释放编码器 Surface。
6. 录像启动前拒绝已存在的目标文件，避免初始化失败时误删同名旧文件。
7. 拍照和录像 Session 在设置 AE FPS 范围前，先检查该范围是否由相机公开支持。

## 复核后仍需关注
- Camera2 多输出组合和真实帧率只能在目标机确认，静态元数据不能代替实测。
- `VideoRecorder` 当前是无音轨 H.264 / MP4 原型。
- 录像模式会替换照片 Session，调用方必须在录像前关闭照片 Session，并在录像结束后重建照片 Session。
- 当前没有完整 UI 接入、音频录制、录像中拍照或自动化设备测试。

## 已修正的问题（原始条目）
1. Camera2 配置失败时，关闭流程必须等待 `onClosed()`，不能提前释放编码器 Surface。
2. 预览策略没有可用尺寸时，不再返回未经设备能力确认的 1280x720 假默认值，改为 `size = null`。
3. MediaCodec EOS 排空增加 10 秒上限，避免编码器不返回 EOS 时工作线程无限等待。
4. MediaStore 发布完成时检查 `IS_PENDING=0` 更新结果，失败时删除未完成媒体项。
5. 录像正常停止时先停止 repeating request、发送 EOS、完成 MP4，再关闭 Camera2 Session，最后释放编码器 Surface。

## 需要继续验证
- 所有相机错误路径的 Session 关闭与资源释放。
- 录像期间编码器异常、相机断开、应用退后台和线程中断。
- Android Lint、单元测试和静态分析。
- iQOO Z9 每颗镜头真实 60 FPS 预览。
- 1080p30 / 1080p60 长时间录像、帧数、时间戳、温度与播放兼容性。
- AAC 音轨及音画同步。

## 编译记录
历史 Kotlin 原型编译成功：GitHub Actions run 50607925369。
本轮修复后需要以最新一次 Actions 结果为准。
