// SPDX-License-Identifier: GPL-3.0-only
package com.odin3.palette;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

/**
 * Direct-Boot-aware BroadcastReceiver that re-applies saved SurfaceFlinger
 * whitepoint, RGB, saturation, and live 385-point PostBlendIGC Gamma settings
 * automatically after reboot on AYN Odin 3 via PServerBinder (or su fallback),
 * while preserving Mode 1's native 1.1x saturation boost.
 */
public final class BootReceiver extends BroadcastReceiver {

    private static final String TAG = "Odin3-BootReceiver";
    private static final String QDCM_TARGET =
            "/data/vendor/display/qdcm_calib_data_icna3520_amoled_panel_with_DSC.json";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || intent.getAction() == null) {
            return;
        }
        String action = intent.getAction();
        if (!Intent.ACTION_LOCKED_BOOT_COMPLETED.equals(action)
                && !Intent.ACTION_BOOT_COMPLETED.equals(action)
                && !Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) {
            return;
        }

        final TunerPrefs.Config cfg = TunerPrefs.load(context);
        if (!cfg.bootAutoApply || !cfg.enabled || cfg.isNeutral()) {
            Log.i(TAG, "Skip auto-apply on " + action
                    + " (boot=" + cfg.bootAutoApply + ", enabled=" + cfg.enabled + ")");
            return;
        }

        SurfaceFlingerEngine.initStorage(context);
        SurfaceFlingerEngine.setCalibratedProfileHint(TunerPrefs.loadCalibratedHint(context));

        final PendingResult pending = goAsync();
        Thread worker = new Thread(() -> {
            try {
                boolean ready = false;
                for (int i = 0; i < 5; i++) {
                    PServerExecutor.clearCache();
                    PServerExecutor.ExecResult check =
                            PServerExecutor.execShort("service check SurfaceFlinger", 2000);
                    if (check.ok && check.output != null && check.output.contains("found")) {
                        ready = true;
                        break;
                    }
                    Thread.sleep(1000);
                }

                if (!ready) {
                    Log.w(TAG, "SurfaceFlinger or PServer/su not ready on " + action);
                    return;
                }

                // Read current display_color_mode and calibrated QDCM presence in one short call
                PServerExecutor.ExecResult stateRes = PServerExecutor.execShort(
                        "echo \"$(settings get system display_color_mode),$([ -f "
                                + QDCM_TARGET + " ] && echo 1 || echo 0)\"",
                        2000);
                if (stateRes.ok && stateRes.output != null) {
                    String[] parts = stateRes.output.trim().split(",");
                    if (parts.length >= 1) {
                        try {
                            SurfaceFlingerEngine.setCurrentHwModeHint(Integer.parseInt(parts[0].trim()));
                        } catch (NumberFormatException ignored) {}
                    }
                    if (parts.length >= 2) {
                        SurfaceFlingerEngine.setCalibratedProfileHint("1".equals(parts[1].trim()));
                    }
                }

                boolean hasGamma = cfg.isGammaOverride(SurfaceFlingerEngine.getCurrentHwModeHint());
                PServerExecutor.ExecResult first = SurfaceFlingerEngine.applySync(cfg, hasGamma);
                Log.i(TAG, "Boot apply #1 (" + action + "): ok=" + first.ok);

                // Re-apply once more after ColorDisplayService, OdinTools, and Odin Console finish
                // late boot init (stays safely inside Android's 10s BroadcastReceiver.goAsync() budget)
                Thread.sleep(4000);
                PServerExecutor.ExecResult second = SurfaceFlingerEngine.applySync(cfg, hasGamma);
                Log.i(TAG, "Boot apply #2 (" + action + "): ok=" + second.ok);
            } catch (Throwable t) {
                Log.e(TAG, "Boot auto-apply error", t);
            } finally {
                pending.finish();
            }
        }, "Odin3-BootApply");
        worker.start();
    }
}
