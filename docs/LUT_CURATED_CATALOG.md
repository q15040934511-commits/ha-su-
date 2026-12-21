# 精选 LUT 下载与相机导入

> 本清单按实际素材用途挑选。软件的 LUT 面板已提供 `+添加 LUT`，下载并解压后选择单个 `.cube` 文件即可导入。

## 星空、银河与极光

### SparkleStock — Night Sky

- 类型：10 个免费版本的 Lightroom 预设与 3D LUT（`.cube`）。
- 适合：星空、银河、极光、夜空合成。
- 视觉方向：增强夜空颜色和星体层次；强度需要按原片调整。
- 下载页：https://www.photoshoptutorials.ws/downloads/night-sky-presets/
- 页面列出免费版本包含 10 个 `.cube` LUT；下载包为 ZIP。该页面没有在本清单可见范围内明确完整再分发条款，因此只提供原始下载页，不把文件打包进本项目。

**特别说明：** LUT 只能改变现有像素的色彩和对比度，不能凭空生成星星、银河细节或恢复已经过曝/欠曝丢失的细节。夜空拍摄本身的曝光、对焦和降噪仍然决定素材上限。

## 城市夜景与霓虹

### Lutshelf — Neon Night

- 类型：`.cube`，Rec.709 / phone 版本约 1 MB。
- 适合：霓虹灯、夜市、夜间招牌、城市灯光。
- 视觉方向：青色/洋红增强，阴影略偏紫；页面提供不同相机 Log 版本。
- 下载页：https://lutshelf.com/luts/neon-night/
- 页面说明免费用于个人和客户项目，无需注册；原始文件不要二次售卖或重新上传。
- 全套 ZIP：https://lutshelf.com/files/neon-night/neon-night_all.zip

### Lutshelf — Tungsten Night

- 类型：`.cube`，Rec.709 / phone 版本约 1 MB。
- 适合：夜间路灯、街道、汽车、暖色橱窗。
- 视觉方向：把夜间阴影拉向冷蓝，同时尽量保留灯光的暖色。
- 下载页：https://lutshelf.com/luts/tungsten-night/
- 页面说明免费用于个人和客户项目；Log 素材应使用对应相机版本。
 
## 日落、海岸、自然和日常风格

### Lightframes — Free Presets & LUTs Pack

- 类型：8 个原创风格，每个同时提供 XMP 和 33×33×33 的 `.cube`。
- 许可：CC0-1.0，可使用、修改和分享，无需署名。
- 推荐风格：Coastal Mist（海岸/雾天）、Golden Hour Glow（日落/暖光）、Sage Garden（植物/森林）、Midnight City（夜间城市）、Silver Rain（雨雪）。
- 下载整包：https://www.lightframes.si/downloads/lightframes-free-presets-luts.zip
- 说明页：https://www.lightframes.si/free-presets-luts

### DAEDAL — Travel & Documentary

- 类型：12 个自然风光、旅行、城市与纪实风格，`.cube`，33-point。
- 许可：CC0-1.0。
- 重要输入条件：该包明确针对 Rec.709 素材；Log 素材先转换到 Rec.709，再叠加这些 LUT。
- 下载整包：https://github.com/luciansofronie/daedal-downloads/releases/download/packs-v1/DAEDAL_Travel_and_Documentary_Pack.zip
- 说明页：https://daedal.art/resources/travel-and-documentary-pack/

## 科幻、太空氛围和创意短片

### Cosmic Signal — Free Sci-Fi LUT Samples

- 类型：3 个免费样例 `.cube`，完整系列另有付费版本。
- 适合：科幻短片、太空主题剪辑、冷色氛围和柔和光晕。
- 输入条件：作者说明按 Rec.709 正常素材设计；Log 先转 Rec.709。
- 下载页：https://chipscat.gumroad.com/l/cosmic-signal-luts-free
- 作者允许个人和商业项目使用，但不允许重新分发 LUT 原文件。

## 导入方式

1. 从上面的下载页下载单个 `.cube` 文件；如果下载的是 ZIP，先解压。
2. 打开相机顶部的 **LUT**。
3. 在右侧面板点击 **+ 添加 LUT**，选中解压后的 `.cube` 文件。
4. 回到 LUT 列表选择该风格。先用低强度观察，再逐步增加。
5. 拍摄时先把曝光和白平衡调整正确，再选择 LUT。

## 使用选择建议

| 拍摄内容 | 首选 | 备用 |
|---|---|---|
| 星空、银河、极光 | SparkleStock Night Sky | Cosmic Signal（偏科幻创意，不是自然星空校正） |
| 霓虹夜市、招牌 | Lutshelf Neon Night | Lightframes Midnight City |
| 夜间路灯、汽车 | Lutshelf Tungsten Night | DAEDAL 的城市纪实风格 |
| 日落、暖色人像 | Lightframes Golden Hour Glow | Lutshelf Golden Hour Portrait |
| 海岸、雾天 | Lightframes Coastal Mist | DAEDAL Travel & Documentary |
| 森林、植物 | Lightframes Sage Garden | DAEDAL Travel & Documentary |

## 兼容性提醒

- `.cube` 只包含色彩映射，不会带入胶片颗粒、暗角、局部蒙版或 AI 修复。
- Rec.709 LUT 用于普通手机标准视频较合适；不要把 Rec.709 LUT 直接套在未转换的 S-Log、V-Log、C-Log 或 HDR 素材上。
- 同一 LUT 在不同镜头、白平衡和曝光下会有不同结果；强度不宜默认拉满。
- FreeVisuals 的 Night Sky & Astro 页面虽然写有免费授权，但下载入口同时出现 Pro 解锁提示，本轮不将它作为首选，以免用户遇到付费墙。
