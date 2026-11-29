// SPDX-License-Identifier: GPL-3.0-only
package com.odin3.palette;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-Java parser & interference auditor for AYN Odin 3 probe output.
 * Detects hidden AYN color temperature wheel, Android display filters, Force SeLinux,
 * and OdinTools SurfaceFlinger 1022 saturation overrides while cleanly distinguishing
 * Mode 1's native 1.1x boost, contrast affine scaling, and Odin3 Color Manager's own tuning.
 */
public final class InterferenceAuditor {

    public static final String BUNDLED_D65_MD5 = "41274effc7271b7a7bedea05cc0320d7";
    // Companion Odin3-ColorCalib v0.1.0 3-mode D65 profile.
    public static final String LEGACY_D65_3MODE_MD5 = "fc059b86bb2c6bcf6bf2e0e2621da3cb";

    private static final Pattern ROW_PATTERN = Pattern.compile("\\[([^\\]]+)\\]");

    public enum ActionType {
        SYSTEM_CLEAN,
        ODINTOOLS,
        SELINUX
    }

    public static final class Issue {
        public final String key;
        public final boolean autoCleanable;
        public final ActionType action;
        public final String titleZh;
        public final String titleEn;
        public final String detailZh;
        public final String detailEn;

        public Issue(String key, boolean autoCleanable, ActionType action,
                     String titleZh, String titleEn, String detailZh, String detailEn) {
            this.key = key;
            this.autoCleanable = autoCleanable;
            this.action = action;
            this.titleZh = titleZh;
            this.titleEn = titleEn;
            this.detailZh = detailZh;
            this.detailEn = detailEn;
        }
    }

    public static final class AuditReport {
        public final boolean backendReady;
        public final boolean selinuxBlocked;
        public final String backendLabel;
        public final String model;
        public final String device;
        public final String soc;
        public final String panel;
        public final String panelState;
        public final boolean hardwareOk;
        public final boolean calibActive;
        public final boolean extendedModesActive;
        public final boolean hdrBrightModesActive;
        public final boolean calibFilePresent;
        public final String dataMd5;
        public final boolean isBuiltinD65;
        public final boolean isLegacyBuiltinD65;
        public final String activation;
        public final int displayColorMode;
        public final String selinuxMode;
        public final boolean selinuxEnforceSetting;
        public final boolean odinToolsInstalled;
        public final String matrixDiagSummary;
        public final List<Issue> issues;
        public final int cleanableCount;

        public AuditReport(
                boolean backendReady, boolean selinuxBlocked, String backendLabel,
                String model, String device, String soc, String panel, String panelState, boolean hardwareOk,
                boolean calibActive, boolean extendedModesActive, boolean hdrBrightModesActive,
                boolean calibFilePresent, String dataMd5, String activation,
                int displayColorMode, String selinuxMode, boolean selinuxEnforceSetting,
                boolean odinToolsInstalled, String matrixDiagSummary, List<Issue> issues) {
            this.backendReady = backendReady;
            this.selinuxBlocked = selinuxBlocked;
            this.backendLabel = backendLabel;
            this.model = model;
            this.device = device;
            this.soc = soc;
            this.panel = panel;
            this.panelState = panelState;
            this.hardwareOk = hardwareOk;
            this.calibActive = calibActive;
            this.extendedModesActive = extendedModesActive;
            this.hdrBrightModesActive = hdrBrightModesActive;
            this.calibFilePresent = calibFilePresent;
            this.dataMd5 = dataMd5 != null ? dataMd5 : "";
            this.isBuiltinD65 = BUNDLED_D65_MD5.equalsIgnoreCase(this.dataMd5);
            this.isLegacyBuiltinD65 = LEGACY_D65_3MODE_MD5.equalsIgnoreCase(this.dataMd5);
            this.activation = activation;
            this.displayColorMode = displayColorMode;
            this.selinuxMode = selinuxMode;
            this.selinuxEnforceSetting = selinuxEnforceSetting;
            this.odinToolsInstalled = odinToolsInstalled;
            this.matrixDiagSummary = matrixDiagSummary;
            this.issues = Collections.unmodifiableList(issues);
            int c = 0;
            for (Issue it : issues) {
                if (it.autoCleanable) c++;
            }
            this.cleanableCount = c;
        }

