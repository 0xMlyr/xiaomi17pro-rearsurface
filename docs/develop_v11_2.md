# RearSurface v11.2 — 壁纸资源包体系 + 图片编辑器 + 命名 + 存储落位 + 预览

> 日期：2026-08-07
> 设备：Xiaomi 17 Pro (ffe270c8)，Android 16 (SDK 36) / HyperOS 3.0.315.0，KernelSU + LSPosed
> 本文记录 v11 第一/二阶段（v11.1 基础 + v11.2 编辑器）全部开发工作与踩坑。权威代码状态以工作树为准，历史记录见 `docs/history/`（只读）。

---

## 〇、本阶段工作总览

| 项 | 内容 |
|---|---|
| v11.1 基础 | zip 资源包范式、DesktopPage 通用渲染管线（image/video/functional）、本地存储、主页画廊 |
| 关键修复 | `Matrix.setValues()` 布局约定错误；视频渲染缓冲区尺寸怪癖；竖屏视频旋转元数据启发式 |
| v11.2 编辑器 | 画幅参照框 + 手势（平移/缩放/旋转）+ fit/填充色 + 名称编辑，WYSIWYG |
| 命名 | 壁纸名（中文）= 文件夹名 = manifest `id`/`name`，路径到编辑全链路中文 |
| 存储演进 | 内部 → 公开目录+All Files Access → `getExternalFilesDir`（最终落位） |
| 预览 | `preview.jpg`（背屏尺寸带变换渲染），主页以此为准 |
| 遗留 | 视频/functional 尚未生成 preview（后续迁移）；DashboardPage/ScreenViewDebug 仍未注册 |

---

## 一、v11.1 基础

### 1.1 zip 资源包范式

**范式核心**：资源包 = 单 zip，解包后落盘为 `wallpapers/<名>/` 目录，`manifest.json` 是唯一契约。三种 type 共用同一结构：

```
<名>/
  manifest.json
  assets/            ← image/video 素材（functional 可为空）
  preview.jpg        ← 背屏尺寸预览（v11.2 起，见 §六）
```

**manifest.json v1**（全字段带默认，缺失容错）：

```json
{
  "id": "瑞克", "name": "瑞克", "version": 1,
  "type": "image | video | functional",
  "renderer": "pixelclock",           // functional only
  "source": "assets/source.jpg",
  "fit": "cover | contain",
  "fillColor": "#FF000000",
  "transform": { "scale": 1.0, "rotation": 0, "tx": 0, "ty": 0 },
  "loop": true, "muted": true,
  "params": { ... }                   // functional 参数
}
```

- **id = 文件夹名 = name**（v11.2 起，见 §四），支持中文。
- `transform` 为**归一化参数**（scale 相对 fit 基准、rotation 度、tx/ty 为目标画幅分数），与屏幕分辨率无关——同一份参数在任意尺寸渲染结果一致，为编辑器/成品/背屏三方一致打下基础。
- 校验：zip 条目拒绝绝对路径/`..`、大小/条目上限、manifest 解析失败标记 `broken`（可删不可用）。

### 1.2 渲染管线（DesktopPage 重写）

`DesktopPage`（id 保持 `"desktop"`）重写为**薄分发器**：按 pack.type 分发到渲染器，生命周期转发（onDetach 释放、onDisplayStateChanged 暂停/恢复）。**状态机零改动**——"壁纸 = 桌面"，换壁纸 = 换 pack = 重新 render。

三个渲染器：
- **ImageWallpaperRenderer**：抽到共享 `WallpaperImageView`（§三.1），`WallpaperRendererFactory` 按 type 构造。
- **VideoWallpaperRenderer**：MediaPlayer（循环/静音）+ TextureView，变换细节见 §二.2。
- **PixelClockRenderer**（functional）：原像素时钟代码迁入 `FunctionalWallpaperRegistry`（`Map<String, (WallpaperPack) -> WallpaperRenderer>` 字面量，无反射），params 可覆盖分钟色/点径。

