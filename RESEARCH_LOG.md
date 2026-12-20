# 技术检查记录

## 代码模块
- Camera2 预览策略与帧率监测
- 照片预览 Session
- 录像 Preview + MediaCodec Surface Session
- H.264 / MP4 编码与保存
- Camera2 设备能力与输出组合诊断

## 已修正的问题
1. Camera2 配置失败时，关闭流程等待 `onClosed()`，避免提前释放编码器 Surface。
2. 无可用预览尺寸时返回 `size = null`，不再伪造 1280x720 默认尺寸。
3. MediaCodec EOS 排空增加 10 秒超时，避免工作线程无限等待。
4. MediaStore 发布完成时检查 `IS_PENDING=0` 更新结果。
5. 正常停止录像时，先停止 repeating request、完成 EOS 与 MP4 封装，再关闭 Camera2 Session，最后释放编码器 Surface。
6. 录像启动前拒绝已存在的目标文件，避免初始化失败时误删旧文件。
7. 拍照和录像 Session 设置 AE FPS 范围前，先验证该范围是否由相机公开支持。

## 当前限制
- Camera2 多输出组合和真实帧率必须在目标设备验证。
- 当前录像为无音轨 H.264 / MP4 原型。
- 录像模式需要替换照片 Session；录像结束后由调用方重建照片 Session。
- 尚无完整 UI 接入、AAC 音频、录像中拍照或自动化设备测试。

## 待验证
- 相机断开、应用退后台、编码器异常和线程中断时的资源清理。
- Android Lint、单元测试和静态分析。
- iQOO Z9 每颗镜头的真实 60 FPS 预览。
- 1080p30 / 1080p60 长时间录像、帧数、时间戳、温度和播放兼容性。
- AAC 音轨及音画同步。

## 编译记录
历史 Kotlin 编译成功：GitHub Actions run 50607925369。
当前版本以最新一次 Actions 编译与 Lint 结果为准。
