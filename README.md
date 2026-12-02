**本项目由 Gemini4 Neon 构建。**

# 奥丁3色彩管家（Odin3 Color Manager）

专为 **AYN Odin 3（SM8750 `CQ8725S` · `icna3520` 120 Hz AMOLED）** 打造的免 Root、免脚本掌机端硬件校色与实时色彩管理工作台。直连系统内置 `PServerBinder`，在一屏零滚动的三栏横屏界面中集成 **7 档 QDCM 硬件校色**、**系统色彩干扰自检**、**零重启实时调色** 与 **SDR / 真 10-bit HDR10 预览**。

当前版本 **1.1.0** · 无联网权限 · 零第三方依赖 · `GPL-3.0-only` · [English](README_EN.md) · [更新记录](CHANGELOG.md) · [项目主页](https://github.com/lx081081/Odin3-ColorManager) · [许可证](LICENSE) · [第三方声明](THIRD_PARTY_NOTICES.md)

![基础调整与自然风光预览](assets/docs/screenshot_landscape.png)

> [!IMPORTANT]
> - **专机专用**：硬件校色档仅限配备 `icna3520` 内屏的 **AYN Odin 3**（写入前自动核验机型、芯片与面板）。
> - **免 Root 开箱即用**：复用系统默认开启的 `PServerBinder`；若曾打开 **「Odin 设置 → 强制 SELinux」** 请先关闭（已 Root 机型自动回退 `su`）。
> - **同类工具兼容**：请将 **OdinTools → 显示饱和度** 设为 `1.0`，若安装了 **奥丁控制台** 请勿使用其「色彩调节 / 校准」模块；如有冲突，应用内自检会自动识别并提示直达入口。

## 快速上手

![奥丁3色彩管家快速上手四步实机图解](assets/docs/guide_quickstart_zh.png)

1. 前往 [Releases](https://github.com/lx081081/Odin3-ColorManager/releases) 下载安装 `Odin3-ColorManager-v1.1.0.apk`（约 1.07 MB），打开确认顶部绿灯 **`PServer · 硬件通道就绪`**。
2. **安装硬件校色档（仅需一次）**：进 **「硬件校色」** → 点 **「安装内置 7 档 D65」**（或导入自定义 `.json`）→ 点 **「立即重启」** 激活（随时可一键还原原厂）。
3. **核对系统自检**：进 **「系统体检」** 确认绿灯 **`自检通过`**，发现干扰可一键清理；如需重启后恢复实时微调，可按需开启 **「开机自动应用」**（默认关闭；QDCM 硬件档永久生效）。
4. **切模式与实时调色**：在 **「基础调整 / 色彩调整」** 瞬切七档硬件模式或拖动滑块，右侧 5 大场景实时预览（按住 **「对比」** 看原屏、点图全屏、双击滑块回正）。

## 七档硬件色彩模式

基于 SM8750 QDCM V3 HPM 硬件管线与扩展 `RenderIntent`，覆盖 SDR（sRGB / P3）与真 HDR10，主界面 1+3+3 卡片免重启瞬切：

| 模式 | 名称 | 核心特性 |
| :---: | :--- | :--- |
| `Mode 0` | **自然** | `sRGB / P3 / HDR10` 自适应 · CIE 2015 2° D65 闭环实测基准 |
| `Mode 256` | **sRGB** | 全局硬件 3D LUT sRGB 缩限（Gamma 2.2），自动抵消 P3 容器避免双重缩限 |
| `Mode 257` | **鲜艳** | 释放 `icna3520` 原生广色域，精准锁死 D65 白点与中性灰阶 |
| `Mode 258` | **影院** | 精准 DCI-P3 原色 + 独立 16-bit HPM 硬件 **Gamma 2.6**（HDR10 自动保持 PQ） |
| `Mode 259` | **复古** | 全局 sRGB + 独立 16-bit HPM **Gamma 2.4**（BT.1886），专为模拟器、老游戏与 SDR 动漫优化 |
| `Mode 3` | **增强** | 自适应 + OKLab `+20%` 护色饱和度增强 + 中性灰锁定（覆盖 SDR 与 HDR10） |
| `Mode 260` | **HDR** | 混叠前逐图层 `VIG` 3D LUT `1.8×` HDR10 硬件提亮（`0 nit` 纯黑 / `725 nit` 平滑高光）+ `+20%` 增强，周围 SDR 界面零变化 |

## 核心功能

- **免脚本 QDCM 硬件校色**：内置闭环实测 7 档 D65 档案（SHA-256 `5d1f53c8...` / 22 组硬件模式 / 7 套 17³ 3D LUT / 三套 16-bit HPM IGC），支持一键写入（兼容从 `Odin3-ColorCalib` 3 档平滑升级）、SAF 导入自定义 `.json` 与原子回滚，不改系统分区、OTA 无损。
- **奥丁3 内部色彩干扰自检**：自动分解 SurfaceFlinger 4×4 矩阵并排查隐藏色温色轮、护眼、极暗、无障碍滤镜、OdinTools 覆盖与强制 SELinux，支持一键清理与快捷跳转系统设置。
- **零重启实时硬件调色（含 16-bit 硬件 Gamma）**：CIE 2015 2° 色温（`5000–8500 K` + 4 档预设）、红绿微调（`-10..+10`）、独立 RGB 增益（`50%–100%`）、全局饱和度（`0%–150%`），以及直通 SM8750 DPU 的 **385 点 16-bit HPM 硬件 Gamma 曲线**（`1.80–2.80`，自动联动模式原生基准 `2.20 / 2.40 / 2.60`，锚定 `0.000 nit` 纯黑零死黑、零抬灰，全程保持 `DEVICE` 硬件合成）。
- **多场景实时预览（含直通 `SDE VIG` 真 HDR10）**：内置 **实景 / 游戏 / 24 色色卡 / 真 10-bit `RGBA_1010102` 725 nit HDR10（1:1 预旋转直通硬件 VIG 管线，支持 1000 nit 夜景与 50–4000 nit 亮阶测试图切换）/ 相册导入**，支持浅/深色主题与手柄方向键焦点。

## 界面一览

| 色彩调整与游戏预览 | 硬件校色与 24 色色卡 |
| :---: | :---: |
| ![色彩调整与写实赛车预览](assets/docs/screenshot_rgb_game.png) | ![硬件校色档管理与色卡预览](assets/docs/screenshot_calib_tab.png) |
| **系统自检与 725 nit HDR10 预览** | **深色主题工作台** |
| ![系统干扰体检与 725 nit HDR10 预览](assets/docs/screenshot_system_hdr.png) | ![奥丁3色彩管家深色主题界面](assets/docs/screenshot_dark.png) |

<details>
<summary>查看「奥丁3 内部色彩干扰自检报告」弹窗截图</summary>

![奥丁3 内部色彩干扰体检报告](assets/docs/screenshot_audit.png)

</details>

<details>
<summary>底层原理、本地编译与工程结构</summary>

### 工作原理
- **硬件通道（[PServerExecutor.java](app/src/com/odin3/palette/PServerExecutor.java)）**：反射调用 `/system/bin/pservice`（`PServerBinder`），实时调色指令严控 `<= 188 B`（满足 240 B 上限，~3 ms 响应）；多行探测、校色引擎与 385 点 Gamma 曲线脚本安全落盘至 Direct-Boot 存储执行。
- **色彩管线（[ColorMath.java](app/src/com/odin3/palette/ColorMath.java) · [SurfaceFlingerEngine.java](app/src/com/odin3/palette/SurfaceFlingerEngine.java)）**：7 套 17³ 3D LUT、面板 `1280 点 GC` 与 HDR10 PQ 由底层 QDCM 永久承担；SurfaceFlinger `1015 / 1022` 负责零偏移对角白点、RGB 与饱和度微调；高通 `display.qservice`（`QDCM_SVC_CMDS`）负责实时 385 点 16-bit HPM `PostBlendIGC` Gamma 曲线（`~12 ms`）；`display_color_mode` 瞬切 7 档硬件模式。

### 本地编译与测试
无需 Gradle 或 Android Studio，仅需 **JDK 17+**、**Python 3.9+** 与 **Android SDK**（`platforms;android-35`、`build-tools;35.0.0`）：

```bash
python scripts/build_apk.py             # 运行 JVM 单测并编译签名 release/Odin3-ColorManager-v1.1.0.apk
python scripts/build_apk.py --test-only # 仅运行纯 JVM 单元测试（数学、HPM Gamma、干扰审计、240B 上限与 QDCM 校验）
```

> CI 正式签名可通过环境变量 `KEYSTORE_PATH`、`KEY_ALIAS`、`KEYSTORE_PASS`、`KEY_PASS` 注入。

### 目录结构
```text
├── .github/workflows/release.yml   # GitHub Actions 自动测试、签名打包与 Release 发布
├── app/
│   ├── AndroidManifest.xml         # 清单与 Direct Boot 声明
│   ├── assets/                     # 内置 7 档 D65 QDCM（gzip）与设备端校验引擎脚本
│   ├── res/                        # 图标、参考预览图与 141 项中英双语资源
│   └── src/com/odin3/palette/      # 原生 Java 源码（零第三方依赖）
├── assets/docs/                    # 奥丁3 实机界面与快速上手图解
├── scripts/                        # 零 Gradle 打包签名脚本、版本号与 Release Notes 提取
└── tests/                          # 纯 JVM 回归测试套件
```

</details>