### 1.3 存储与仓库

`WallpaperRepository`（object 单例）：
- `packs/activeId/activePack` 三个 `StateFlow`，`init` 从 SubScreenService.onCreate 与 MainActivity.onCreate 双重调用（幂等）。
- 扫描 `baseDir()` 下每个目录的 manifest → `WallpaperPack`；`builtInPacks()` = 像素时钟虚拟包。
- `activePackPage()` = `DesktopPage(activePack)`，是 `homePageSupplier` 与画廊共用的唯一出口。
- 导入/zip 导入返回 `WallpaperPack?`（不自动选中，由调用方决定——图片进编辑器、视频/zip 直接应用）。
- 删除激活包自动回落内置。

**集成点**：
- `SubScreenService`：`WallpaperRepository.init(this)`；`homePageSupplier → activePackPage()`；新增静态 `requestHomePage()`。
- `LaunchPage`：启动门面结束 `requestHomePage()`（不再硬编码 `DesktopPage()`）。
- `MainActivity`：`WallpaperRepository.init(applicationContext)`。

### 1.4 主页画廊

`HomeScreen` 重写：`HorizontalPager` 全屏预览卡片，点选即上背屏（复用状态机 ServiceRequest 路径），导入入口（Photo Picker 图片/视频 + zip），删除确认。修复"点已激活壁纸强制重渲染闪烁"（`wasActive` 短路）。

---

## 二、关键 bug 与设备怪癖（本轮最有价值的部分）

### 2.1 `Matrix.setValues()` 布局约定错误（图片全黑根因）

**现象**：图片壁纸渲染近乎全黑（avgLuma≈1.3），仅顶部一条微亮带。

**根因**：`android.graphics.Matrix.setValues()` 是**行优先**点变换：
```
x' = v[0]*x + v[1]*y + v[2]   (MSCALE_X, MSKEW_X, MTRANS_X)
y' = v[3]*x + v[4]*y + v[5]   (MSKEW_Y, MSCALE_Y, MTRANS_Y)
v[6..8] = 透视(0,0,1)
```
首版 `TransformMath` 输出列优先（`[m11, m21, 0, m12, m22, 0, m13, m23, 1]`），**平移落入透视槽 → 仿射点变换丢弃平移**，图片从左上角按 scale 绘制，居中偏移全部丢失。

**单测为什么没拦住**：测试的 `apply()` 用了同一套错误约定 → **自洽但错误**。教训：自洽测试挡不住与真实 API 契约不符的错误。

**修复**：`TransformMath` 输出改为 `[m11, m12, m13, m21, m22, m23, 0, 0, 1]`；测试 `apply()` 改为设备真实约定，并新增**布局锚定断言**（平移必须落 v[2]/v[5]，永不能进 v[6]/v[7]），杜绝回归。

### 2.2 视频渲染：缓冲区尺寸怪癖（右黑条根因）

**现象**：横屏视频右侧一条黑竖条。

**根因**：此 ROM 上 **SurfaceTexture 缓冲区永远跟随 TextureView 自身尺寸**，而非被 MediaPlayer 设成视频编码尺寸（实测 `onSurfaceTextureSizeChanged: buffer=1181x572 view=1181x572`）。变换若按"缓冲区 = 编码尺寸"假设计算 → 源空间错配，内容被挤到左/右，右侧空出黑条。

**验证手段**：
- `SurfaceTexture.getDefaultBufferSize()` 为隐藏 API，**Android 16 已移除**（`NoSuchMethodException`）→ 无法直接读缓冲区。
- `screencap -d 1` 抓不了背屏 → 用渲染器 `getBitmap()` 落盘到 `files/debug_video_*.png` 逐帧分析（这是唯一能"看到"背屏的手段）。

