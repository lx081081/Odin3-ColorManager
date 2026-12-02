// SPDX-License-Identifier: GPL-3.0-only
package com.odin3.palette;

import android.graphics.Color;

import java.util.Locale;

/**
 * CIE 2015 2-degree daylight whitepoint & CIE 1960 UCS tint solver (matching Odin3-ColorCalib's
 * optical observer model), manual RGB gains for SurfaceFlinger's 4x4 linear PCC matrix (1015),
 * and 385-point 16-bit HPM PostBlendIGC nonlinear Gamma LUT generator for Qualcomm SM8750 DPU.
 */
public final class ColorMath {

    private static final double D65_X = 0.3134524493261819;
    private static final double D65_Y = 0.33080182802444436;
    private static final double[] D65_XYZ = new double[] {
            100.0 * D65_X / D65_Y,
            100.0,
            100.0 * (1.0 - D65_X - D65_Y) / D65_Y
    };

    // CIE 015:2018 daylight S0/S1/S2 integrated against CIE 170-2:2015 2-deg observer
    private static final double[][] DAYLIGHT_XYZ_2015 = new double[][] {
            { 10799.173028368126, 184.73368922490093,  231.90307689555266 },
            { 11302.081335296729, 251.19841679628666,   83.03111230838807 },
            { 12975.904041357900, 3822.7121635248510, -239.29384004919350 }
    };

    private static final double[][] M_XYZ_TO_SRGB = new double[][] {
            {  3.2404542, -1.5371385, -0.4985314 },
            { -0.9692660,  1.8760108,  0.0415560 },
            {  0.0556434, -0.2040259,  1.0572252 }
    };

    public static final int IGC_HPM_ENTRIES = 385;
    public static final int IGC_MAX_VALUE = 65535;

    private static final double DU_ANCHOR;
    private static final double DV_ANCHOR;
    private static final double[] D65_SRGB_REF;

    static {
        double[] raw65 = daylightXy(6500.0);
        double[] uvRaw = xyToUv60(raw65[0], raw65[1]);
        double[] uvExact = xyToUv60(D65_X, D65_Y);
        DU_ANCHOR = uvExact[0] - uvRaw[0];
        DV_ANCHOR = uvExact[1] - uvRaw[1];
        D65_SRGB_REF = matVec(M_XYZ_TO_SRGB, D65_XYZ);
    }

    private ColorMath() {}

    public static final class Result {
        // Normalized linear whitepoint * manual RGB gains (0.15..1.0), zero black-level offset
        public final float r;
        public final float g;
        public final float b;
        public final boolean isIdentity;
        public final int lumRetentionPct;
        public final int swatchColor;

        Result(float r, float g, float b, boolean isIdentity, int lumRetentionPct, int swatchColor) {
            this.r = r;
            this.g = g;
            this.b = b;
            this.isIdentity = isIdentity;
            this.lumRetentionPct = lumRetentionPct;
            this.swatchColor = swatchColor;
        }
    }

    private static double[] matVec(double[][] m, double[] v) {
        return new double[] {
                m[0][0] * v[0] + m[0][1] * v[1] + m[0][2] * v[2],
                m[1][0] * v[0] + m[1][1] * v[1] + m[1][2] * v[2],
                m[2][0] * v[0] + m[2][1] * v[1] + m[2][2] * v[2]
        };
    }

    private static double[] daylightXy(double cct) {
        double t = cct * (1.4388 / 1.4380);
        double x;
        if (t <= 7000.0) {
            x = -4.6070e9 / (t * t * t) + 2.9678e6 / (t * t) + 99.11 / t + 0.244063;
        } else {
            x = -2.0064e9 / (t * t * t) + 1.9018e6 / (t * t) + 247.48 / t + 0.237040;
        }
        double y = -3.0 * x * x + 2.870 * x - 0.275;
        double denom = 0.0241 + 0.2562 * x - 0.7341 * y;
        double m1 = Math.rint(((-1.3515 - 1.7703 * x + 5.9114 * y) / denom) * 1000.0) / 1000.0;
        double m2 = Math.rint(((0.0300 - 31.4424 * x + 30.0717 * y) / denom) * 1000.0) / 1000.0;
        double[] xyz = matVec(DAYLIGHT_XYZ_2015, new double[] { 1.0, m1, m2 });
        double sum = xyz[0] + xyz[1] + xyz[2];
        return new double[] { xyz[0] / sum, xyz[1] / sum };
    }

