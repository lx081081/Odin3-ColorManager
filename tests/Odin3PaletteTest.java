// SPDX-License-Identifier: GPL-3.0-only

import com.odin3.palette.ColorMath;
import com.odin3.palette.InterferenceAuditor;
import com.odin3.palette.PServerExecutor;
import com.odin3.palette.SurfaceFlingerEngine;
import com.odin3.palette.TunerPrefs;

import java.io.File;
import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.zip.GZIPInputStream;

/**
 * Pure JVM test suite covering:
 *  - ColorMath (CIE 2015 2deg daylight solver, UCS tint, pure diagonal RGB gains,
 *    385-point 16-bit HPM PostBlendIGC Gamma LUT across calibrated & stock modes)
 *  - InterferenceAuditor (clean device, Mode 1 1.1x non-false-positive, OdinTools/Odin Console
 *    overrides, builtin D65 MD5 match, hidden AYN color temp wheel, Android filters, SELinux enforcing)
 *  - SurfaceFlingerEngine (<= 240-byte pservice command cap, zero black-level offset in 1015,
 *    Mode 1 1.1x preservation, DisplayAPI init handle parser & 15396-byte IGC vndservice script)
 *  - Bundled QDCM gzip archive SHA-256 & MD5 integrity
 */
public final class Odin3PaletteTest {

    private static final String EXPECTED_SHA256 =
            "5d1f53c899d08d17fea8d3e63a9016b6579c869e3202e224e52fa34843dc0b25";
    private static final String EXPECTED_MD5 =
            "41274effc7271b7a7bedea05cc0320d7";
    private static final String LEGACY_3MODE_MD5 =
            "fc059b86bb2c6bcf6bf2e0e2621da3cb";