**修复（分两处）**：
1. **fit 用"尺寸"而非"矩阵"**：把 TextureView 尺寸设成内容有效比例（cover/contain 对 904×572 根布局，居中+裁剪）。TextureView 恒把缓冲区拉伸到自身边界 → **无论缓冲区多大，显示比例都精确**，彻底消除缓冲区依赖。
2. **旋转用显式矩阵**：`M = T(tw/2-cw/2, th/2-ch/2) · S(tw/effW) · R(rot) · T(-cw/2,-ch/2) · diag(cw/tw, ch/th)`（缓冲区→编码反拉伸→旋转→等比缩放→居中）。旋转=0 时该组合恰好退化为 identity。

### 2.3 竖屏视频旋转元数据启发式（横过来根因）

**现象**：竖屏视频（`coded=1080x1920 rot=90`）被向右旋转 90°、比例严重失调、贴右侧。

**根因**：此 ROM 相机把旋转**烘焙进像素尺寸**（编码帧已是竖屏 1080×1920），但仍保留 rotation=90 元数据。再按元数据旋转 → 内容横过来。

**启发式**：`codedH > codedW`（编码帧已竖屏）且 90/270 元数据 → 视为已直立，`effectiveMeta = 0`。标准横编+rot90（`coded 1920x1080`）仍正常旋转为竖屏。日志 `rotMeta=90 effRot=0` 便于核对。

---

## 三、v11.2 图片编辑器

### 3.1 共享渲染 View（WYSIWYG 关键）

抽取 `WallpaperImageView`（自定义 View）：字段 `bitmap/fillColor/fit/scale/rotationDeg/tx/ty`，`onDraw = drawColor(fillColor) + drawBitmap(bitmap, TransformMath矩阵, paint)`。**渲染器与编辑器预览共用同一 View + 同一 TransformMath** → 编辑器所见即背屏所得，参数即 manifest 单一事实源。

### 3.2 编辑器 UI（`WallpaperEditorScreen`）

- **画幅参照框**：904:572 比例的白色边框框，图片在其中自由变换，超界被裁剪（无界编辑），未覆盖区域显示填充色。
- **控件**：铺满(cover)/完整(contain) 切换、5 种填充色预设、重置、保存；顶栏含取消/标题/重置/保存。
- **布局**：顶栏加 `WindowInsets.statusBars` 内边距（原顶栏与状态栏重叠）；画幅+控件垂直居中。
- **保存流程**：`WallpaperRepository.savePack(id, name, fit, scale, rotation, tx, ty, fillColor)` = 重命名（名变时）+ 写变换参数 → setActive → requestHomePage → 上背屏。

### 3.3 手势实现（两轮踩坑）

**第一版用 `detectTransformGestures`**，出现两个问题：
1. **第二根手指落下即大跳变**：`calculateRotation()` 对"单指→双指"的过渡帧，拿当前两指角与上一帧（单指角=0）做差 → 一个大的初始旋转。
2. **持续"鬼畜"**：`changes` 列表指针顺序不稳定时两指连线方向 ±180° 翻转 → 大角度抖动。

**第二版自写手势**（`awaitEachGesture` + `awaitPointerEvent`）：
- **平移 = 逐指针位移增量**（`position - previousPosition` 平均）：新落下的手指 `previousPosition`=当前位置贡献 0，抬起只留剩余手指——**手指数量变化不产生质心跳变**（质心位置增量在手指增减时会跳）。
- **旋转/缩放 = 两指连线，用稳定 pointer id 追踪**（`id.value` 锚定，防顺序翻转）；**首帧双指事件只建基线角度**（消除落指跳变）；角度增量归一化 [-π, π]。

### 3.4 名称编辑

画幅框下方新增"壁纸名称"输入框（miuix `TextField`，中文输入正常）。

---

## 四、壁纸命名（中文全链路）

