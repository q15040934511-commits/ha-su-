# Hassle Kam 6.2 录像测试版

## 下载位置

安装包已作为 GitHub Actions 构建产物上传到本仓库：

- 构建记录：https://github.com/q15040934511-commits/ha-su-/actions/runs/50622346419
- Actions 产物名称：`HassleKam-6.2-Video-Test`
- 产物压缩包内文件：`HassleKam-6.2-Video-Test.apk`、`测试包说明.md`
- APK 大小：8,139,958 字节（约 7.76 MiB）
- SHA-256：`7a1d588eebfb2a0a9b6f4bd3da20bd56c363666c27620a8b936117f0e25b2050`

在构建记录页面下方的 **Artifacts** 区域下载 `HassleKam-6.2-Video-Test`，解压后安装 APK。

> 注意：这是 GitHub Actions 临时构建产物，当前工作流设置保留 30 天。它不是永久 GitHub Release 附件。

## 测试包说明

- 基于 Hassle Kam 6.2 中文原版 APK 制作，原版主界面与原拍照流程保留。
- 新增照片/录像模式切换，入口放在原深色设置区域。
- 录像编码为 H.264 + AAC，按设备能力选择录像规格。
- 使用独立测试签名和独立包名，可与原版并存。
- 首次录像需要授予麦克风权限。

## 验证范围

构建、签名和 APK 完整性检查已通过。真实手机上的录像启动/停止、音画同步、持续帧率、发热与长时间稳定性仍需安装后实机验证。