    private static void check(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError("FAILED: " + msg);
        }
    }

    private static void checkClose(float actual, float expected, float eps, String msg) {
        if (Math.abs(actual - expected) > eps) {
            throw new AssertionError("FAILED: " + msg + " (got=" + actual + ", expected=" + expected + ")");
        }
    }

    private static void testColorMath() {
        ColorMath.Result neutral = ColorMath.compute(6500, 0, 100, 100, 100);
        check(neutral.isIdentity, "6500K neutral must be identity");
        checkClose(neutral.r, 1.0f, 1e-4f, "neutral r");
        checkClose(neutral.g, 1.0f, 1e-4f, "neutral g");
        checkClose(neutral.b, 1.0f, 1e-4f, "neutral b");
        check(neutral.lumRetentionPct == 100, "neutral lum retention 100%");

        ColorMath.Result warm = ColorMath.compute(6000, 0, 100, 100, 100);
        check(!warm.isIdentity, "6000K warm is non-identity");
        check(warm.r > warm.g && warm.g > warm.b, "6000K R > G > B");
        checkClose(warm.r, 1.0f, 1e-4f, "6000K normalized max=1");

        ColorMath.Result cool = ColorMath.compute(7100, 0, 100, 100, 100);
        check(cool.b > cool.g && cool.g > cool.r, "7100K B > G > R");
        checkClose(cool.b, 1.0f, 1e-4f, "7100K normalized max=1");

        ColorMath.Result greenTint = ColorMath.compute(6500, 8, 100, 100, 100);
        check(greenTint.g > greenTint.r && greenTint.g > greenTint.b, "+tint raises G relative to R/B");

        ColorMath.Result magTint = ColorMath.compute(6500, -8, 100, 100, 100);
        check(magTint.g < magTint.r && magTint.g < magTint.b, "-tint lowers G relative to R/B");

        // Extreme minimum floor test
        ColorMath.Result extreme = ColorMath.compute(5000, -10, 50, 50, 50);
        check(extreme.r >= 0.15f && extreme.g >= 0.15f && extreme.b >= 0.15f, "0.15 hardware floor holds");

        // 385-point 16-bit HPM PostBlendIGC LUT checks (exact match to build_qdcm_v3.py)
        int[] igcNeutral = ColorMath.buildIgcLut385(220, 257, true);
        check(igcNeutral.length == 385, "IGC LUT must have 385 entries");
        check(igcNeutral[0] == 0 && igcNeutral[256] == 65535 && igcNeutral[257] == 0,
                "Exact HPM endpoints anchored");
        check(igcNeutral[1] == 20 && igcNeutral[16] == 338 && igcNeutral[128] == 14027,
                "Calibrated sRGB EOTF 2.20 must match build_qdcm_v3.py bit-for-bit ("
                        + igcNeutral[1] + "," + igcNeutral[16] + "," + igcNeutral[128] + ")");
        for (int i = 1; i <= 256; i++) {
            check(igcNeutral[i] >= igcNeutral[i - 1], "Coarse ramp monotonic at " + i);
        }
        for (int j = 1; j < 128; j++) {
            check(igcNeutral[257 + j] >= igcNeutral[257 + j - 1], "Shadow HPM ramp monotonic at " + j);
        }

        // Higher Gamma (2.50): deepens midtones with ZERO black crush and ZERO highlight clip
        int[] igcHi = ColorMath.buildIgcLut385(250, 257, true);
        check(igcHi[0] == 0 && igcHi[256] == 65535 && igcHi[257] == 0, "Gamma 2.50 endpoints exact");
        check(igcHi[1] > 0 && igcHi[1] < igcNeutral[1], "Gamma 2.50 preserves near-black step > 0 (zero crush)");
        check(igcHi[16] == 165 && igcHi[128] == 11368,
                "Gamma 2.50 midpoint values exact (" + igcHi[16] + "," + igcHi[128] + ")");
        check(igcHi[255] < 65535, "Gamma 2.50 avoids highlight clipping");

        // Lower Gamma (1.90): lifts shadow details while keeping OLED pure black at exact 0
        int[] igcLo = ColorMath.buildIgcLut385(190, 257, true);
        check(igcLo[0] == 0 && igcLo[257] == 0 && igcLo[256] == 65535, "Gamma 1.90 keeps exact 0.000 nit black");
        check(igcLo[16] > igcNeutral[16] && igcLo[128] > igcNeutral[128], "Gamma 1.90 lifts shadows & midtones");

        // Mode-linked native default Gamma anchors
        check(ColorMath.modeDefaultGammaX100(0) == 220
                && ColorMath.modeDefaultGammaX100(257) == 220
                && ColorMath.modeDefaultGammaX100(259) == 240
                && ColorMath.modeDefaultGammaX100(258) == 260,
                "Mode default Gamma anchors must be 220 / 240 / 260");

        TunerPrefs.Config defCfg = TunerPrefs.Config.defaults(false);
        check(defCfg.effectiveGammaX100(257) == 220
                && defCfg.effectiveGammaX100(259) == 240
                && defCfg.effectiveGammaX100(258) == 260,
                "Default config must follow active mode Gamma (220/240/260)");
        check(defCfg.isNeutral(258) && !defCfg.isGammaOverride(258),
                "Cinema default must be neutral with zero override");
        TunerPrefs.Config cinemaLowered = defCfg.withGamma(240);
        check(cinemaLowered.isGammaOverride(258) && !cinemaLowered.isGammaOverride(259),
                "Target 2.40 is override on Cinema (2.60) but neutral on Retro (2.40)");

        // Mode 258 (Cinema 2.6) and Mode 259 (Retro BT.1886 2.4): absolute target Gamma!
        int[] igcCinemaDef = ColorMath.buildIgcLut385(TunerPrefs.DEFAULT_GAMMA, 258, true);
        int[] igcCinema260 = ColorMath.buildIgcLut385(260, 258, true);
        int[] igcCinema240 = ColorMath.buildIgcLut385(240, 258, true);
        int[] igcCinema280 = ColorMath.buildIgcLut385(280, 258, true);
        int[] igcRetroDef = ColorMath.buildIgcLut385(TunerPrefs.DEFAULT_GAMMA, 259, true);
        check(igcCinemaDef[128] == igcCinema260[128], "Cinema DEFAULT_GAMMA must match exact 2.60");
        check(igcCinema240[128] == igcRetroDef[128], "Lowering Cinema 2.60 -> 2.40 must match exact x^2.40");
        check(igcCinema240[128] > igcCinemaDef[128], "Lowering Cinema 2.60 -> 2.40 MUST brighten midtones");
        check(igcCinema280[128] < igcCinemaDef[128] && igcCinema280[0] == 0 && igcCinema280[256] == 65535,
                "Raising Cinema 2.60 -> 2.80 deepens midtones with exact 0..65535 endpoints");
        check(igcCinemaDef[128] < igcRetroDef[128] && igcRetroDef[128] < igcNeutral[128],
                "Mode 258 (2.6) < Mode 259 (2.4) < Mode 0/257 (sRGB 2.2) at midpoint");

        // Uncalibrated stock mode: neutral 0/220 is pure linear passthrough y = x (no double gamma!)
        int[] igcStockNeutral = ColorMath.buildIgcLut385(TunerPrefs.DEFAULT_GAMMA, 0, false);
        check(Math.abs(igcStockNeutral[128] - 32768) <= 1, "Stock neutral IGC must be linear passthrough");
        int[] igcStockDark = ColorMath.buildIgcLut385(250, 0, false);
        check(igcStockDark[0] == 0 && igcStockDark[256] == 65535 && igcStockDark[128] < 32768,
                "Stock Gamma 2.50 applies smooth relative power curve");

        check("2.20".equals(ColorMath.formatGamma(220))
                && "1.80".equals(ColorMath.formatGamma(180))
                && "2.80".equals(ColorMath.formatGamma(280)),
                "formatGamma formatting across 1.80..2.80");
    }

    private static void testSurfaceFlingerCommandBudget() {
        int[] modes = new int[] { 0, 1, 3, 256, 257, 258, 259, 260 };
        for (int mode : modes) {
            check(SurfaceFlingerEngine.isSupportedHwMode(mode), "Mode " + mode + " must be supported");
        }
        check(!SurfaceFlingerEngine.isSupportedHwMode(2), "Mode 2 must not be supported");
        TunerPrefs.Config[] configs = new TunerPrefs.Config[] {
                TunerPrefs.Config.defaults(false),
                new TunerPrefs.Config(true, 6000, 0, 100, 100, 100, 100, 220, false),
                new TunerPrefs.Config(true, 5000, -10, 50, 77, 83, 150, 260, true),
                new TunerPrefs.Config(true, 6500, 0, 100, 100, 100, 150, 240, false),
                new TunerPrefs.Config(true, 8500, 10, 99, 98, 97, 0, 180, false),
                new TunerPrefs.Config(false, 6000, 5, 80, 90, 95, 130, 250, false),
        };
        int maxLen = 0;
        for (int mode : modes) {
            for (TunerPrefs.Config cfg : configs) {
                String cmd = SurfaceFlingerEngine.buildApplyCommand(cfg, mode);
                int len = cmd.getBytes(StandardCharsets.UTF_8).length;
                if (len > maxLen) maxLen = len;
                check(len <= PServerExecutor.MAX_PSERVER_CMD_BYTES,
                        "Command exceeds 240 B (" + len + " B): " + cmd);
                check(!cmd.contains("\n"), "Command must be single line");
                check(cmd.endsWith(";echo OK"), "Command must emit single OK line");
                // Ensure 1015 never emits non-zero affine translation offsets (zero black crush)
                check(!cmd.contains("f -0."), "1015 must never emit negative black-crushing offset: " + cmd);
            }
        }
        System.out.println("Worst-case PServer SurfaceFlinger command length: " + maxLen + " / 240 bytes");

        // Mode 1 native 1.10x preservation
        String m1Neutral = SurfaceFlingerEngine.buildApplyCommand(TunerPrefs.Config.defaults(false), 1);
        check(m1Neutral.contains("1022 f 1.100"), "Mode 1 neutral preserves 1.100: " + m1Neutral);

        String m0Neutral = SurfaceFlingerEngine.buildApplyCommand(TunerPrefs.Config.defaults(false), 0);
        check(m0Neutral.contains("1022 f 1.000"), "Mode 0 neutral uses 1.000: " + m0Neutral);

        String m1Bypass = SurfaceFlingerEngine.buildApplyCommand(
                new TunerPrefs.Config(false, 6000, 0, 100, 100, 100, 130, 250, false), 1);
        check(m1Bypass.contains("1015 i32 0") && m1Bypass.contains("1022 f 1.100"),
                "Mode 1 bypass restores 1.100: " + m1Bypass);

        // DisplayAPI init handle parser tests
        long h = SurfaceFlingerEngine.parseInitHandle(
                "Result: Parcel(\t00000000 00000008 00000002 00000000 '................')");
        check(h == 2L, "parseInitHandle must extract handle=2, got " + h);
        check(SurfaceFlingerEngine.parseInitHandle(
                "Result: Parcel(Error: 0xffffffffffffffff \"Operation not permitted\")") == -1L,
                "parseInitHandle must reject permission error");
        check(SurfaceFlingerEngine.parseInitHandle("Result: Parcel( 00000007 '....')") == -1L,
                "parseInitHandle must reject non-zero status");

        // Live 385-point IGC vndservice script builder tests
        int[] lut250 = ColorMath.buildIgcLut385(250, 257, true);
        String igcScript = SurfaceFlingerEngine.buildIgcScript(2L, lut250, true);
        check(igcScript.contains("vndservice call display.qservice 24 i32 0 i32 15396 i64 4294967405 i64 2 i64 4294967296 i64 1653562408963 "),
                "IGC enable script header must match exact packed words (cmd=109,has=1,handle=2,disp=0,en=1,flags=3,n=385)");
        int i64Count = igcScript.split(" i64 ").length - 1;
        check(i64Count == 1924, "Expected exactly 1924 i64 words, got " + i64Count);

        String igcDisableScript = SurfaceFlingerEngine.buildIgcScript(2L, lut250, false);
        check(igcDisableScript.contains("vndservice call display.qservice 24 i32 0 i32 15396 i64 4294967405 i64 2 i64 0 i64 1653562408963 "),
                "IGC disable script header must set hdr_flag=0 (i64 0 in slot 2)");
    }

    private static void testInterferenceAuditor() {
        String cleanProbe = ""
                + "MODEL=Odin3\n"
                + "DEVICE=Odin3\n"
                + "SOC=CQ8725S\n"
                + "PANEL=icna3520_amoled_panel_with_DSC\n"
                + "PANEL_STATE=match\n"
                + "HARDWARE_OK=1\n"
                + "SYSMODE=0\n"
                + "ACTIVATION=rebooted\n"
                + "DATA_MD5=" + EXPECTED_MD5 + "\n"
                + "ODINTOOLS_PKG=package:/data/app/de.langerhans.odintools/base.apk\n"
                + "CUST_COLORTEMP=-1\n"
                + "NIGHT_DISPLAY=0\n"
                + "REDUCE_BRIGHT=0\n"
                + "DALTONIZER=0\n"
                + "INVERSION=0\n"
                + "SELINUX_ENFORCE_SETTING=0\n"
                + "SELINUX_MODE=Permissive\n"
                + "---SF---\n"
                + "  ColorMode::NATIVE ColorMode::SRGB ColorMode::DISPLAY_P3\n"
                + "  mode: 7 RIs { 0 1 256 257 258 259 260 }\n"
                + "  mode: 9 RIs { 0 1 256 257 258 259 260 }\n"
                + "  colorTransformMatrix=[[1.000,0.000,0.000,0.000],[0.000,1.000,0.000,0.000],[0.000,0.000,1.000,0.000],[0.000,0.000,0.000,1.000]]\n";

        InterferenceAuditor.AuditReport clean = InterferenceAuditor.parseProbe(
                cleanProbe, true, false, "PServer", 100, false);
        check(clean.isTargetMatch(), "Target matches Odin3 icna3520");
        check(clean.calibActive && clean.extendedModesActive && clean.hdrBrightModesActive
                && clean.calibFilePresent && clean.isBuiltinD65,
                "Calib active, 7-mode extended + HDR Bright RIs active & builtin D65");
        check(!clean.isLegacyBuiltinD65, "New 7-mode must not be marked legacy");
        check(clean.isModeSupportedByHwc(0) && clean.isModeSupportedByHwc(3)
                && clean.isModeSupportedByHwc(256) && clean.isModeSupportedByHwc(257)
                && clean.isModeSupportedByHwc(258) && clean.isModeSupportedByHwc(259)
                && clean.isModeSupportedByHwc(260), "All 7 hardware modes must be supported");
        check(clean.canOperate(false), "canOperate on verified match");
        check(clean.issues.isEmpty(), "Clean probe must have 0 issues, got: " + clean.issues.size());

        // Companion Odin3-ColorCalib 3-mode probe: base 0/3 usable, extended 256..260 gated until 7-mode upgrade+reboot
        String legacyProbe = cleanProbe
                .replace(EXPECTED_MD5, LEGACY_3MODE_MD5)
                .replace("mode: 7 RIs { 0 1 256 257 258 259 260 }", "mode: 7 RIs { 0 1 }")
                .replace("mode: 9 RIs { 0 1 256 257 258 259 260 }", "mode: 9 RIs { 0 1 }");
        InterferenceAuditor.AuditReport legacy = InterferenceAuditor.parseProbe(
                legacyProbe, true, false, "PServer", 100, false);
        check(legacy.calibActive && !legacy.extendedModesActive && !legacy.hdrBrightModesActive
                && legacy.isLegacyBuiltinD65 && !legacy.isBuiltinD65,
                "Companion 3-mode probe must flag isLegacyBuiltinD65 & !extendedModesActive");
        check(legacy.isModeSupportedByHwc(0) && legacy.isModeSupportedByHwc(3)
                && !legacy.isModeSupportedByHwc(256), "Companion 3-mode HWC supports 0/3 but not 256");

        // Custom profile MD5 must mark isBuiltinD65 == false
        InterferenceAuditor.AuditReport custom = InterferenceAuditor.parseProbe(
                cleanProbe.replace(EXPECTED_MD5, "0123456789abcdef0123456789abcdef"),
                true, false, "PServer", 100, false);
        check(custom.calibFilePresent && !custom.isBuiltinD65, "Custom MD5 must not match builtin D65");

        // Uninitialized 0 and Odin Console 0x00FFFFFF (16777215) neutral white must remain clean
        InterferenceAuditor.AuditReport zeroCt = InterferenceAuditor.parseProbe(
                cleanProbe.replace("CUST_COLORTEMP=-1", "CUST_COLORTEMP=0"),
                true, false, "PServer", 100, false);
        check(zeroCt.issues.isEmpty(), "CUST_COLORTEMP=0 must be treated as neutral");

        InterferenceAuditor.AuditReport rgbWhiteCt = InterferenceAuditor.parseProbe(
                cleanProbe.replace("CUST_COLORTEMP=-1", "CUST_COLORTEMP=16777215"),
                true, false, "PServer", 100, false);
        check(rgbWhiteCt.issues.isEmpty(), "CUST_COLORTEMP=16777215 (0x00FFFFFF from Odin Console) must be neutral");

        // Warm non-neutral RGB without alpha (0x00FFD0A0 = 16765088 from Odin Console) MUST be caught
        InterferenceAuditor.AuditReport warmRgbCt = InterferenceAuditor.parseProbe(
                cleanProbe.replace("CUST_COLORTEMP=-1", "CUST_COLORTEMP=16765088"),
                true, false, "PServer", 100, false);
        check(warmRgbCt.issues.size() == 1 && "cust_colortemp".equals(warmRgbCt.issues.get(0).key),
                "Non-neutral RGB 0x00FFD0A0 must be caught as cust_colortemp");

        // Odin Console installed cleanly alongside OdinTools: 0 issues
        String ocCleanProbe = cleanProbe.replace(
                "ODINTOOLS_PKG=package:/data/app/de.langerhans.odintools/base.apk\n",
                "ODINTOOLS_PKG=package:/data/app/de.langerhans.odintools/base.apk\n"
                        + "ODINCONSOLE_PKG=package:/data/app/com.panghu.Odinthor/base.apk\n"
                        + "ODINCONSOLE_SAT=12:100\n"
                        + "ODINCONSOLE_QDCM=0\n"
                        + "BOOT_COUNT=12\n");
        InterferenceAuditor.AuditReport ocClean = InterferenceAuditor.parseProbe(
                ocCleanProbe, true, false, "PServer", 100, false);
        check(ocClean.odinConsoleInstalled && !ocClean.odinConsoleQdcmPresent && ocClean.issues.isEmpty(),
                "Clean Odin Console coexistence must produce 0 issues");

        // Odin Console saturation override (boot_count matches 12:130) must pinpoint odinconsole_sat even when OdinTools is also installed
        String ocSatProbe = ocCleanProbe
                .replace("ODINCONSOLE_SAT=12:100", "ODINCONSOLE_SAT=12:130")
                .replace(
                        "[[1.000,0.000,0.000,0.000],[0.000,1.000,0.000,0.000],[0.000,0.000,1.000,0.000],[0.000,0.000,0.000,1.000]]",
                        "[[1.2362,-0.2146,-0.0217,0.000],[-0.0606,1.0312,-0.0206,0.000],[-0.0561,-0.1888,1.1249,0.000],[0.000,0.000,0.000,1.000]]");
        InterferenceAuditor.AuditReport ocSat = InterferenceAuditor.parseProbe(
                ocSatProbe, true, false, "PServer", 100, true);
        check(ocSat.issues.size() == 1
                && "odinconsole_sat".equals(ocSat.issues.get(0).key)
                && ocSat.issues.get(0).action == InterferenceAuditor.ActionType.ODINCONSOLE
                && ocSat.odinConsoleSatPct == 130,
                "Active Odin Console saturation override must pinpoint odinconsole_sat");

        // Odin Console foreign QDCM takeover (odin3-display-state-v2 present & MD5 changed) must be flagged
        String ocQdcmProbe = ocCleanProbe
                .replace("ODINCONSOLE_QDCM=0", "ODINCONSOLE_QDCM=1")
                .replace(EXPECTED_MD5, "deadbeefdeadbeefdeadbeefdeadbeef");
        InterferenceAuditor.AuditReport ocQdcm = InterferenceAuditor.parseProbe(
                ocQdcmProbe, true, false, "PServer", 100, false);
        check(ocQdcm.odinConsoleQdcmPresent
                && ocQdcm.issues.size() == 1
                && "odinconsole_qdcm".equals(ocQdcm.issues.get(0).key),
                "Foreign Odin Console QDCM takeover must be flagged");

        // First-time install before reboot: file present, but SurfaceFlinger still lacks ColorMode::SRGB
        String pendingStockProbe = cleanProbe
                .replace("ACTIVATION=rebooted", "ACTIVATION=pending")
                .replace("ColorMode::NATIVE ColorMode::SRGB ColorMode::DISPLAY_P3", "ColorMode::NATIVE");
        InterferenceAuditor.AuditReport pending = InterferenceAuditor.parseProbe(
                pendingStockProbe, true, false, "PServer", 100, false);
        check(!pending.calibActive && pending.calibFilePresent, "First-time install before reboot must wait for reboot");

        // Uninstall before reboot: SurfaceFlinger still shows ColorMode::SRGB, but DATA_MD5 is empty
        String uninstalledProbe = cleanProbe.replace("DATA_MD5=" + EXPECTED_MD5, "DATA_MD5=");
        InterferenceAuditor.AuditReport uninstalled = InterferenceAuditor.parseProbe(
                uninstalledProbe, true, false, "PServer", 100, false);
        check(!uninstalled.calibActive && !uninstalled.calibFilePresent, "Uninstalled file must mark inactive");

        // Mode 1 native 1.1x saturation matrix must NOT trigger OdinTools false positive
        String mode1Probe = cleanProbe
                .replace("SYSMODE=0", "SYSMODE=1")
                .replace(
                        "[[1.000,0.000,0.000,0.000],[0.000,1.000,0.000,0.000],[0.000,0.000,1.000,0.000],[0.000,0.000,0.000,1.000]]",
                        "[[1.0787,-0.0715,-0.0072,0.000],[-0.0213,1.0285,-0.0072,0.000],[-0.0213,-0.0715,1.0928,0.000],[0.000,0.000,0.000,1.000]]");
        InterferenceAuditor.AuditReport m1 = InterferenceAuditor.parseProbe(
                mode1Probe, true, false, "PServer", 100, false);
        check(m1.issues.isEmpty(), "Mode 1 native 1.1x must NOT be flagged, got: " + m1.issues.size());

        // Contrast 120% + 1.0x sat must NOT trigger OdinTools false positive (row normalization cancels 1.2x!)
        String contrastProbe = cleanProbe.replace(
                "[[1.000,0.000,0.000,0.000],[0.000,1.000,0.000,0.000],[0.000,0.000,1.000,0.000],[0.000,0.000,0.000,1.000]]",
                "[[1.200,0.000,0.000,-0.100],[0.000,1.200,0.000,-0.100],[0.000,0.000,1.200,-0.100],[0.000,0.000,0.000,1.000]]");
        InterferenceAuditor.AuditReport con = InterferenceAuditor.parseProbe(
                contrastProbe, true, false, "PServer", 100, true);
        check(con.issues.isEmpty(), "120% contrast with neutral sat must NOT be flagged");

        // OdinTools 1.3x override combined with 6000K RGB scaling MUST be caught
        String otProbe = cleanProbe.replace(
                "[[1.000,0.000,0.000,0.000],[0.000,1.000,0.000,0.000],[0.000,0.000,1.000,0.000],[0.000,0.000,0.000,1.000]]",
                "[[1.2362,-0.2146,-0.0217,0.000],[-0.0606,1.0312,-0.0206,0.000],[-0.0561,-0.1888,1.1249,0.000],[0.000,0.000,0.000,1.000]]");
        InterferenceAuditor.AuditReport ot = InterferenceAuditor.parseProbe(
                otProbe, true, false, "PServer", 100, true);
        check(ot.issues.size() == 1 && "odintools_sat".equals(ot.issues.get(0).key),
                "OdinTools 1.3x override under RGB scaling must be caught");

        // Same matrix when Odin3 Color Manager itself set satPct=130 must NOT be flagged
        InterferenceAuditor.AuditReport ownSat = InterferenceAuditor.parseProbe(
                otProbe, true, false, "PServer", 130, true);
        check(ownSat.issues.isEmpty(), "Own 130% saturation must NOT be flagged as OdinTools");

        // All 5 system interference flags + SELinux enforcing
        String dirtyProbe = cleanProbe
                .replace("CUST_COLORTEMP=-1", "CUST_COLORTEMP=-524289")
                .replace("NIGHT_DISPLAY=0", "NIGHT_DISPLAY=1")
                .replace("REDUCE_BRIGHT=0", "REDUCE_BRIGHT=1")
                .replace("DALTONIZER=0", "DALTONIZER=1")
                .replace("INVERSION=0", "INVERSION=1")
                .replace("SELINUX_ENFORCE_SETTING=0", "SELINUX_ENFORCE_SETTING=1")
                .replace("SELINUX_MODE=Permissive", "SELINUX_MODE=Enforcing");
        InterferenceAuditor.AuditReport dirty = InterferenceAuditor.parseProbe(
                dirtyProbe, true, false, "su", 100, false);
        check(dirty.issues.size() == 6, "Expected 6 issues on dirty probe, got " + dirty.issues.size());
        check(dirty.cleanableCount == 5, "Expected 5 auto-cleanable issues, got " + dirty.cleanableCount);
    }

    private static void testBundledQdcmIntegrity() throws Exception {
        File gz = new File("app/assets/qdcm_d65.json.gz");
        check(gz.isFile(), "Bundled app/assets/qdcm_d65.json.gz must exist");
        MessageDigest sha = MessageDigest.getInstance("SHA-256");
        MessageDigest md5 = MessageDigest.getInstance("MD5");
        long total = 0;
        try (FileInputStream fis = new FileInputStream(gz);
             GZIPInputStream gzis = new GZIPInputStream(fis)) {
            byte[] buf = new byte[16384];
            int n;
            while ((n = gzis.read(buf)) != -1) {
                sha.update(buf, 0, n);
                md5.update(buf, 0, n);
                total += n;
            }
        }
        String gotSha = toHex(sha.digest());
        String gotMd5 = toHex(md5.digest());
        check(total > 100_000, "Decompressed QDCM JSON size sanity (" + total + ")");
        check(EXPECTED_SHA256.equals(gotSha), "Bundled QDCM SHA-256 mismatch: " + gotSha);
        check(EXPECTED_MD5.equals(gotMd5), "Bundled QDCM MD5 mismatch: " + gotMd5);
    }

    private static String toHex(byte[] d) {
        StringBuilder sb = new StringBuilder(d.length * 2);
        for (byte b : d) {
            sb.append(String.format(Locale.US, "%02x", b & 0xFF));
        }
        return sb.toString();
    }

    public static void main(String[] args) throws Exception {
        testColorMath();
        testSurfaceFlingerCommandBudget();
        testInterferenceAuditor();
        testBundledQdcmIntegrity();
        System.out.println("ALL ODIN3-PALETTE JVM TESTS PASSED!");
    }
}