**设计**：壁纸名 = 文件夹名 = manifest `id` + `name`（三者一致）。导出→导入 zip 往返保留中文名（extractZip 用 manifest id 即名称作文件夹）。

- `WallpaperPack.sanitizeName()`：允许任意 Unicode 可打印字符，仅剔除 `/ \ \0 控制字符` 与 `..`，`trimEnd('.',' ')`，空则 `"wallpaper"`，超 60 截断。替换原 ASCII `ID_REGEX`。
- **导入默认名**：文件名去扩展名（去掉 `.jpg`），重名自动加数字后缀（`uniqueName`）；displayName 缺失回退资源串"壁纸"。
- **重命名**：`rename(id, newName)` → 重命名文件夹（同文件系统 renameTo）→ `updateManifestIdentity(newDir, id, name)` 重写 manifest → 若激活则更新 `active_wallpaper_id` → refresh。重名拒绝、manifest 写失败回滚文件夹。
- `updateTransform`（只写变换）与 `rename`（只写身份）分离；编辑器走合并的 `savePack`。

---

## 五、存储方案演进（B → getExternalFilesDir）

### 5.1 演进过程

1. **初版**：应用内部 `filesDir/wallpapers`——用户不可见，`run-as`/root 才能访问。
2. **方案 B（短暂采用）**：`/sdcard/RearSurface/top.mlyr.rearsurface/wallpapers/` + `MANAGE_EXTERNAL_STORAGE`（All Files Access）——文件管理器可见，但**卸载残留孤儿数据**、需整套权限流程。
3. **最终落位**：`getExternalFilesDir("wallpapers")` = `/storage/emulated/0/Android/data/<包名>/files/wallpapers/`。

### 5.2 最终方案理由

| 维度 | 结论 |
|---|---|
| 惯例 | 符合 scoped storage（App 专属外部目录） |
| 卸载 | **自动清理** |
| 权限 | **无需任何存储权限**——App 对自己的 getExternalFilesDir 天然全权 |
| 用户可访问 | 此设备（MIUI 文件管理器可浏览 Android/data）+ root 文件管理器 + USB MTP |

因此**整套 All Files Access 权限流程全部移除**：manifest 权限、首启弹窗授权按钮、主页权限提示页、编辑器入口权限门控、权限文案。

### 5.3 其他要点

- `init` 删除旧内部 `filesDir/wallpapers`（不做迁移，用户决策）。
- 遗留旧公开目录 `/sdcard/RearSurface/` 由 adb 手动清理。
- 踩坑：`File.renameTo` 跨文件系统（/data ↔ /storage/emulated）返回 EXDEV 失败——迁移需复制；所幸最终方案不涉及跨文件系统。

---

## 六、preview.jpg 预览

**设计**：壁纸文件夹根目录 `preview.jpg` = 源图按当前变换渲染到**背屏尺寸 904×572**（填充色铺底），与背屏逐像素一致。

- `WallpaperImporter.generatePreview(dir, fit, scale, rotationDeg, tx, ty, fillColor)`：读 manifest 的 source → `decodeSampled(2048)` → 904×572 画布 drawColor + drawBitmap(TransformMath) → JPEG q90 写 `preview.jpg`。
- **触发时机**：图片导入（默认变换 cover/1/0/0/0/黑）+ 每次编辑保存（`updateManifestTransform` 末尾）。
- **主页画廊**：加载 `previewFile() ?: thumbFile()`（老包/视频兜底）；卡片改为**背屏比例横屏居中**显示，不再竖屏裁切。
- **thumb.jpg 清理**：图片类型移除 `makeImageThumb`（preview 已覆盖）；视频保留 `makeVideoThumb`（首帧预览，后续也迁 preview）；`extractZip` 按类型生成（图片缺 preview 按 manifest 变换生成、视频缺 thumb 生成首帧）。画廊兜底 `previewFile() ?: thumbFile()` 保留。

---

## 七、其他重要信息

### 7.1 调试技巧（本轮实测有效）

