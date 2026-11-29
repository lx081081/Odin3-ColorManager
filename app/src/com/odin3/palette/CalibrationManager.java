// SPDX-License-Identifier: GPL-3.0-only
package com.odin3.palette;

import android.content.Context;
import android.net.Uri;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.zip.GZIPInputStream;

/**
 * Manages AYN Odin 3 native QDCM V3 HPM hardware calibration install (built-in D65 or
 * custom JSON via SAF), uninstall, interference audit, and cleanup directly through
 * PServerBinder (zero scripts needed!).
 */
public final class CalibrationManager {

    public static final String BUNDLED_D65_SHA256 =
            "5d1f53c899d08d17fea8d3e63a9016b6579c869e3202e224e52fa34843dc0b25";
    public static final String BUNDLED_D65_MD5 =
            "41274effc7271b7a7bedea05cc0320d7";
    // Companion Odin3-ColorCalib v0.1.0 3-mode D65 profile (enables one-tap upgrade to 7-mode).
    public static final String LEGACY_D65_3MODE_MD5 =
            "fc059b86bb2c6bcf6bf2e0e2621da3cb";

    private static final String ASSET_HELPER = "odin3_calib_helper.sh";
    private static final String ASSET_QDCM_GZ = "qdcm_d65.json.gz";
    private static final int MAX_CUSTOM_JSON_BYTES = 4 * 1024 * 1024;

    public static final class OpResult {
        public final boolean ok;
        public final boolean unchanged;
        public final String output;

        public OpResult(boolean ok, boolean unchanged, String output) {
            this.ok = ok;
            this.unchanged = unchanged;
            this.output = output != null ? output : "";
        }

        public OpResult(boolean ok, String output) {
            this(ok, output != null && output.trim().startsWith("UNCHANGED:"), output);
        }
    }

    private CalibrationManager() {}

