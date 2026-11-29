// SPDX-License-Identifier: GPL-3.0-only
package com.odin3.palette;

import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;

/**
 * Direct-Boot-aware preference store backed by device-protected storage
 * so BootReceiver can read user tuning settings immediately after reboot.
 */
public final class TunerPrefs {

    private static final String PREF_NAME = "odin3_palette_v1";

    private static final String KEY_ENABLED = "enabled";
    private static final String KEY_CCT = "cct";
    private static final String KEY_TINT = "tint";
    private static final String KEY_RED = "red_pct";
    private static final String KEY_GREEN = "green_pct";
    private static final String KEY_BLUE = "blue_pct";
    private static final String KEY_SAT = "sat_pct";
    private static final String KEY_CONTRAST = "contrast_pct";
    private static final String KEY_BOOT = "boot_auto_apply";
    private static final String KEY_PREVIEW_SCENE = "preview_scene";

    public static final int DEFAULT_CCT = 6500;
    public static final int DEFAULT_TINT = 0;
    public static final int DEFAULT_RGB = 100;
    public static final int DEFAULT_SAT = 100;
    public static final int DEFAULT_CONTRAST = 100;

    public static final class Config {
        public final boolean enabled;
        public final int cct;
        public final int tint;
        public final int redPct;
        public final int greenPct;
        public final int bluePct;
        public final int satPct;
        public final int contrastPct;
        public final boolean bootAutoApply;

        public Config(boolean enabled, int cct, int tint,
                      int redPct, int greenPct, int bluePct,
                      int satPct, boolean bootAutoApply) {
            this(enabled, cct, tint, redPct, greenPct, bluePct, satPct, DEFAULT_CONTRAST, bootAutoApply);
        }

        public Config(boolean enabled, int cct, int tint,
                      int redPct, int greenPct, int bluePct,
                      int satPct, int contrastPct, boolean bootAutoApply) {
            this.enabled = enabled;
            this.cct = clamp(cct, 5000, 8500);
            this.tint = clamp(tint, -10, 10);
            this.redPct = clamp(redPct, 50, 100);
            this.greenPct = clamp(greenPct, 50, 100);
            this.bluePct = clamp(bluePct, 50, 100);
            this.satPct = clamp(satPct, 0, 150);
            this.contrastPct = clamp(contrastPct, 70, 130);
            this.bootAutoApply = bootAutoApply;
        }

        public static Config defaults(boolean bootAutoApply) {
            return new Config(true, DEFAULT_CCT, DEFAULT_TINT,
                    DEFAULT_RGB, DEFAULT_RGB, DEFAULT_RGB,
                    DEFAULT_SAT, DEFAULT_CONTRAST, bootAutoApply);
        }

        public Config withEnabled(boolean v) {
            return new Config(v, cct, tint, redPct, greenPct, bluePct, satPct, contrastPct, bootAutoApply);
        }

        public Config withCct(int v) {
            return new Config(enabled, v, tint, redPct, greenPct, bluePct, satPct, contrastPct, bootAutoApply);
        }

        public Config withCctAndTint(int newCct, int newTint) {
            return new Config(enabled, newCct, newTint, redPct, greenPct, bluePct, satPct, contrastPct, bootAutoApply);
        }

        public Config withTint(int v) {
            return new Config(enabled, cct, v, redPct, greenPct, bluePct, satPct, contrastPct, bootAutoApply);
        }

        public Config withRed(int v) {
            return new Config(enabled, cct, tint, v, greenPct, bluePct, satPct, contrastPct, bootAutoApply);
        }

        public Config withGreen(int v) {
            return new Config(enabled, cct, tint, redPct, v, bluePct, satPct, contrastPct, bootAutoApply);
        }

        public Config withBlue(int v) {
            return new Config(enabled, cct, tint, redPct, greenPct, v, satPct, contrastPct, bootAutoApply);
        }

        public Config withSat(int v) {
            return new Config(enabled, cct, tint, redPct, greenPct, bluePct, v, contrastPct, bootAutoApply);
        }

        public Config withContrast(int v) {
            return new Config(enabled, cct, tint, redPct, greenPct, bluePct, satPct, v, bootAutoApply);
        }

        public Config withBootAutoApply(boolean v) {
            return new Config(enabled, cct, tint, redPct, greenPct, bluePct, satPct, contrastPct, v);
        }

        public boolean isNeutral() {
            return cct == DEFAULT_CCT && tint == DEFAULT_TINT
                    && redPct == DEFAULT_RGB && greenPct == DEFAULT_RGB && bluePct == DEFAULT_RGB
                    && satPct == DEFAULT_SAT && contrastPct == DEFAULT_CONTRAST;
        }
    }

    private TunerPrefs() {}

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    private static SharedPreferences prefs(Context ctx) {
        Context dps = ctx.createDeviceProtectedStorageContext();
        return dps.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
    }

    public static Config load(Context ctx) {
        SharedPreferences p = prefs(ctx);
        return new Config(
                p.getBoolean(KEY_ENABLED, true),
                p.getInt(KEY_CCT, DEFAULT_CCT),
                p.getInt(KEY_TINT, DEFAULT_TINT),
                p.getInt(KEY_RED, DEFAULT_RGB),
                p.getInt(KEY_GREEN, DEFAULT_RGB),
                p.getInt(KEY_BLUE, DEFAULT_RGB),
                p.getInt(KEY_SAT, DEFAULT_SAT),
                p.getInt(KEY_CONTRAST, DEFAULT_CONTRAST),
                p.getBoolean(KEY_BOOT, false)
        );
    }

    public static void save(Context ctx, Config c) {
        prefs(ctx).edit()
                .putBoolean(KEY_ENABLED, c.enabled)
                .putInt(KEY_CCT, c.cct)
                .putInt(KEY_TINT, c.tint)
                .putInt(KEY_RED, c.redPct)
                .putInt(KEY_GREEN, c.greenPct)
                .putInt(KEY_BLUE, c.bluePct)
                .putInt(KEY_SAT, c.satPct)
                .putInt(KEY_CONTRAST, c.contrastPct)
                .putBoolean(KEY_BOOT, c.bootAutoApply)
                .apply();
    }

    public static int loadPreviewScene(Context ctx) {
        return clamp(prefs(ctx).getInt(KEY_PREVIEW_SCENE, 0), 0, 4);
    }

    public static void savePreviewScene(Context ctx, int scene) {
        prefs(ctx).edit().putInt(KEY_PREVIEW_SCENE, clamp(scene, 0, 4)).apply();
    }

    public static void syncBootReceiver(Context ctx, boolean enable) {
        try {
            PackageManager pm = ctx.getPackageManager();
            ComponentName cn = new ComponentName(ctx.getApplicationContext(), BootReceiver.class);
            int target = enable
                    ? PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                    : PackageManager.COMPONENT_ENABLED_STATE_DISABLED;
            int current = pm.getComponentEnabledSetting(cn);
            boolean alreadyMatches = (enable && current == PackageManager.COMPONENT_ENABLED_STATE_ENABLED)
                    || (!enable && (current == PackageManager.COMPONENT_ENABLED_STATE_DISABLED
                    || current == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT));
            if (!alreadyMatches) {
                pm.setComponentEnabledSetting(cn, target, PackageManager.DONT_KILL_APP);
            }
        } catch (Throwable ignored) {}
    }
}
