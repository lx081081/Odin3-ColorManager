// SPDX-License-Identifier: GPL-3.0-only
package com.odin3.palette;

import android.content.Context;
import android.os.SystemClock;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Applies real-time hardware display controls on AYN Odin 3 (SM8750):
 *  - SurfaceFlinger 1015: 4x4 linear diagonal PCC matrix (CIE 2015 2deg whitepoint & RGB gains,
 *    zero black-level offset so OLED true black is never crushed or lifted)
 *  - SurfaceFlinger 1022: global saturation (preserving Mode 1's native 1.10x boost)
 *  - Qualcomm SDM DisplayAPI (vndservice display.qservice QDCM_SVC_CMDS cmd=109):
 *    live 385-point 16-bit HPM PostBlendIGC nonlinear Gamma LUT (~12 ms, zero reboot,
 *    zero black crush, preserving 3D LUT + panel GC calibration + DEVICE hardware composition)
 *  - Hardware display_color_mode switching (0 / 256 / 257 / 258 / 259 / 3 / 260, plus legacy 1)
 */
public final class SurfaceFlingerEngine {

    public interface Callback {
        void onComplete(boolean ok, String detail);
    }

    private static final float NATIVE_MODE1_SAT = 1.10f;
    private static final long MIN_INTERVAL_MS = 32L;

    // Qualcomm SDM DisplayAPI (libsdm-disp-vndapis.so -> display.qservice QDCM_SVC_CMDS=24)
    private static final int QSERVICE_QDCM_SVC_CMDS = 24;
    private static final int DISP_API_CMD_SET_GLOBAL_IGC = 109;
    private static final int IGC_PARCEL_TOTAL_BYTES = 15396; // 24-byte header + 15372-byte lut_info
    private static final int IGC_LUT_FLAGS_HPM_DITHER = 3;   // bit0=ditherEnable, bit1=HPM(385)
    private static final int IGC_DITHER_STRENGTH = 4;        // matches QDCM V3 HPM ditherStrength=4

    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "Odin3-SF-Worker");
        t.setDaemon(true);
        return t;
    });

    private static final AtomicReference<PendingRequest> PENDING = new AtomicReference<>(null);
    private static final AtomicBoolean SCHEDULED = new AtomicBoolean(false);
    private static volatile long lastApplyMs = 0L;
    private static volatile int currentHwMode = 0;
    private static volatile boolean calibratedProfileHint = true;
    private static volatile File scriptDir = null;

    // Live PostBlendIGC session state (accessed on WORKER / synchronized via IGC_LOCK)
    private static final Object IGC_LOCK = new Object();
    private static volatile long cachedDisplayApiHandle = -1L;
    private static volatile boolean igcModifiedInSession = false;
    private static volatile String lastIgcKey = null;

    private static final class PendingRequest {
        final TunerPrefs.Config config;
        final boolean immediate;
        final boolean forceIgc;
        final Callback callback;

        PendingRequest(TunerPrefs.Config config, boolean immediate, boolean forceIgc, Callback callback) {
            this.config = config;
            this.immediate = immediate;
            this.forceIgc = forceIgc;
            this.callback = callback;
        }
    }

    private SurfaceFlingerEngine() {}

    /** Initialize Direct-Boot-safe script directory for staging live IGC vndservice commands. */
    public static void initStorage(Context ctx) {
        if (ctx == null) return;
        try {
            Context dps = ctx.createDeviceProtectedStorageContext();
            File dir = dps.getFilesDir();
            if (dir != null) {
                dir.mkdirs();
                scriptDir = dir;
            }
        } catch (Throwable ignored) {}
    }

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

    public static void setCalibratedProfileHint(boolean active) {
        calibratedProfileHint = active;
    }

    public static boolean isCalibratedProfileHint() {
        return calibratedProfileHint;
    }

    /**
     * Build a pservice-safe (<= 240 UTF-8 bytes; worst case ~185 B) single-line command
     * for SurfaceFlinger 1015 (pure diagonal linear PCC matrix, zero offset) + 1022 (saturation).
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
                cfg.cct, cfg.tint, cfg.redPct, cfg.greenPct, cfg.bluePct);
        String matCmd;
        if (cm.isIdentity) {
            matCmd = "service call SurfaceFlinger 1015 i32 0 >/dev/null";
        } else {
            matCmd = String.format(Locale.US,
                    "service call SurfaceFlinger 1015 i32 1 "
                            + "f %.4f f 0 f 0 f 0 "
                            + "f 0 f %.4f f 0 f 0 "
                            + "f 0 f 0 f %.4f f 0 "
                            + "f 0 f 0 f 0 f 1 >/dev/null",
                    cm.r, cm.g, cm.b);
        }
        float effSat = Math.max(0.0f, Math.min(1.65f, modeBaseSat * (cfg.satPct / 100.0f)));
        String satCmd = String.format(Locale.US,
                "service call SurfaceFlinger 1022 f %.3f >/dev/null", effSat);
        return matCmd + ";" + satCmd + ";echo OK";
    }

    /**
     * Parse DisplayAPI client handle from `vndservice call display.qservice 24 i32 0 i32 8 i32 0 i32 0`.
     * Expected reply: `Result: Parcel( 00000000 00000008 00000002 00000000 '...')`.
     * Returns positive client handle on success, or -1 on error.
     */
    public static long parseInitHandle(String vndOutput) {
        if (vndOutput == null || vndOutput.isEmpty() || vndOutput.contains("Error:")) {
            return -1L;
        }
        int start = vndOutput.indexOf("Parcel(");
        if (start < 0) return -1L;
        String body = vndOutput.substring(start + 7);
        List<Long> words = new ArrayList<>(4);
        int i = 0;
        int n = body.length();
        while (i < n && words.size() < 4) {
            char c = body.charAt(i);
            if (c == '\'') {
                // Skip ASCII dump column until closing quote or newline
                int nextQuote = body.indexOf('\'', i + 1);
                if (nextQuote < 0) break;
                i = nextQuote + 1;
                continue;
            }
            if (isHex(c)) {
                int j = i;
                while (j < n && isHex(body.charAt(j))) j++;
                // Skip hex offset prefix like "0x00000000:"
                if (j < n && (body.charAt(j) == 'x' || body.charAt(j) == 'X')) {
                    while (j < n && body.charAt(j) != ':' && body.charAt(j) != ' ') j++;
                    i = j + 1;
                    continue;
                }
                if (j - i == 8 && (j >= n || body.charAt(j) != ':')) {
                    words.add(Long.parseLong(body.substring(i, j), 16));
                }
                i = j;
            } else {
                i++;
            }
        }
        if (words.size() < 4) return -1L;
        long status = words.get(0);
        long size = words.get(1);
        if (status != 0L || size != 8L) return -1L;
        long lo = words.get(2) & 0xFFFFFFFFL;
        long hi = words.get(3) & 0xFFFFFFFFL;
        long handle = (hi << 32) | lo;
        return handle > 0L ? handle : -1L;
    }

    private static boolean isHex(char c) {
        return (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
    }

    /**
     * Build a self-contained shell script that invokes `vndservice call display.qservice 24`
     * with DisplayAPI command 109 (SetGlobalIgcLutConfig) carrying a 385-point 16-bit HPM LUT
     * packed into signed i64 pairs (~19 KB, executes in ~12 ms on SM8750).
     */
    public static String buildIgcScript(long handle, int[] lut385, boolean enable) {
        if (lut385 == null || lut385.length != ColorMath.IGC_HPM_ENTRIES) {
            throw new IllegalArgumentException("Expected 385-entry HPM IGC LUT");
        }
        // Payload layout: 6 header words (24 B) + 3843 lut_info words (15372 B) = 3849 words (15396 B)
        // Header: [cmd=109, has_payload=1, handle_lo, handle_hi, disp_id=0, hdr_flag(1=enable,0=disable)]
        // lut_info: [flags=3(HPM|Dither), num_entries=385, dither_strength=4, c0[1024], c1[1024], c2[1024], ext[768]]
        final int totalWords = 3849;
        int[] payload = new int[totalWords];
        payload[0] = DISP_API_CMD_SET_GLOBAL_IGC;
        payload[1] = 1;
        payload[2] = (int) (handle & 0xFFFFFFFFL);
        payload[3] = (int) ((handle >>> 32) & 0xFFFFFFFFL);
        payload[4] = 0;
        payload[5] = enable ? 1 : 0;

        payload[6] = IGC_LUT_FLAGS_HPM_DITHER;
        payload[7] = ColorMath.IGC_HPM_ENTRIES;
        payload[8] = IGC_DITHER_STRENGTH;
        System.arraycopy(lut385, 0, payload, 9, ColorMath.IGC_HPM_ENTRIES);           // R (c0[0..384])
        System.arraycopy(lut385, 0, payload, 9 + 1024, ColorMath.IGC_HPM_ENTRIES);    // G (c1[0..384])
        System.arraycopy(lut385, 0, payload, 9 + 2048, ColorMath.IGC_HPM_ENTRIES);    // B (c2[0..384])

        StringBuilder sb = new StringBuilder(20480);
        sb.append("#!/system/bin/sh\n");
        sb.append("out=$(vndservice call display.qservice ").append(QSERVICE_QDCM_SVC_CMDS)
                .append(" i32 0 i32 ").append(IGC_PARCEL_TOTAL_BYTES);
        for (int i = 0; i < totalWords - 1; i += 2) {
            long lo = payload[i] & 0xFFFFFFFFL;
            long hi = payload[i + 1] & 0xFFFFFFFFL;
            long packed = (hi << 32) | lo;
            sb.append(" i64 ").append(packed);
        }
        sb.append(" i32 ").append(payload[totalWords - 1]);
        sb.append(" 2>&1)\n");
        sb.append("case \"$out\" in *Error:*) printf '%s\\n' \"$out\" | head -n 1 ;; ")
                .append("*00000000*) echo OK ;; *) printf '%s\\n' \"$out\" | head -n 1 ;; esac\n");
        return sb.toString();
    }

    public static void applyAsync(TunerPrefs.Config cfg, boolean immediate, Callback cb) {
        applyAsync(cfg, immediate, false, cb);
    }

    public static void applyAsync(TunerPrefs.Config cfg, boolean immediate, boolean forceIgc, Callback cb) {
        PendingRequest prev = PENDING.getAndSet(new PendingRequest(cfg, immediate, forceIgc, cb));
        // Preserve forceIgc flag if a coalesced pending request already asked for it
        if (prev != null && prev.forceIgc && !forceIgc) {
            PENDING.set(new PendingRequest(cfg, immediate, true, cb));
        }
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
                            boolean keepForce = req.forceIgc || newer.forceIgc;
                            req = keepForce && !newer.forceIgc
                                    ? new PendingRequest(newer.config, newer.immediate, true, newer.callback)
                                    : newer;
                        }
                    }
                }
                PServerExecutor.ExecResult res = applySync(req.config, req.forceIgc);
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
        return applySync(cfg, false);
    }

    public static PServerExecutor.ExecResult applySync(TunerPrefs.Config cfg, boolean forceIgc) {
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

        // Apply live 385-point hardware PostBlendIGC Gamma LUT only when needed
        int modeDefaultGamma = ColorMath.modeDefaultGammaX100(currentHwMode);
        int effGamma = cfg.enabled ? cfg.effectiveGammaX100(currentHwMode) : modeDefaultGamma;
        boolean isOverride = cfg.enabled && cfg.isGammaOverride(currentHwMode);
        boolean needIgc = forceIgc || isOverride || igcModifiedInSession;
        if (needIgc) {
            PServerExecutor.ExecResult igcRes = applyIgcSync(effGamma, currentHwMode, calibratedProfileHint, forceIgc);
            if (!igcRes.ok) {
                return igcRes;
            }
        }
        return new PServerExecutor.ExecResult(true, 0, r.output);
    }

    private static PServerExecutor.ExecResult applyIgcSync(
            int effGammaX100, int hwMode, boolean calibrated, boolean force) {
        synchronized (IGC_LOCK) {
            String key = effGammaX100 + ":" + hwMode + ":" + calibrated;
            if (!force && key.equals(lastIgcKey)) {
                return new PServerExecutor.ExecResult(true, 0, "UNCHANGED");
            }
            File dir = scriptDir;
            if (dir == null) {
                return new PServerExecutor.ExecResult(false, 2, "IGC staging directory unavailable");
            }

            long handle = ensureDisplayApiHandle(false);
            if (handle <= 0L) {
                return new PServerExecutor.ExecResult(false, 3, "DisplayAPI init failed");
            }

            int modeDefaultGamma = ColorMath.modeDefaultGammaX100(hwMode);
            boolean isModeDefault = (effGammaX100 == modeDefaultGamma);
            boolean enableIgc = calibrated || !isModeDefault;
            int[] lut385 = ColorMath.buildIgcLut385(effGammaX100, hwMode, calibrated);
            PServerExecutor.ExecResult res = pushIgcWithHandle(dir, handle, lut385, enableIgc);
            if (!res.ok) {
                // Retry once with a fresh DisplayAPI handle in case composer-service restarted
                long fresh = ensureDisplayApiHandle(true);
                if (fresh > 0L) {
                    res = pushIgcWithHandle(dir, fresh, lut385, enableIgc);
                }
            }
            if (res.ok) {
                lastIgcKey = key;
                igcModifiedInSession = !isModeDefault;
            }
            return res;
        }
    }

    private static long ensureDisplayApiHandle(boolean forceRefresh) {
        if (!forceRefresh && cachedDisplayApiHandle > 0L) {
            return cachedDisplayApiHandle;
        }
        PServerExecutor.ExecResult initRes = PServerExecutor.execShort(
                "vndservice call display.qservice " + QSERVICE_QDCM_SVC_CMDS + " i32 0 i32 8 i32 0 i32 0 2>&1",
                3000);
        long handle = initRes.ok ? parseInitHandle(initRes.output) : -1L;
        if (handle > 0L) {
            cachedDisplayApiHandle = handle;
        } else {
            cachedDisplayApiHandle = -1L;
        }
        return handle;
    }

    private static PServerExecutor.ExecResult pushIgcWithHandle(
            File dir, long handle, int[] lut385, boolean enableIgc) {
        try {
            String script = buildIgcScript(handle, lut385, enableIgc);
            File tmp = new File(dir, "apply_igc.sh.tmp");
            File target = new File(dir, "apply_igc.sh");
            try (FileOutputStream fos = new FileOutputStream(tmp, false)) {
                fos.write(script.getBytes(StandardCharsets.US_ASCII));
            }
            tmp.setReadable(true, false);
            if (!tmp.renameTo(target)) {
                // Fallback direct write if rename across existing target fails
                try (FileOutputStream fos = new FileOutputStream(target, false)) {
                    fos.write(script.getBytes(StandardCharsets.US_ASCII));
                }
                tmp.delete();
            }
            target.setReadable(true, false);
            String runCmd = "sh " + target.getAbsolutePath();
            PServerExecutor.ExecResult r = PServerExecutor.execShort(runCmd, 3500);
            boolean ok = r.ok && r.output != null && r.output.trim().equals("OK");
            if (ok) {
                return new PServerExecutor.ExecResult(true, 0, "OK");
            }
            return new PServerExecutor.ExecResult(false, r.exitCode != 0 ? r.exitCode : 1,
                    r.output == null || r.output.isEmpty() ? "DisplayAPI IGC apply failed" : r.output);
        } catch (Throwable t) {
            return new PServerExecutor.ExecResult(false, 1, String.valueOf(t.getMessage()));
        }
    }

    public static void setHardwareColorModeAsync(int mode, TunerPrefs.Config cfg, Callback cb) {
        if (!isSupportedHwMode(mode)) {
            if (cb != null) cb.onComplete(false, "Unsupported mode: " + mode);
            return;
        }
        WORKER.execute(() -> {
            currentHwMode = mode;
            synchronized (IGC_LOCK) {
                // Mode switch reloads the new mode's native QDCM PostBlendIGC inside composer-service
                lastIgcKey = null;
                igcModifiedInSession = false;
            }
            String cmd = "settings put system display_color_mode " + mode + " >/dev/null;echo OK";
            PServerExecutor.ExecResult r = PServerExecutor.execShort(cmd, 3000);
            if (r.ok && cfg != null && cfg.enabled && !cfg.isNeutral(mode)) {
                try {
                    Thread.sleep(160);
                } catch (InterruptedException ignored) {}
                boolean needForceIgc = cfg.isGammaOverride(mode);
                applySync(cfg, needForceIgc);
            }
            if (cb != null) {
                cb.onComplete(r.ok, r.output);
            }
        });
    }
}