    private static double[] xyToUv60(double x, double y) {
        double d = -2.0 * x + 12.0 * y + 3.0;
        return new double[] { 4.0 * x / d, 6.0 * y / d };
    }

    private static double[] uv60ToXy(double u, double v) {
        double d = 2.0 * u - 8.0 * v + 4.0;
        return new double[] { 3.0 * u / d, 2.0 * v / d };
    }

    private static double[] targetWhitepointXyz(int cct, int tint) {
        if (cct == 6500 && tint == 0) {
            return new double[] { D65_XYZ[0], D65_XYZ[1], D65_XYZ[2] };
        }
        double[] xy0 = daylightXy(cct);
        double[] uv0 = xyToUv60(xy0[0], xy0[1]);
        double u = uv0[0] + DU_ANCHOR;
        double v = uv0[1] + DV_ANCHOR;

        if (tint != 0) {
            double[] xym = daylightXy(cct - 25.0);
            double[] xyp = daylightXy(cct + 25.0);
            double[] uvm = xyToUv60(xym[0], xym[1]);
            double[] uvp = xyToUv60(xyp[0], xyp[1]);
            double tu = uvp[0] - uvm[0];
            double tv = uvp[1] - uvm[1];
            double nu = -tv;
            double nv = tu;
            if (nv < 0.0) {
                nu = -nu;
                nv = -nv;
            }
            double norm = Math.hypot(nu, nv);
            if (norm < 1e-9) norm = 1.0;
            double step = tint * 0.0005; // +-10 -> +-0.0050 Duv
            u += (nu / norm) * step;
            v += (nv / norm) * step;
        }

        double[] xy = uv60ToXy(u, v);
        return new double[] {
                100.0 * xy[0] / xy[1],
                100.0,
                100.0 * (1.0 - xy[0] - xy[1]) / xy[1]
        };
    }

    private static int encodeSrgbChannel(double lin) {
        double c = Math.max(0.0, Math.min(1.0, lin));
        double s = (c <= 0.0031308) ? (12.92 * c) : (1.055 * Math.pow(c, 1.0 / 2.4) - 0.055);
        return Math.max(0, Math.min(255, (int) Math.round(s * 255.0)));
    }

    /** Standard piecewise IEC 61966-2-1 sRGB EOTF (matches Odin3-ColorCalib build_qdcm_v3.py). */
    public static double srgbEotf(double v) {
        if (v <= 0.0) return 0.0;
        if (v >= 1.0) return 1.0;
        return (v <= 0.04045) ? (v / 12.92) : Math.pow((v + 0.055) / 1.055, 2.4);
    }

    /** Native hardware baseline Gamma (x100) for each Odin 3 QDCM mode. */
    public static int modeDefaultGammaX100(int hwMode) {
        if (hwMode == 258) return 260; // Cinema DCI-P3: Gamma 2.60
        if (hwMode == 259) return 240; // Retro BT.1886: Gamma 2.40
        return TunerPrefs.BASE_GAMMA_SRGB; // Modes 0/1/3/256/257/260 & stock: 2.20
    }

    /** Format hundredths-of-gamma (e.g. 220 -> "2.20", 260 -> "2.60"). */
    public static String formatGamma(int gammaX100) {
        int g = Math.max(TunerPrefs.MIN_GAMMA, Math.min(TunerPrefs.MAX_GAMMA, gammaX100));
        return String.format(Locale.US, "%.2f", g / 100.0);
    }

