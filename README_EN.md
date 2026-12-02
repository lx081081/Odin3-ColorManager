**This project was built by Gemini4 Neon.**

# Odin3 Color Manager (奥丁3色彩管家)

A script-free, zero-root **hardware color calibration and live color management studio** built specifically for the **AYN Odin 3 (SM8750 `CQ8725S` · `icna3520` 120 Hz AMOLED)**. Using Odin 3's built-in `PServerBinder`, it combines **7-mode QDCM V3 hardware calibration**, **internal color interference auditing**, **zero-reboot live tuning**, and **SDR / genuine 10-bit HDR10 previews** inside a zero-scroll 3-pane landscape workspace.

Current version **1.1.0** · Zero internet permission · Zero third-party libraries · `GPL-3.0-only` · [简体中文](README.md) · [Changelog](CHANGELOG.md) · [Project](https://github.com/lx081081/Odin3-ColorManager) · [License](LICENSE) · [Third-party notices](THIRD_PARTY_NOTICES.md)

![Basic Tone & Natural Photo Preview](assets/docs/screenshot_landscape.png)

> [!IMPORTANT]
> - **AYN Odin 3 Only**: QDCM flashing is strictly guarded to **AYN Odin 3** (`CQ8725S` / `icna3520` AMOLED) with automatic device and panel verification.
> - **Zero-Root Out of the Box**: Uses stock Odin 3's built-in `PServerBinder`; keep **Odin Settings → Force SeLinux** OFF (rooted units automatically fall back to `su`).
> - **Coexistence with Companion Tools**: Keep **OdinTools → Display Saturation** at `1.0`, and avoid using **Odin Console**'s Color / Calibration module; the built-in auditor detects overrides from both with direct shortcuts.

## Quick start

![Odin3 Color Manager 4-Step Quick Start Real-Device Guide](assets/docs/guide_quickstart_en.png)

1. Download and install `Odin3-ColorManager-v1.1.0.apk` (~1.07 MB) from [Releases](https://github.com/lx081081/Odin3-ColorManager/releases) and confirm the green **`PServer · Ready`** pill in the header.
2. **Install hardware calibration (one-time)**: Open **Profile** → tap **Install 7-Mode D65** (or import a custom `.json`) → tap **Reboot Now** to activate (tap **Uninstall & Restore** anytime to revert).
3. **Verify clean audit**: Open **Audit** to confirm **`Clean`** status (or tap **Clean** if filters are active); optionally turn on **Apply automatically on boot** for live SurfaceFlinger tweaks (OFF by default; the QDCM hardware profile persists natively).
4. **Switch modes & tune live**: Switch across all 7 hardware modes or drag sliders in **Tone / Color** with 5 live preview scenes (hold **A/B** for raw bypass, tap for fullscreen, double-tap any slider to reset).

## Seven hardware color modes

Powered by SM8750 QDCM V3 HPM hardware LUTs and extended vendor `RenderIntent`s, covering SDR (sRGB / Display P3) and true HDR10 with instant zero-reboot switching:

| Mode | Name | Highlights |
| :---: | :--- | :--- |
| `Mode 0` | **Natural** | Adaptive `sRGB / P3 / HDR10` · CIE 2015 2° D65 closed-loop measured reference |
| `Mode 256` | **sRGB** | Global hardware 3D LUT sRGB clamp (Gamma 2.2) with zero double-clamping |
| `Mode 257` | **Vivid** | Full `icna3520` native OLED wide gamut locked to D65 white & neutral gray |
| `Mode 258` | **Cinema** | Accurate DCI-P3 primaries + dedicated 16-bit HPM **Gamma 2.6** (HDR10 keeps PQ) |
| `Mode 259` | **Retro** | Global sRGB + dedicated 16-bit HPM **Gamma 2.4** (`ITU-R BT.1886`) for emulators, console games & anime |
| `Mode 3` | **Enhance** | Adaptive gamut + OKLab `+20%` skin-safe saturation boost with neutral D65 lock (SDR & HDR10) |
| `Mode 260` | **HDR** | Pre-blend per-layer `VIG` 3D LUT `1.8×` HDR10 lift (`0 nit` true black / smooth `725 nit` roll-off) + `+20%` boost; surrounding SDR UI stays untouched |

## Highlights

- **Script-free QDCM V3 Profile Manager**: Bundles the measured 7-mode CIE 2015 2° D65 profile (SHA-256 `5d1f53c8...`, 22 hardware modes, 7× 17³ 3D LUTs, 3× 16-bit HPM IGC curves), with one-tap install (including seamless upgrade from `Odin3-ColorCalib` 3-mode installs), custom `.json` SAF import, and atomic rollback — OTA-safe (`/data/vendor/display/` only).
- **Internal Odin 3 Interference Auditor**: Decomposes the live SurfaceFlinger 4×4 matrix and checks hidden AYN color wheels, Night Light, Extra Dim, accessibility filters, OdinTools overrides, and Force SeLinux, with one-tap **Clean** and settings shortcuts.
- **Zero-Reboot Live Hardware Tuning (incl. 16-bit Hardware Gamma)**: CIE 2015 2° color temperature (`5000–8500 K` + 4 presets), green/magenta tint (`-10..+10`), independent R/G/B gains (`50%–100%`), global saturation (`0%–150%`), and a live **385-point 16-bit HPM hardware Gamma LUT** (`1.80–2.80`, auto-synced to each mode's native baseline `2.20 / 2.40 / 2.60`, anchored at `0.000 nit` true black with zero crush or lift while preserving `DEVICE` composition).
- **Multi-Scene Live Preview (Direct `SDE VIG` HDR10)**: Curated **Photo / Game / 24-patch Chart / genuine 10-bit `RGBA_1010102` 725 nit HDR10 (1:1 pre-rotated onto hardware VIG with zero 8-bit GPU fallback; 1000 nit photo + 50–4000 nit PQ chart) / Album import**, with Light & Dark themes and D-pad focus support.

## Screenshots

| Color Tuning & Game Preview | Hardware Profile & 24-Patch Chart |
| :---: | :---: |
| ![Color Tuning & Racing Game Preview](assets/docs/screenshot_rgb_game.png) | ![Hardware Calibration Profile Manager & Chart Preview](assets/docs/screenshot_calib_tab.png) |
| **Interference Audit & 725 nit HDR10 Preview** | **Dark Mode Studio** |
| ![Interference Audit & 725 nit HDR10 Preview](assets/docs/screenshot_system_hdr.png) | ![Odin3 Color Manager Dark Mode UI](assets/docs/screenshot_dark.png) |

<details>
<summary>View Odin 3 Color Interference Audit Report dialog</summary>

![Odin 3 Color Interference Audit Report](assets/docs/screenshot_audit.png)

</details>

<details>
<summary>Architecture, build from source & project layout</summary>

### Architecture
- **Hardware IPC ([PServerExecutor.java](app/src/com/odin3/palette/PServerExecutor.java))**: Reflects Odin 3's `/system/bin/pservice` (`PServerBinder`) with live tuning commands strictly capped `<= 188 B` (under the 240 B limit, ~3 ms latency) and multi-line probe, calibration, and 385-point Gamma LUT scripts staged safely on device-protected storage.
- **Color Pipeline ([ColorMath.java](app/src/com/odin3/palette/ColorMath.java) · [SurfaceFlingerEngine.java](app/src/com/odin3/palette/SurfaceFlingerEngine.java))**: 7× 17³ 3D LUTs, `1280-pt PostBlendGC` panel calibration, and HDR10 PQ live permanently in QDCM; SurfaceFlinger `1015 / 1022` applies zero-offset diagonal white point, RGB, and saturation; Qualcomm `display.qservice` (`QDCM_SVC_CMDS`) pushes live 385-point 16-bit HPM `PostBlendIGC` Gamma curves (`~12 ms`); `display_color_mode` switches all 7 hardware modes live.

### Build & test from source
No Gradle or Android Studio required — only **JDK 17+**, **Python 3.9+**, and **Android SDK** (`platforms;android-35` and `build-tools;35.0.0`):

```bash
python scripts/build_apk.py             # Run JVM tests and build signed release/Odin3-ColorManager-v1.1.0.apk
python scripts/build_apk.py --test-only # Run pure JVM unit tests only (math, HPM Gamma, auditor, <=240B cap, QDCM integrity)
```

> Release CI signing is supported via `KEYSTORE_PATH`, `KEY_ALIAS`, `KEYSTORE_PASS`, and `KEY_PASS`.

### Project layout
```text
├── .github/workflows/release.yml   # GitHub Actions CI test, APK build & automated Release
├── app/
│   ├── AndroidManifest.xml         # Manifest & Direct Boot declarations
│   ├── assets/                     # Bundled 7-mode D65 QDCM (gzip) & device calibration engine
│   ├── res/                        # Icons, preview scenes & 141 aligned EN/ZH strings
│   └── src/com/odin3/palette/      # Native Java sources (zero third-party dependencies)
├── assets/docs/                    # Real-device Odin 3 screenshots & quick-start guide
├── scripts/                        # Zero-Gradle builder/signer, version & release-notes scripts
└── tests/                          # Pure JVM regression test suite
```

</details>
