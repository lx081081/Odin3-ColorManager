# 奥丁3色彩管家（Odin3 Color Manager）更新记录

## v1.1.0

### 简体中文（16-bit 硬件 Gamma 曲线取代线性对比度）

- **移除线性对比度，彻底根治暗部消失**：移除原先经 `SurfaceFlinger 1015` 线性仿射偏移实现的「画面对比度」滑块（线性光下负偏移会硬切 OLED 暗部阶调、正偏移会抬灰纯黑），`1015` 回归纯对角线白点 / RGB 增益，零黑位偏移。
- **新增零重启 16-bit 硬件 Gamma 曲线（`1.80–2.80`）**：直通高通 SM8750 `display.qservice`（`QDCM_SVC_CMDS`）实时下发 **385 点 16-bit HPM `PostBlendIGC`** 非线性硬件曲线（`~12 ms` 生效、保持 `DEVICE` 硬件合成与 `3D LUT / PostBlendGC` 校准）。严格锚定 `0 → 0.000 nit` 纯黑与 `1 → 65535` 峰值白，拉高加深暗部反差**零死黑**，拉低提亮暗部游戏细节**零抬灰**。
- **真实绝对 Gamma 随模式自动联动**：**自然 / sRGB / 鲜艳 / 增强 / HDR** 默认基准 **`2.20`**，**复古**默认 **`2.40`**，**影院**默认 **`2.60`**；切换模式时默认刻度线、双击还原、重置与 A/B 对比均自动对齐当前模式原生基准，在「影院 2.60」里往左拉到 `2.40` 真正按 `x^2.40` 提亮而非反向叠加。
- **支持 Direct-Boot 开机自动恢复与完整单测**：`BootReceiver` 同步支持重启后自动恢复 385 点硬件 Gamma；补齐 HPM 曲线精度、单调性、模式锚点与 `DisplayAPI` 报文格式 JVM 回归测试，同步刷新实机截图与双语文档。

### English Summary

Major display pipeline upgrade (**`v1.1.0`**) replacing linear affine contrast with true real-time 16-bit hardware Gamma:

- **Removed Linear Contrast (Fixed Shadow Crush)**: Removed the `SurfaceFlinger 1015` affine contrast slider (whose linear-light offset crushed OLED dark details above 100% and lifted true black below 100%); `1015` now emits pure diagonal white-point / RGB gains with zero black-level offset.
- **Zero-Reboot 16-bit Hardware Gamma (`1.80–2.80`)**: Drives Qualcomm SM8750's live `display.qservice` (`QDCM_SVC_CMDS`) to push a **385-point 16-bit HPM `PostBlendIGC`** nonlinear LUT in `~12 ms` while keeping `DEVICE` composition, `17³ 3D LUT`, and `1280-pt PostBlendGC` panel calibration intact. Exact `0 → 0.000 nit` black and `1 → 65535` white anchors eliminate black crush, black lift, and highlight clipping.
- **Mode-Linked Absolute Gamma Baseline**: Defaults automatically follow each mode's native curve (**`2.20`** for Natural / sRGB / Vivid / Enhance / HDR, **`2.40`** for Retro BT.1886, **`2.60`** for Cinema DCI-P3), syncing the slider notch, double-tap reset, top Reset, and hold-to-compare A/B; adjusting Cinema from `2.60` down to `2.40` applies exact `x^2.40` brightening.
- **Direct-Boot Restore, Tests & Refreshed Docs**: `BootReceiver` restores the 385-point IGC Gamma LUT after reboot; added JVM tests for HPM LUT accuracy, monotonicity, mode baselines, and DisplayAPI packet encoding, plus refreshed clean-statusbar screenshots and bilingual docs.

## v1.0.1

### 简体中文（同类工具共存与自检增强）

- **精准识别「奥丁控制台」冲突**：探针与自检新增识别 `com.panghu.Odinthor`（奥丁控制台），支持区分其 `SurfaceFlinger 1022` 饱和度覆盖（按 `boot_count` 精准归因并显示百分比）以及底层 QDCM 接管（`odin3-display-state-v2`），自检报告提供直达 **「奥丁控制台」** 按钮与干净共存提示。
- **消除默认中性色温误报**：将 `0x00FFFFFF`（`16777215`，奥丁控制台默认 `50/50` 开机刷新下发的无 Alpha 中性白）纳入中性白名单，同时保留对任何非中性 RGB 色温的拦截检测，与奥丁控制台共存时自检保持绿灯「自检通过」。
- **开机自启防抢写加固**：开启「开机自动应用」时，二次稳态下发延迟调整为 `4.0s`，规避与 OdinTools / 奥丁控制台在 `BOOT_COMPLETED` 阶段的抢写竞争。
- **补齐回归测试与双语文档**：新增 5 组针对中性白名单、饱和度精准归因与外部 QDCM 接管的 JVM 回归测试，并同步更新中英 README 共存指引。

