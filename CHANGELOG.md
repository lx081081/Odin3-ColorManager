# 奥丁3色彩管家（Odin3 Color Manager）更新记录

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
