# LUT 精选下载清单

> 更新日期：2026-12-21  
> 目标：原相机 LUT 面板支持导入单个 `.cube` 文件。下载 ZIP 后先解压，再从 LUT 面板的“+添加 LUT”导入。

## 星空、银河和极光

目前检索到的公开免费资源中，真正明确标注“专为天文摄影/银河原片制作”的高质量 .cube LUT 很少。多数所谓星空 LUT 实际是夜景或电影色调，不应冒充天文色彩校正。

建议优先用通用夜景/冷色调 LUT 作为创意风格，而不是天文校正：
- DAEDAL Film & Mono、Travel & Documentary 可用于夜空周边景物、地景和星野照片的创意调色；它们是 Rec.709 视觉风格，不是星点增强算法。
- Neon Night / Tungsten Night 适合城市灯光与夜景，通常不适用于银河本体的自然颜色还原。

**重要：** LUT 只映射现有像素颜色，不会生成星星、恢复过曝细节或增强未记录下来的银河纹理。星空建议先把曝光、白平衡和降噪处理好，再低强度套用风格 LUT。

## 城市夜景、霓虹灯和街拍

### Kahon Studio — Free Neon Night v2
- 格式：33-point `.cube`。
- 输入：Rec.709 / sRGB；普通手机标准视频可用。
- 风格：青色阴影、暖琥珀高光、较强色彩；v2 修正了 v1 高光红色容易剪切的问题。
- 授权：个人和商业作品可用；不能转售或重新分发 LUT 文件。
- 下载页：https://kahonstudio.itch.io/free-neon-night-lut

### Lutshelf — Neon Night
- 格式：Rec.709 手机版 `.cube`，另提供 Sony S-Log3、Panasonic V-Log、Canon C-Log3、Fujifilm F-Log2 版本。
- 风格：增强洋红/青色，蓝色向青色偏移，阴影偏深紫；对人脸色相有保护设计。
- 适用：霓虹招牌、夜市、夜店、RGB 灯光。
- 授权：免费用于个人和客户项目；无须注册。
- 下载页：https://lutshelf.com/luts/neon-night/

### Lutshelf — Tungsten Night
- 格式：Rec.709 手机版 `.cube`，同时提供多种 Log 输入版本。
- 风格：冷蓝环境、暖色路灯和橱窗，适合夜间街道、汽车、城市灯光。
- 注意：页面标出不同相机 Log 版本；素材是什么色彩空间，就选对应文件。
- 授权：免费用于个人和客户项目；无须注册。
- 下载页：https://lutshelf.com/luts/tungsten-night/

### Lutshelf — Night City Pack
- 内容：3 种夜景效果，合计 15 个不同输入配置文件；包括 Tungsten Night、Neon Night、Coastal Teal。
- 适用：夜间路灯、霓虹、城市蓝调时刻。
- 授权：免费用于个人和客户项目。
- 页面：https://lutshelf.com/packs/night-city/

## 日落、海岸、自然、人像和黑白

### Lightframes — Free Presets & LUTs Pack
- 格式：8 种风格，每种提供 `.xmp` 和 `.cube`。
- 授权：CC0-1.0，可使用、修改和分享，无须署名。
- 风格：Coastal Mist（海岸雾气）、Golden Hour Glow（日落暖光）、Ink Stone（黑白）、Sage Garden（植物）、Rose Fade（柔和胶片）、Midnight City（城市夜景）、Ember Portrait（暖色人像）、Silver Rain（雨雪）。
- 页面：https://www.lightframes.si/free-presets-luts

### Clipabay — 16 Free LUTs
- 格式：16 个 33-point `.cube`，ZIP 约 5 MB。
- 授权：CC0。
- 风格：Warm Film、Teal and Orange、Cool Morning、Golden Hour、Faded Matte、Forest Moody、Classic BW、Noir BW、Bleach Bypass、Night Blue、Neon Night、Soft Pastel、Sepia 等。
- 输入：Rec.709；Log 素材先转换到 Rec.709。
- 页面：https://clipabay.com/free-luts

### DAEDAL — Film & Mono
- 格式：10 个 33-point `.cube`，其中包括 8 种胶片灵感风格和 2 种黑白风格。
- 授权：CC0-1.0。
- 输入：Rec.709。
- 页面：https://daedal.art/resources/film-and-mono-pack/

### DAEDAL — Travel & Documentary
- 格式：33-point `.cube`。
- 授权：CC0-1.0。
- 输入：Rec.709。
- 适用：旅行、城市、纪实、自然风光。
- 页面：https://daedal.art/resources/travel-and-documentary-pack/

## 快速选择

| 拍摄内容 | 推荐 LUT |
|---|---|
| 银河、星野、极光 | 先用正确曝光与白平衡；需要风格时试 DAEDAL Film & Mono 的低强度冷色/黑白风格 |
| 霓虹夜市、招牌 | Kahon Studio Neon Night v2；Lutshelf Neon Night |
| 暖色路灯、汽车夜景 | Lutshelf Tungsten Night |
| 城市蓝调时刻 | Lutshelf Coastal Teal；Lightframes Midnight City |
| 日落、海边 | Lightframes Golden Hour Glow、Coastal Mist |
| 森林、植物 | Lightframes Sage Garden、Clipabay Forest Moody |
| 人像 | Lightframes Ember Portrait；Clipabay Warm Film / Portra-like |
| 黑白纪实 | DAEDAL Film & Mono；Clipabay Classic BW / Noir BW |

## 在原相机里导入

1. 进入原相机顶部的 LUT 面板。
2. 点击“+添加 LUT”。
3. 选择解压后的单个 `.cube` 文件。
4. 先以较低强度查看，再逐步调整。
5. 先处理曝光和白平衡，再叠加 LUT。

## 色彩空间和画质注意事项

- Rec.709 LUT 适合普通手机标准视频与照片。
- S-Log、V-Log、C-Log 等 Log 素材应先用相机厂商的 Log-to-Rec.709 转换，再使用创意 LUT。
- 不要把 Rec.709 LUT 直接套在未转换的 Log/HDR 素材上。
- LUT 不包含颗粒、暗角、局部蒙版或 AI 降噪，除非另有说明。
- 第三方文件只链接原作者下载页，不把未明确授权重新分发的 LUT 文件打包进 APK。
