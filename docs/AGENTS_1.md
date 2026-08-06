# 编码防乱码硬性规范（AGENT 提示词）

> 本文件是给后续开发 agent 的**操作规范**，核心目标：**杜绝任何乱码（mojibake）落盘**。
> 适用于本仓库一切代码编写、修改与验证。本文可整体复制粘贴作为会话提示词，或由工具自动加载。
>
> 历史教训：`ConfigScreen.kt` 曾出现双重乱码（`// 鐘舵€佸浐瀹氳创鍙崇紭`）。成因是中文 Windows 默认代码页 CP936(GBK) 下的大规模整文件编辑；v9.4 的"GBK→UTF-8 转码 + 0 残留验证"因只查标记型特征（锟斤拷/U+FFFD）且经控制台失真，漏检。教训：**编码校验必须内容级 + 字节级双轨，验证必须走字节精确通道**。

---

## 一、书写语言铁律

1. **代码注释一律英文**：行内注释、KDoc/Javadoc、块注释全部使用英文，禁止在注释中写中文。
2. **代码标识符一律 ASCII**：类、方法、变量、字段、枚举名不得含非 ASCII。
3. **用户可见文案允许中文，但必须走资源通道**：
   - Android 文案放 `res/values/strings.xml`（XML 自带 UTF-8 声明，安全）。
   - 禁止在 `.java` / `.kt` 源码中硬编码中文字符串字面量（如 `"充电中"`、`"背屏设置"`）。确需动态中文时改为 `getString()` / `stringResource()` 读取资源。
4. **跨进程字符串契约一律纯 ASCII**：广播 Action（`top.mlyr.rearsurface.*`）、Settings.Secure 键（`rearsurface_*`）、包名、组件全限定名——保持现有纯 ASCII，不得破坏。
5. 本规范**不溯及既有中文注释**：存量中文注释可保留，但不得新增；存量若有乱码注释，处理方式见第三节第 3 条。

## 二、写入纪律

1. **优先定向编辑（edit/局部增改），禁止对含中文资源的文件做整文件重写**（Write 覆盖整个文件是最高危操作）。
2. **任何写文件动作必须显式 UTF-8（无 BOM）**：
   - 禁止 PowerShell `Set-Content` / `Out-File` 不带 `-Encoding utf8` 的写法。
   - 禁止依赖系统 ANSI/GBK 默认编码的任何工具（中文 Windows 的默认代码页是 CP936/GBK）。
   - 工具支持时显式声明编码为 UTF-8；写完立即执行第四节校验。
3. 新建含中文的文件前，先确认写入链路支持 UTF-8，落盘后立即校验。

## 三、已知陷阱（务必警惕）

1. **控制台目测不可靠**：中文 Windows 下 PowerShell 输出经控制台重定向后，乱码行可能显示成"正常中文"、正常中文可能显示成乱码——方向可颠倒。**永远不要通过 `git diff` / `Get-Content` / `type` 的控制台回显判断编码是否正常。**
2. **字节校验 ≠ 内容校验**：双重乱码（UTF-8 被 GBK 二次解码再存回）是合法 UTF-8，无 U+FFFD，字节校验与 `锟斤拷` 搜索都抓不到。必须做"乱码指示字符"内容扫描（见第四节第 2 条）。
3. **不盲目转码**：发现既有文件非 UTF-8 时，先鉴定损坏形态（纯 GBK / 混合 / 双重乱码）。混合损坏做 GBK→UTF-8 转码是有损的，会制造新乱码。注释类乱码**直接删除该行**，不做"恢复原文"尝试；代码类损坏则重建该区域。
4. **`read_for_agnet/` 是只读历史记录**：永不修改其中文件，即使发现乱码也只报告、不改写。
5. **`Decompile File/` 是逆向参考**：不属于本仓库代码，不需要也不得做编码清理。

## 四、完成任务时的强制校验（必做，全通过才算完成）

每完成一次写/改（涉及 `.java .kt .xml .kts .properties .md` 等文本文件），必须执行：

> 扫描范围说明：内容级扫描以**改动代码范围**为对象。`AGENTS.md`（本规范文档，含指示字符术语/示例与内嵌扫描命令）与 `read_for_agnet/`（只读历史记录）中出现的指示字符属预期内容，不计为命中、不得"修复"。

1. **字节级 UTF-8 严格校验 + U+FFFD 计数**（改动范围内应为 0）：
   ```powershell
   $strict = New-Object System.Text.UTF8Encoding($false, $true)
   Get-ChildItem -Path <改动范围> -Recurse -File |
     Where-Object { $_.Extension -match '\.(java|kt|xml|kts|properties|md)$' } |
     ForEach-Object {
       try { $null = $strict.GetString([System.IO.File]::ReadAllBytes($_.FullName)) }
       catch { Write-Output "INVALID-UTF8: $($_.FullName)" }
     }
   # 期望无输出；若有，立即修复（重新写入为 UTF-8）
   ```

2. **内容级乱码指示字符扫描**（重点）——结果写文件后用正确解码 UTF-8 的读取工具查看，严禁控制台回显：
   ```powershell
   $inds = '锟','拷','鈥','銆','鏈','鏂','涓','浠','鐨','鎴','鐒','鏄','鍒','鍙','閫','鍏','鍩','閮','閿','佸','鐘舵','鈥'
   $out = Join-Path $env:TEMP 'mojibake_scan.txt'
   if (Test-Path $out) { Remove-Item $out }
   Get-ChildItem -Path <改动范围> -Recurse -File |
     Where-Object { $_.Extension -match '\.(java|kt|xml|kts|properties|md)$' } |
     ForEach-Object {
       $l = [System.IO.File]::ReadAllLines($_.FullName, [System.Text.Encoding]::UTF8)
       for ($i = 0; $i -lt $l.Count; $i++) {
         foreach ($c in $inds) { if ($l[$i].Contains($c)) { ("{0}:{1} {2}" -f $_.FullName, ($i+1), $l[$i]) | Out-File -Append -Encoding utf8 $out; break } }
       }
     }
   # 然后 Read $out：无命中才算通过；有命中则按第三节处理
   ```

3. **ASCII 契约抽查**：改动涉及广播 Action / Settings 键 / 包名时，确认新增内容均为 ASCII。

4. **提交前复查**：`git status` + `git diff` 只提交预期文件；对 diff 中任何中文行，用字节精确方式（非控制台）核对一次。

## 五、自查清单（收尾时逐项过一遍）

- [ ] 新增/修改的注释全部为英文
- [ ] 源码中无新增中文字符串字面量（中文文案均走 strings.xml）
- [ ] 未对任何文件做"整文件重写"（除新建文件）
- [ ] 字节级 UTF-8 校验通过（0 非法文件）
- [ ] 内容级乱码指示字符扫描通过（0 命中）
