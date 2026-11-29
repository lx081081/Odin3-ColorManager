# Third-Party Notices

Odin3 Color Manager (奥丁3色彩管家) is a standalone native Android application distributed under the GNU General Public License, version 3 only (`GPL-3.0-only`), linking solely against the standard Android platform SDK (`android.*`) with zero third-party runtime libraries.

## UI Architecture, Preview Engine & Reference Images

- **3-Pane Studio UI, Contrast Math, Chart & HDR10 Preview**: Adapted from [FIT Elite Color Manager (`FIT-Elite-ColorManager`)](https://github.com/lx081081/FIT-Elite-ColorManager) (`GPL-3.0-only`) and [Fit Palette (`Fit8E-ColorTuner`)](https://github.com/lx081081/Fit8E-ColorTuner) (`GPL-3.0-only`).
- **Built-in Reference Preview Scenes** (`app/res/drawable-nodpi/preview_natural.jpg`, `preview_game.jpg`, and `preview_hdr_scene.jpg`): Original AI-generated reference test scenes from `FIT-Elite-ColorManager` with no third-party photographs, game screenshots, trademarks, or external copyright encumbrances, redistributed under `GPL-3.0-only`. The 24-patch sRGB chart (`ColorTestChartView.java`) and 10-bit BT.2020 PQ HDR10 test chart (`Hdr10TestSurfaceView.java`) are generated purely in code at runtime.

## Hardware Calibration Profile & Device Engine

- **Odin3-ColorCalib Assets**: The bundled device helper (`app/assets/odin3_calib_helper.sh`) and verified 7-mode CIE 2015 2° 6500K D65 QDCM V3 HPM profile (`app/assets/qdcm_d65.json.gz`, SHA-256 `5d1f53c8...`) originate from [Odin3-ColorCalib](https://github.com/lx081081/Odin3-ColorCalib) (`GPL-3.0-only`). The QDCM profile retains Qualcomm's original `Copyright` metadata (`BSD-3-Clause-Clear`).
- **CIE Colorimetry Data**: The CIE 2015 2° daylight basis constants in `ColorMath.java` are derived from CIE 015:2018, CIE 170-2:2015, and CIE D65 datasets (`CC BY-SA 4.0`).

## PServerBinder Protocol

- Uses AYN Odin 3's built-in `PServerBinder` system service (`/system/bin/pservice`), the same system Binder interface used by [OdinTools](https://github.com/langerhans/OdinTools).