### English Summary

Compatibility & interference auditor update (**`v1.0.1`**) for coexisting cleanly with third-party Odin 3 tools:

- **Odin Console (`com.panghu.Odinthor`) Audit Support**: Detects installed Odin Console, pinpoints active `SurfaceFlinger 1022` saturation overrides (with exact percent via `boot_count`-matched `odin_console_saturation_state`), flags foreign QDCM takeovers (`odin3-display-state-v2`), and adds a direct **Odin Console** shortcut inside the audit report dialog.
- **Zero False Positives on Neutral `0x00FFFFFF`**: Whitelists `16777215` (`0x00FFFFFF`, neutral white written by Odin Console's default `50/50` boot refresh) while still catching any non-neutral RGB tint/temp values.
- **Boot-Race Mitigation**: Extends `BootReceiver`'s settled second re-apply delay to `4.0s` (within Android's `goAsync()` budget) so opted-in live tuning settles cleanly after OdinTools and Odin Console finish boot initialization.
- **Regression Coverage & Docs**: Added 5 JVM regression tests covering neutral/warm RGB color temps, Odin Console coexistence, saturation attribution, and foreign QDCM detection, and updated bilingual READMEs.

## v1.0.0

### 简体中文（AYN Odin 3 首发版本）

- **免 Root / 免脚本硬件校色**：直连奥丁3系统内置 `PServerBinder`，内置闭环实测 CIE 2015 2° 6500K D65 七档 QDCM V3 HPM 校色档（`SHA-256 5d1f53c8...`），支持一键写入、导入自定义 `.json` 与一键还原原厂（不改系统分区、OTA 无损）。
- **七档硬件 3D LUT 色彩模式**：一屏零滚动 1+3+3 卡片免重启瞬切——**自然**（自适应 D65）、**sRGB**（全局缩限）、**鲜艳**（原生广色域）、**影院**（DCI-P3 · Gamma 2.6）、**复古**（sRGB · BT.1886 Gamma 2.4）、**增强**（自适应 + OKLab `+20%` 护色增强）与 **HDR**（混叠前逐图层 `VIG` 3D LUT `1.8×` 提亮 + `+20%` 增强，周围 SDR 界面亮度零变化）。
- **内部色彩干扰自检与清理**：自动检测隐藏色温色轮、护眼、极暗、无障碍滤镜、OdinTools 饱和度覆盖与强制 SELinux，支持一键清理与快捷跳转设置。
- **零重启实时调色与多场景预览**：支持 `5000–8500 K` 色温、红绿微调、独立 RGB、饱和度与画面对比度；右侧提供 **实景 / 游戏 / 24 色色卡 / 直通 `SDE VIG` 真 10-bit 725 nit HDR10 / 相册** 五大场景、按住 A/B 原屏对比与全屏预览。

### English Summary

Initial open-source release of **Odin3 Color Manager** (`v1.0.0`) for **AYN Odin 3 (`SM8750 CQ8725S` · `icna3520` 120 Hz AMOLED)**:

- **Zero-Root, Script-Free QDCM V3 Manager**: Uses stock `PServerBinder` (with `su` fallback) to install the verified 7-mode CIE 2015 2° D65 profile (`SHA-256 5d1f53c8...`), import custom `.json` files, or atomically restore stock — OTA-safe.
- **Seven Hardware 3D LUT Modes**: Zero-reboot 1+3+3 switching across **Natural** (Adaptive D65), **sRGB** (Global Clamp), **Vivid** (Native Wide Gamut), **Cinema** (DCI-P3 · Gamma 2.6), **Retro** (sRGB · BT.1886 Gamma 2.4), **Enhance** (Adaptive + OKLab `+20%`), and **HDR** (pre-blend per-layer `VIG` `1.8×` HDR10 lift + `+20%` with zero SDR UI lift).
- **Color Interference Auditor**: Detects hidden AYN color wheels, Night Light, Extra Dim, accessibility filters, OdinTools saturation overrides, and Force SeLinux with one-tap cleanup.
- **Live Hardware Tuning & 10-bit HDR10 Preview**: Zero-reboot white point (`5000–8500 K`), tint, RGB, saturation, and contrast alongside **Photo / Game / Chart / Direct `SDE VIG` 725 nit HDR10 / Album** previews, hold-to-compare A/B, and fullscreen mode.