- **背屏无法 screencap**（`screencap -d 1` 报 Display Id not valid）→ 在渲染器里 `getBitmap()` 落盘到 `files/debug_*.png`，再 pull 分析（字节用 `cmd /c adb exec-out ... > file` 保真，PowerShell `>` 会破坏二进制）。
- 看背屏面板状态：`dumpsys display | grep -iE 'mBrightnessState|904 x 572'`；亮度/熄灭时 `mBrightnessState=-1.0`。
- App 私有目录用 `run-as top.mlyr.rearsurface`；`/data/data/<pkg>` 对 shell 直接 Permission denied。
- 触发背屏上屏：`adb shell am broadcast -a top.mlyr.rearsurface.EVENT_USER_DOUBLE_CLICK`。
- 设备偶发 `adb offline` → `adb reconnect`。

### 7.2 设备特性

- 此 ROM `MANAGE_EXTERNAL_STORAGE` 默认即 `allow`（appops 实测）。
- 背屏 DisplayInfo：`real 904 x 572`，cutout 左 296px（后摄区），独立 PowerGroup。
- MediaPlayer 不会把缓冲区设成视频尺寸（详见 §二.2）；相机竖屏视频烘焙旋转进像素（§二.3）。

### 7.3 编码纪律（AGENTS_1）

本轮所有新增/修改代码：注释英文、用户可见中文走 strings.xml、UTF-8 无 BOM、字节级+内容级双轨校验 PASS。中文壁纸名属于**文件内容**（manifest/文件夹名），不走源码字面量，不违反纪律。

### 7.4 遗留与边界

| 项 | 状态 |
|---|---|
| 视频/functional 的 preview.jpg | 未实现（后续迁 preview） |
| DashboardPage / ScreenViewDebug | 仍未注册不可达（业务保留） |
| 竖屏旋转启发式 | 基于本 ROM 实测，其他编码器可能仍需微调 |
| 编辑器旋转约中心缩放（非质心） | 简单编辑器的既定取舍 |
| 背屏 10s 无交互熄屏 | 状态机现状（keep-awake 仅手势态），壁纸常驻需后续选项 |

---

## 八、文件清单

**新增 `wallpaper/` 包**：`WallpaperPack.kt`（manifest 契约+`sanitizeName`+`previewFile`）、`WallpaperType.kt`、`TransformMath.kt`（纯矩阵）、`WallpaperColors.kt`、`WallpaperImageView.kt`（共享渲染 View）、`WallpaperRenderer.kt`（接口+工厂）、`ImageWallpaperRenderer.kt`、`VideoWallpaperRenderer.kt`、`PixelClockRenderer.kt`（functional 注册表+像素时钟代码）、`WallpaperImporter.kt`（导入/zip/预览/导出/身份与变换重写）、`WallpaperRepository.kt`。

**新增 UI**：`ui/screen/WallpaperEditorScreen.kt`。

**重写/修改**：`DesktopPage.kt`（通用渲染分发）、`HomeScreen.kt`（画廊+权限门控曾加入后移除）、`SubScreenService.java`（init/homePageSupplier/requestHomePage）、`LaunchPage.kt`、`MainActivity.kt`（init+首启弹窗+权限曾加入后移除）、`AndroidManifest.xml`（曾加 MANAGE_EXTERNAL_STORAGE 后移除）、`strings.xml`。

**测试**：`app/src/test/java/top/mlyr/rearsurface/wallpaper/TransformMathTest.kt`（含布局锚定断言）。

---

## 九、与文档体系的关系

- 本文是 v11 开发记录（只写性质），**权威状态以代码 + `docs/REFERENCE.md` 为准**；若后续将 v11 沉淀进 REFERENCE，需同步 §一至§六内容（存储路径、preview、命名、渲染模型）。
- 历史开发文档在 `docs/history/`（只读，可能有已废弃内容）。