        public boolean isTargetMatch() {
            return hardwareOk && "match".equals(panelState);
        }

        public boolean isModeSupportedByHwc(int mode) {
            if (!calibActive) return false;
            if (mode == 259 || mode == 260) {
                return hdrBrightModesActive;
            }
            if (mode >= 256 && mode <= 258) {
                return extendedModesActive;
            }
            return mode == 0 || mode == 1 || mode == 3;
        }

        public boolean canOperate(boolean forceUnknownPanel) {
            if (!backendReady || !hardwareOk) return false;
            if ("match".equals(panelState)) return true;
            return forceUnknownPanel && "unknown".equals(panelState);
        }
    }

    private InterferenceAuditor() {}

    public static AuditReport parseProbe(
            String probeText,
            boolean backendReady,
            boolean selinuxBlocked,
            String backendLabel,
            int expectedOwnSatPct,
            boolean ownMatrixActive) {

        String model = "";
        String device = "";
        String soc = "";
        String panel = "";
        String panelState = "unknown";
        boolean hardwareOk = false;
        boolean sfHasSrgb = false;
        boolean sfHasRi256 = false;
        boolean sfHasRi257 = false;
        boolean sfHasRi258 = false;
        boolean sfHasRi259 = false;
        boolean sfHasRi260 = false;
        boolean calibFilePresent = false;
        String dataMd5 = "";
        String activation = "";
        int sysMode = -1;
        String selinuxMode = "Unknown";
        boolean selinuxEnforceSetting = false;
        boolean odinToolsInstalled = false;
        String custColorTemp = "";
        String nightDisplay = "";
        String reduceBright = "";
        String daltonizer = "";
        String inversion = "";
        String matrixLine = "";

        if (probeText != null) {
            boolean inSf = false;
            for (String rawLine : probeText.split("\\r?\\n")) {
                String line = rawLine.trim();
                if (line.equals("---SF---")) {
                    inSf = true;
                    continue;
                }
                if (!inSf) {
                    int eq = line.indexOf('=');
                    if (eq <= 0) continue;
                    String k = line.substring(0, eq).trim();
                    String v = line.substring(eq + 1).trim();
                    switch (k) {
                        case "MODEL": model = v; break;
                        case "DEVICE": device = v; break;
                        case "SOC": soc = v; break;
                        case "PANEL": panel = v; break;
                        case "PANEL_STATE": panelState = v; break;
                        case "HARDWARE_OK": hardwareOk = "1".equals(v); break;
                        case "DATA_MD5":
                            if (v.matches("[0-9a-fA-F]{32}")) {
                                dataMd5 = v.toLowerCase(Locale.US);
                                calibFilePresent = true;
                            } else if (!v.isEmpty()) {
                                dataMd5 = v;
                                calibFilePresent = true;
                            }
                            break;
                        case "ACTIVATION": activation = v; break;
                        case "SYSMODE":
                            try { sysMode = Integer.parseInt(v); } catch (NumberFormatException ignored) {}
                            break;
                        case "SELINUX_MODE":
                            if (!v.isEmpty()) selinuxMode = v;
                            break;
                        case "SELINUX_ENFORCE_SETTING":
                            selinuxEnforceSetting = "1".equals(v);
                            break;
                        case "ODINTOOLS_PKG":
                            odinToolsInstalled = !v.isEmpty() && !"null".equalsIgnoreCase(v);
                            break;
                        case "CUST_COLORTEMP": custColorTemp = v; break;
                        case "NIGHT_DISPLAY": nightDisplay = v; break;
                        case "REDUCE_BRIGHT": reduceBright = v; break;
                        case "DALTONIZER": daltonizer = v; break;
                        case "INVERSION": inversion = v; break;
                        default: break;
                    }
                } else {
                    if (line.contains("ColorMode::SRGB")) {
                        sfHasSrgb = true;
                    }
                    if (line.startsWith("mode: 9 RIs")) {
                        int lb = line.indexOf('{');
                        int rb = line.indexOf('}');
                        if (lb >= 0 && rb > lb) {
                            String tokens = " " + line.substring(lb + 1, rb).trim() + " ";
                            if (tokens.contains(" 256 ")) sfHasRi256 = true;
                            if (tokens.contains(" 257 ")) sfHasRi257 = true;
                            if (tokens.contains(" 258 ")) sfHasRi258 = true;
                            if (tokens.contains(" 259 ")) sfHasRi259 = true;
                            if (tokens.contains(" 260 ")) sfHasRi260 = true;
                        }
                    }
                    if (line.contains("colorTransformMatrix=") && matrixLine.isEmpty()) {
                        matrixLine = line;
                    }
                }
            }
        }

        // Trust SurfaceFlinger ground truth: base modes (0/3) require ColorMode::SRGB in HWC,
        // and extended vendor modes (256..260) require matching RIs on ColorMode::DISPLAY_P3 (9).
        boolean calibActive = sfHasSrgb && calibFilePresent;
        boolean extendedModesActive = calibActive && sfHasRi256 && sfHasRi257 && sfHasRi258;
        boolean hdrBrightModesActive = extendedModesActive && sfHasRi259 && sfHasRi260;

        double[][] mat = parse4x4Matrix(matrixLine);
        String matDiag = formatMatrixDiag(mat);

        List<Issue> issues = new ArrayList<>();

        // 1. Hidden AYN custom color temperature wheel
        if (!custColorTemp.isEmpty()
                && !"null".equalsIgnoreCase(custColorTemp)
                && !"0".equals(custColorTemp)
                && !"-1".equals(custColorTemp)
                && !"-16777216".equals(custColorTemp)) {
            issues.add(new Issue(
                    "cust_colortemp", true, ActionType.SYSTEM_CLEAN,
                    "系统隐藏自定义色温已开启",
                    "Hidden AYN Color Temperature Active",
                    "「设置 → 显示 → 颜色」底部色轮处于非中性状态（值=" + custColorTemp + "），点击「一键清理」即可重置。",
                    "Custom color wheel in Display → Colors is non-neutral (value=" + custColorTemp + "). Tap Clean to reset."
            ));
        }

        // 2. Night Light
        if ("1".equals(nightDisplay)) {
            issues.add(new Issue(
                    "night_display", true, ActionType.SYSTEM_CLEAN,
                    "护眼模式（夜览）已开启",
                    "Night Light Active",
                    "「设置 → 显示 → 护眼模式」会叠加暖黄滤镜，点击「一键清理」即可关闭。",
                    "Night Light adds a warm tint over QDCM. Tap Clean to disable."
            ));
        }

        // 3. Extra Dim
        if ("1".equals(reduceBright)) {
            issues.add(new Issue(
                    "reduce_bright", true, ActionType.SYSTEM_CLEAN,
                    "极暗（降低白点）已开启",
                    "Extra Dim Active",
                    "「设置 → 无障碍 → 极暗」会压缩亮度与灰阶，点击「一键清理」即可关闭。",
                    "Extra Dim compresses luminance and grayscale. Tap Clean to disable."
            ));
        }

        // 4. Accessibility Color Correction
        if ("1".equals(daltonizer)) {
            issues.add(new Issue(
                    "daltonizer", true, ActionType.SYSTEM_CLEAN,
                    "无障碍色彩校正已开启",
                    "Color Correction Active",
                    "「设置 → 无障碍 → 色彩和动画 → 色彩校正」会扭曲色域矩阵，点击「一键清理」即可关闭。",
                    "Accessibility Color Correction distorts gamut. Tap Clean to disable."
            ));
        }

        // 5. Color Inversion
        if ("1".equals(inversion)) {
            issues.add(new Issue(
                    "inversion", true, ActionType.SYSTEM_CLEAN,
                    "无障碍颜色反转已开启",
                    "Color Inversion Active",
                    "「设置 → 无障碍 → 色彩和动画 → 颜色反转」已开启，点击「一键清理」即可关闭。",
                    "Color Inversion is active. Tap Clean to disable."
            ));
        }

        // 6. OdinTools / external SurfaceFlinger saturation override detection
        if (mat != null) {
            double estSat = estimateSaturationFromMatrix(mat);
            double expectedBase = (sysMode == 1) ? 1.10 : 1.00;
            double expectedEff = Math.min(1.65, expectedBase * (expectedOwnSatPct / 100.0));
            boolean satUnexpected = Math.abs(estSat - expectedEff) > 0.045;
            if (satUnexpected) {
                if (odinToolsInstalled) {
                    issues.add(new Issue(
                            "odintools_sat", false, ActionType.ODINTOOLS,
                            String.format(Locale.US, "检测到奥丁工具箱饱和度覆盖 (约 %.2f×)", estSat),
                            String.format(Locale.US, "OdinTools Saturation Override (~%.2fx)", estSat),
                            "打开「奥丁工具箱（OdinTools）」滑到底部 → 显示饱和度 → 设为 1.0 并保存（否则每次开机都会覆盖底层矩阵）。",
                            "Open OdinTools → Display Saturation → set to 1.0 and Save (BootReceiver re-applies it on every reboot)."
                    ));
                } else if (!ownMatrixActive) {
                    issues.add(new Issue(
                            "ext_matrix", true, ActionType.SYSTEM_CLEAN,
                            String.format(Locale.US, "检测到异常 SurfaceFlinger 饱和度矩阵 (约 %.2f×)", estSat),
                            String.format(Locale.US, "Unexpected SurfaceFlinger Saturation (~%.2fx)", estSat),
                            "点击「一键清理」可将当前会话饱和度恢复默认。",
                            "Tap Clean to reset session saturation to neutral."
                    ));
                }
            }
        }

        // 7. SELinux Enforcing notice
        if (selinuxEnforceSetting || "Enforcing".equalsIgnoreCase(selinuxMode)) {
            issues.add(new Issue(
                    "selinux_enforcing", false, ActionType.SELINUX,
                    "「强制 SELinux」处于开启状态",
                    "Force SeLinux Is Enabled",
                    "开启时 PServer 免 Root 通道会被拦截；建议在「Odin 设置」底部关闭「强制 SELinux」。",
                    "PServerBinder is blocked while Force SeLinux is ON; disable it at the bottom of Odin Settings."
            ));
        }

        return new AuditReport(
                backendReady, selinuxBlocked, backendLabel,
                model, device, soc, panel, panelState, hardwareOk,
                calibActive, extendedModesActive, hdrBrightModesActive, calibFilePresent, dataMd5, activation,
                sysMode, selinuxMode, selinuxEnforceSetting,
                odinToolsInstalled, matDiag, issues
        );
    }

