// SPDX-License-Identifier: GPL-3.0-only
package com.odin3.palette;

import android.os.SystemClock;

import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Applies real-time SurfaceFlinger 1015 (4x4 hardware affine PCC color matrix: whitepoint,
 * RGB & midpoint-anchored contrast), 1022 (global saturation), and Odin 3 QDCM hardware
 * display_color_mode (0 / 256 / 257 / 258 / 259 / 3 / 260, plus legacy 1) with 32 ms drag coalescing.
 * Every command is crafted <= 210 UTF-8 bytes with single-line output so PServerBinder
 * executes it directly in ~3 ms with zero SIGPIPE or buffer truncation.
 */
public final class SurfaceFlingerEngine {

    public interface Callback {
        void onComplete(boolean ok, String detail);
    }

    private static final float NATIVE_MODE1_SAT = 1.10f;
    private static final long MIN_INTERVAL_MS = 32L;

    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "Odin3-SF-Worker");
        t.setDaemon(true);
        return t;
    });

    private static final AtomicReference<PendingRequest> PENDING = new AtomicReference<>(null);
    private static final AtomicBoolean SCHEDULED = new AtomicBoolean(false);
    private static volatile long lastApplyMs = 0L;
    private static volatile int currentHwMode = 0;

    private static final class PendingRequest {
        final TunerPrefs.Config config;
        final boolean immediate;
        final Callback callback;

        PendingRequest(TunerPrefs.Config config, boolean immediate, Callback callback) {
            this.config = config;
            this.immediate = immediate;
            this.callback = callback;
        }
    }

    private SurfaceFlingerEngine() {}

    public static boolean isSupportedHwMode(int mode) {
        return mode == 0 || mode == 1 || mode == 3
                || (mode >= 256 && mode <= 260);
    }

    public static void setCurrentHwModeHint(int mode) {
        if (isSupportedHwMode(mode)) {
            currentHwMode = mode;
        }
    }

    public static int getCurrentHwModeHint() {
        return currentHwMode;
    }

    /**
     * Build a pservice-safe (<= 240 UTF-8 bytes; worst case ~205 B) single-line command
     * for SurfaceFlinger 1015 (column-major 4x4 affine matrix) + 1022 (saturation).
     * Preserves Mode 1's native 1.10x boost cleanly when satPct == 100 or tuning is bypassed.
     */
    public static String buildApplyCommand(TunerPrefs.Config cfg, int hwMode) {
        float modeBaseSat = (hwMode == 1) ? NATIVE_MODE1_SAT : 1.00f;
        if (!cfg.enabled) {
            return String.format(Locale.US,
                    "service call SurfaceFlinger 1015 i32 0 >/dev/null;"
                            + "service call SurfaceFlinger 1022 f %.3f >/dev/null;echo OK",
                    modeBaseSat);
        }
        ColorMath.Result cm = ColorMath.compute(
                cfg.cct, cfg.tint, cfg.redPct, cfg.greenPct, cfg.bluePct, cfg.contrastPct);
        String matCmd;
        if (cm.isIdentity) {
            matCmd = "service call SurfaceFlinger 1015 i32 0 >/dev/null";
        } else {
            matCmd = String.format(Locale.US,
                    "service call SurfaceFlinger 1015 i32 1 "
                            + "f %.4f f 0 f 0 f 0 "
                            + "f 0 f %.4f f 0 f 0 "
                            + "f 0 f 0 f %.4f f 0 "
                            + "f %.4f f %.4f f %.4f f 1 >/dev/null",
                    cm.mR, cm.mG, cm.mB, cm.tR, cm.tG, cm.tB);
        }
        float effSat = Math.max(0.0f, Math.min(1.65f, modeBaseSat * (cfg.satPct / 100.0f)));
        String satCmd = String.format(Locale.US,
                "service call SurfaceFlinger 1022 f %.3f >/dev/null", effSat);
        return matCmd + ";" + satCmd + ";echo OK";
    }

    public static void applyAsync(TunerPrefs.Config cfg, boolean immediate, Callback cb) {
        PENDING.set(new PendingRequest(cfg, immediate, cb));
        if (SCHEDULED.compareAndSet(false, true)) {
            WORKER.execute(SurfaceFlingerEngine::drainQueue);
        }
    }

    private static void drainQueue() {
        try {
            while (true) {
                PendingRequest req = PENDING.getAndSet(null);
                if (req == null) {
                    SCHEDULED.set(false);
                    if (PENDING.get() != null && SCHEDULED.compareAndSet(false, true)) {
                        continue;
                    }
                    return;
                }
                if (!req.immediate) {
                    long elapsed = SystemClock.uptimeMillis() - lastApplyMs;
                    if (elapsed < MIN_INTERVAL_MS) {
                        try {
                            Thread.sleep(MIN_INTERVAL_MS - elapsed);
                        } catch (InterruptedException ignored) {}
                        PendingRequest newer = PENDING.getAndSet(null);
                        if (newer != null) {
                            req = newer;
                        }
                    }
                }
                PServerExecutor.ExecResult res = applySync(req.config);
                lastApplyMs = SystemClock.uptimeMillis();
                if (req.callback != null) {
                    req.callback.onComplete(res.ok, res.output);
                }
            }
        } catch (Throwable t) {
            SCHEDULED.set(false);
        }
    }

    public static PServerExecutor.ExecResult applySync(TunerPrefs.Config cfg) {
        String cmd = buildApplyCommand(cfg, currentHwMode);
        PServerExecutor.ExecResult r = PServerExecutor.execShort(cmd, 3000);
        boolean ok = r.ok && r.output != null
                && !r.output.contains("Error:")
                && !r.output.contains("Permission Denial")
                && (r.output.contains("OK") || r.output.isEmpty());
        if (!ok) {
            return new PServerExecutor.ExecResult(false, r.exitCode,
                    r.output == null || r.output.isEmpty() ? "SurfaceFlinger call failed" : r.output);
        }
        return new PServerExecutor.ExecResult(true, 0, r.output);
    }

    public static void setHardwareColorModeAsync(int mode, TunerPrefs.Config cfg, Callback cb) {
        if (!isSupportedHwMode(mode)) {
            if (cb != null) cb.onComplete(false, "Unsupported mode: " + mode);
            return;
        }
        WORKER.execute(() -> {
            currentHwMode = mode;
            String cmd = "settings put system display_color_mode " + mode + " >/dev/null;echo OK";
            PServerExecutor.ExecResult r = PServerExecutor.execShort(cmd, 3000);
            if (r.ok && cfg != null && cfg.enabled && !cfg.isNeutral()) {
                try {
                    Thread.sleep(160);
                } catch (InterruptedException ignored) {}
                applySync(cfg);
            }
            if (cb != null) {
                cb.onComplete(r.ok, r.output);
            }
        });
    }
}