    /**
     * Build a 385-entry 16-bit HPM PostBlendIGC LUT (0..65535) for SM8750 DPU DSPP IGC V5.0:
     *  - Entries [0..256]   (257 pts): coarse ramp x = i / 256.0 over [0, 1]
     *  - Entries [257..384] (128 pts): 4x high-precision shadow ramp x = j / 1024.0 over [0, 127/1024]
     *
     * Anchors exact black (0 -> 0) and exact white (1 -> 65535) with strict monotonicity so
     * OLED true black (0.000 nit) is never lifted and near-black shadow steps are never crushed.
     *
     * Accepts absolute target Gamma in hundredths (180..280, or 0 = follow hwMode's native default):
     *  - Calibrated Modes 258 (Cinema) / 259 (Retro): pure power-law x^(targetGamma), matching
     *    QDCM Gamma26 (x^2.6) / Gamma24 (x^2.4) bit-for-bit at their mode defaults and moving
     *    monotonically to any absolute target (e.g. 2.60 -> 2.40 genuinely brightens shadows).
     *  - Calibrated sRGB-based modes (0/1/3/256/257/260): srgbEotf(x)^(targetGamma / 2.20),
     *    matching QDCM Rec601 bit-for-bit at 2.20 while preserving the smooth sRGB dark toe.
     *  - Uncalibrated stock (PostBlendGC OFF): pure relative power x^(targetGamma / 2.20) so
     *    2.20 is exact linear passthrough and stock panel gamma is never double-applied.
     */
    public static int[] buildIgcLut385(int targetGammaX100, int hwMode, boolean calibrated) {
        int effG = (targetGammaX100 == TunerPrefs.DEFAULT_GAMMA)
                ? modeDefaultGammaX100(hwMode)
                : Math.max(TunerPrefs.MIN_GAMMA, Math.min(TunerPrefs.MAX_GAMMA, targetGammaX100));
        int[] lut = new int[IGC_HPM_ENTRIES];

        for (int i = 0; i <= 256; i++) {
            double x = i / 256.0;
            double y = evalIgcSample(x, effG, hwMode, calibrated);
            lut[i] = clampLut16(Math.round(y * IGC_MAX_VALUE));
        }
        for (int j = 0; j < 128; j++) {
            double x = j / 1024.0;
            double y = evalIgcSample(x, effG, hwMode, calibrated);
            lut[257 + j] = clampLut16(Math.round(y * IGC_MAX_VALUE));
        }

        // Pin exact hardware endpoints and enforce non-decreasing monotonicity per segment
        lut[0] = 0;
        lut[256] = IGC_MAX_VALUE;
        lut[257] = 0;
        for (int i = 1; i <= 256; i++) {
            if (lut[i] < lut[i - 1]) lut[i] = lut[i - 1];
        }
        for (int j = 1; j < 128; j++) {
            if (lut[257 + j] < lut[257 + j - 1]) lut[257 + j] = lut[257 + j - 1];
        }
        return lut;
    }

    private static double evalIgcSample(double x, int effGammaX100, int hwMode, boolean calibrated) {
        if (x <= 0.0) return 0.0;
        if (x >= 1.0) return 1.0;
        if (!calibrated) {
            double ratio = effGammaX100 / (double) TunerPrefs.BASE_GAMMA_SRGB;
            return (Math.abs(ratio - 1.0) < 1e-6) ? x : Math.pow(x, ratio);
        }
        if (hwMode == 258 || hwMode == 259) {
            return Math.pow(x, effGammaX100 / 100.0);
        }
        double base = srgbEotf(x);
        if (base <= 0.0) return 0.0;
        double ratio = effGammaX100 / (double) TunerPrefs.BASE_GAMMA_SRGB;
        return (Math.abs(ratio - 1.0) < 1e-6) ? base : Math.pow(base, ratio);
    }

    private static int clampLut16(long v) {
        if (v <= 0L) return 0;
        if (v >= IGC_MAX_VALUE) return IGC_MAX_VALUE;
        return (int) v;
    }

    public static Result compute(int cct, int tint, int redPct, int greenPct, int bluePct) {
        double[] xyz = targetWhitepointXyz(cct, tint);
        double[] rgbRaw = matVec(M_XYZ_TO_SRGB, xyz);

        double rw = Math.max(0.05, rgbRaw[0] / D65_SRGB_REF[0]);
        double gw = Math.max(0.05, rgbRaw[1] / D65_SRGB_REF[1]);
        double bw = Math.max(0.05, rgbRaw[2] / D65_SRGB_REF[2]);
        double maxWp = Math.max(rw, Math.max(gw, bw));
        rw /= maxWp;
        gw /= maxWp;
        bw /= maxWp;

        double r = clampGain(rw * (redPct / 100.0));
        double g = clampGain(gw * (greenPct / 100.0));
        double b = clampGain(bw * (bluePct / 100.0));

        boolean identity = Math.abs(r - 1.0) < 1e-4
                && Math.abs(g - 1.0) < 1e-4
                && Math.abs(b - 1.0) < 1e-4;

        int lumPct = (int) Math.round((0.2126 * r + 0.7152 * g + 0.0722 * b) * 100.0);

        double maxVis = Math.max(r, Math.max(g, b));
        int swatch = Color.rgb(
                encodeSrgbChannel(r / maxVis),
                encodeSrgbChannel(g / maxVis),
                encodeSrgbChannel(b / maxVis)
        );

        return new Result((float) r, (float) g, (float) b, identity, lumPct, swatch);
    }

    private static double clampGain(double v) {
        return Math.max(0.15, Math.min(1.0, v));
    }
}