    public static double[][] parse4x4Matrix(String raw) {
        if (raw == null || raw.isEmpty()) return null;
        int start = raw.indexOf("[[");
        if (start < 0) return null;
        String sub = raw.substring(start + 1);
        Matcher m = ROW_PATTERN.matcher(sub);
        double[][] mat = new double[4][4];
        int r = 0;
        while (m.find() && r < 4) {
            String[] parts = m.group(1).split(",");
            if (parts.length < 4) return null;
            try {
                for (int c = 0; c < 4; c++) {
                    mat[r][c] = Double.parseDouble(parts[c].trim());
                }
            } catch (NumberFormatException e) {
                return null;
            }
            r++;
        }
        return r == 4 ? mat : null;
    }

    /**
     * Estimates effective saturation multiplier from SurfaceFlinger's 3x3 linear sub-matrix.
     * Row-normalization cleanly cancels both diagonal RGB whitepoint gains AND contrast scaling.
     */
    public static double estimateSaturationFromMatrix(double[][] m) {
        if (m == null) return 1.0;
        double s0 = m[0][0] + m[0][1] + m[0][2];
        double s1 = m[1][0] + m[1][1] + m[1][2];
        double s2 = m[2][0] + m[2][1] + m[2][2];
        if (s0 < 0.05 || s1 < 0.05 || s2 < 0.05) return 1.0;
        double n00 = m[0][0] / s0;
        double n11 = m[1][1] / s1;
        double n22 = m[2][2] / s2;
        double trace = n00 + n11 + n22;
        return (trace - 1.0) / 2.0;
    }

    private static String formatMatrixDiag(double[][] m) {
        if (m == null) return "-";
        return String.format(Locale.US, "%.3f / %.3f / %.3f", m[0][0], m[1][1], m[2][2]);
    }
}