    private static File ensureHelper(Context ctx) throws IOException {
        File dir = ctx.createDeviceProtectedStorageContext().getFilesDir();
        if (!dir.exists()) dir.mkdirs();
        File out = new File(dir, ASSET_HELPER);
        try (InputStream in = ctx.getAssets().open(ASSET_HELPER);
             FileOutputStream fos = new FileOutputStream(out, false)) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) != -1) {
                fos.write(buf, 0, n);
            }
        }
        out.setReadable(true, false);
        return out;
    }

    private static File ensureBundledQdcmJson(Context ctx) throws Exception {
        File dir = ctx.createDeviceProtectedStorageContext().getFilesDir();
        if (!dir.exists()) dir.mkdirs();
        File out = new File(dir, "qdcm_d65.json");
        if (out.isFile() && BUNDLED_D65_SHA256.equals(sha256Hex(out))) {
            out.setReadable(true, false);
            return out;
        }
        File tmp = new File(dir, "qdcm_d65.json.tmp");
        try (InputStream rawIn = ctx.getAssets().open(ASSET_QDCM_GZ);
             GZIPInputStream gzis = new GZIPInputStream(rawIn);
             FileOutputStream fos = new FileOutputStream(tmp, false)) {
            byte[] buf = new byte[16384];
            int n;
            while ((n = gzis.read(buf)) != -1) {
                fos.write(buf, 0, n);
            }
        }
        String got = sha256Hex(tmp);
        if (!BUNDLED_D65_SHA256.equals(got)) {
            tmp.delete();
            throw new IOException("Bundled QDCM SHA-256 mismatch: " + got);
        }
        if (out.exists()) out.delete();
        if (!tmp.renameTo(out)) {
            throw new IOException("Failed to stage qdcm_d65.json");
        }
        out.setReadable(true, false);
        return out;
    }

    private static String sha256Hex(File f) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        try (FileInputStream fis = new FileInputStream(f)) {
            byte[] buf = new byte[16384];
            int n;
            while ((n = fis.read(buf)) != -1) {
                md.update(buf, 0, n);
            }
        }
        return toHex(md.digest());
    }

    private static String sha256Hex(byte[] data) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        return toHex(md.digest(data));
    }

    private static String toHex(byte[] d) {
        StringBuilder sb = new StringBuilder(64);
        for (byte b : d) {
            sb.append(String.format(Locale.US, "%02x", b & 0xFF));
        }
        return sb.toString();
    }

    public static InterferenceAuditor.AuditReport probe(Context ctx, TunerPrefs.Config activeCfg) {
        PServerExecutor.clearCache();
        PServerExecutor.Backend b = PServerExecutor.resolveBackend();
        if (b == PServerExecutor.Backend.NONE) {
            return InterferenceAuditor.parseProbe(
                    "", false, PServerExecutor.isBlockedBySelinux(), "None", 100, false);
        }
        try {
            File helper = ensureHelper(ctx);
            String cmd = "sh " + PServerExecutor.shellQuote(helper.getAbsolutePath()) + " probe";
            PServerExecutor.ExecResult r = PServerExecutor.execScript(ctx, cmd, 8000);
            int ownSat = (activeCfg != null && activeCfg.enabled) ? activeCfg.satPct : 100;
            boolean ownMat = activeCfg != null && activeCfg.enabled && !activeCfg.isNeutral();
            return InterferenceAuditor.parseProbe(
                    r.output, true, false, PServerExecutor.getBackendLabel(), ownSat, ownMat);
        } catch (Throwable t) {
            return InterferenceAuditor.parseProbe(
                    "", false, PServerExecutor.isBlockedBySelinux(), PServerExecutor.getBackendLabel(), 100, false);
        }
    }

    public static OpResult installBundledD65(Context ctx, boolean forcePanel) {
        try {
            File helper = ensureHelper(ctx);
            File json = ensureBundledQdcmJson(ctx);
            return runInstallStaged(ctx, helper, json, BUNDLED_D65_SHA256, forcePanel);
        } catch (Throwable t) {
            return new OpResult(false, false, String.valueOf(t.getMessage()));
        }
    }

    public static OpResult installCustomUri(Context ctx, Uri uri, boolean forcePanel) {
        File staged = null;
        try {
            byte[] raw;
            try (InputStream in = ctx.getContentResolver().openInputStream(uri)) {
                if (in == null) {
                    return new OpResult(false, false, "Unable to open selected file");
                }
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[16384];
                int total = 0;
                int n;
                while ((n = in.read(buf)) != -1) {
                    total += n;
                    if (total > MAX_CUSTOM_JSON_BYTES) {
                        return new OpResult(false, false, "File exceeds 4 MB limit");
                    }
                    bos.write(buf, 0, n);
                }
                raw = bos.toByteArray();
            }
            if (raw.length == 0) {
                return new OpResult(false, false, "Selected file is empty");
            }
            if (raw.length >= 3
                    && (raw[0] & 0xFF) == 0xEF
                    && (raw[1] & 0xFF) == 0xBB
                    && (raw[2] & 0xFF) == 0xBF) {
                return new OpResult(false, false, "UTF-8 BOM is not supported in QDCM JSON");
            }
            String sha = sha256Hex(raw);
            File dir = ctx.createDeviceProtectedStorageContext().getFilesDir();
            if (!dir.exists()) dir.mkdirs();
            staged = new File(dir, "upload_profile.json");
            try (FileOutputStream fos = new FileOutputStream(staged, false)) {
                fos.write(raw);
                fos.getFD().sync();
            }
            staged.setReadable(true, false);
            File helper = ensureHelper(ctx);
            return runInstallStaged(ctx, helper, staged, sha, forcePanel);
        } catch (Throwable t) {
            return new OpResult(false, false, String.valueOf(t.getMessage()));
        } finally {
            if (staged != null) {
                //noinspection ResultOfMethodCallIgnored
                staged.delete();
            }
        }
    }

    private static OpResult runInstallStaged(
            Context ctx, File helper, File jsonFile, String sha256, boolean forcePanel) {
        String hq = PServerExecutor.shellQuote(helper.getAbsolutePath());
        String jq = PServerExecutor.shellQuote(jsonFile.getAbsolutePath());
        String forceFlag = forcePanel ? " --force" : "";
        String script = "sh " + hq + " install " + jq + " --sha256 " + sha256 + forceFlag + "\n"
                + "rc=$?\n"
                + "if [ \"$rc\" = 0 ]; then\n"
                + "    sh " + hq + " clean-interference\n"
                + "fi\n"
                + "exit $rc\n";
        PServerExecutor.ExecResult r = PServerExecutor.execScript(ctx, script, 60000);
        String msg = r.output == null ? "" : r.output.trim();
        if (!r.ok) {
            return new OpResult(false, false,
                    msg.isEmpty() ? ("Install failed (code " + r.exitCode + ")") : msg);
        }
        return new OpResult(true, msg.startsWith("UNCHANGED:"), msg);
    }

    public static OpResult uninstallAndRestore(Context ctx, boolean forcePanel) {
        try {
            File helper = ensureHelper(ctx);
            String forceFlag = forcePanel ? " --force" : "";
            String script = "sh " + PServerExecutor.shellQuote(helper.getAbsolutePath())
                    + " uninstall" + forceFlag;
            PServerExecutor.ExecResult r = PServerExecutor.execScript(ctx, script, 15000);
            String msg = r.output == null ? "" : r.output.trim();
            if (!r.ok) {
                return new OpResult(false, false,
                        msg.isEmpty() ? ("Uninstall failed (code " + r.exitCode + ")") : msg);
            }
            return new OpResult(true, msg.startsWith("UNCHANGED:"), msg);
        } catch (Throwable t) {
            return new OpResult(false, false, String.valueOf(t.getMessage()));
        }
    }

    public static OpResult cleanSystemInterference(Context ctx) {
        try {
            File helper = ensureHelper(ctx);
            String script = "sh " + PServerExecutor.shellQuote(helper.getAbsolutePath()) + " clean-interference";
            PServerExecutor.ExecResult r = PServerExecutor.execScript(ctx, script, 8000);
            return new OpResult(r.ok, false, r.output);
        } catch (Throwable t) {
            return new OpResult(false, false, String.valueOf(t.getMessage()));
        }
    }

    public static OpResult rebootDevice() {
        PServerExecutor.ExecResult r = PServerExecutor.execShort("svc power reboot || reboot", 3000);
        return new OpResult(r.ok, false, r.output);
    }
}
