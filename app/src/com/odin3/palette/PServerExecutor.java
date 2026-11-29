// SPDX-License-Identifier: GPL-3.0-only
package com.odin3.palette;

import android.content.Context;
import android.os.IBinder;
import android.os.Parcel;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

/**
 * Dual privileged executor for AYN Odin 3:
 *   1. Native AYN PServerBinder (/system/bin/pservice, uid=0) — exact same Binder IPC used by
 *      OdinTools, zero root required on stock Odin 3 (when "Force SeLinux" is off / Permissive).
 *   2. Standard su fallback (Magisk / KernelSU / APatch) when Force SeLinux is enabled on rooted units.
 *
 * Respects pservice's hardwired internal quirks discovered by binary inspection:
 *   - req.args[0] is a 256-byte slot followed immediately by args[1] ("1"), so every raw Binder
 *     command is strictly capped <= 240 UTF-8 bytes.
 *   - pservice reads only one fgets(1024) line from popen() before calling pclose() (SIGPIPE on
 *     multi-line stdout), so multi-line scripts redirect into an app-owned output file and emit
 *     a single "__RC__=<code>" line at the end.
 */
public final class PServerExecutor {

    public static final int MAX_PSERVER_CMD_BYTES = 240;

    private static final String[] SU_CANDIDATES = new String[] {
            "/system/bin/su",
            "/sbin/su",
            "/su/bin/su",
            "/debug_ramdisk/su",
            "/data/adb/magisk/su",
            "/data/adb/ksu/bin/su",
            "/data/adb/ap/bin/su",
            "/system/xbin/su"
    };

    public enum Backend {
        NONE,
        PSERVER,
        SU
    }

    public static final class ExecResult {
        public final boolean ok;
        public final int exitCode;
        public final String output;

        public ExecResult(boolean ok, int exitCode, String output) {
            this.ok = ok;
            this.exitCode = exitCode;
            this.output = output != null ? output : "";
        }
    }

    private static final Object SCRIPT_LOCK = new Object();
    private static volatile Backend cachedBackend = Backend.NONE;
    private static volatile IBinder cachedPServer = null;
    private static volatile String cachedSuPath = null;
    private static volatile boolean lastBlockedBySelinux = false;

    private PServerExecutor() {}

    public static synchronized Backend resolveBackend() {
        if (cachedBackend == Backend.PSERVER && cachedPServer != null && cachedPServer.isBinderAlive()) {
            return Backend.PSERVER;
        }
        if (cachedBackend == Backend.SU && cachedSuPath != null) {
            return Backend.SU;
        }

        lastBlockedBySelinux = false;

        // 1. Prefer native Odin 3 PServerBinder (zero-root, ultra-low latency ~3 ms)
        IBinder binder = getPServerBinder();
        if (binder != null) {
            ExecResult probe = runPServerRaw(binder, "id");
            if (probe.ok && probe.output.contains("uid=0")) {
                cachedPServer = binder;
                cachedBackend = Backend.PSERVER;
                return Backend.PSERVER;
            }
            // PServerBinder exists on Odin 3, so failure typically means Force SeLinux is ON
            lastBlockedBySelinux = true;
        }

        // 2. Fallback to standard su if installed & working
        for (String suPath : SU_CANDIDATES) {
            File f = new File(suPath);
            if (f.exists() && f.canExecute()) {
                ExecResult r = runSuRaw(suPath, "id", 2500);
                if (r.ok && r.output.contains("uid=0")) {
                    cachedSuPath = suPath;
                    cachedBackend = Backend.SU;
                    lastBlockedBySelinux = false;
                    return Backend.SU;
                }
            }
        }

        cachedBackend = Backend.NONE;
        return Backend.NONE;
    }

    public static synchronized void clearCache() {
        cachedBackend = Backend.NONE;
        cachedPServer = null;
        cachedSuPath = null;
    }

    public static String getBackendLabel() {
        if (cachedBackend == Backend.PSERVER) return "PServer";
        if (cachedBackend == Backend.SU) return "su";
        return "None";
    }

    public static boolean isBlockedBySelinux() {
        return cachedBackend == Backend.NONE && lastBlockedBySelinux;
    }

    private static IBinder getPServerBinder() {
        try {
            Class<?> sm = Class.forName("android.os.ServiceManager");
            Method getService = sm.getDeclaredMethod("getService", String.class);
            Object obj = getService.invoke(null, "PServerBinder");
            if (obj instanceof IBinder) {
                return (IBinder) obj;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static ExecResult runPServerRaw(IBinder binder, String cmd) {
        if (binder == null || cmd == null) {
            return new ExecResult(false, 127, "PServerBinder unavailable");
        }
        byte[] utf8 = cmd.getBytes(StandardCharsets.UTF_8);
        if (utf8.length > MAX_PSERVER_CMD_BYTES) {
            return new ExecResult(false, 2,
                    "Command exceeds pservice 240-byte safe limit (" + utf8.length + " B)");
        }
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeStringArray(new String[] { cmd, "1" });
            boolean ok = binder.transact(0, data, reply, 0);
            if (!ok) {
                return new ExecResult(false, 1, "PServerBinder transact returned false");
            }
            byte[] raw = reply.createByteArray();
            String out = raw != null ? new String(raw, StandardCharsets.UTF_8).trim() : "";
            return new ExecResult(true, 0, out);
        } catch (Throwable t) {
            String msg = String.valueOf(t.getMessage());
            if (msg.contains("SecurityException") || msg.contains("Permission") || msg.contains("denied")) {
                lastBlockedBySelinux = true;
            }
            return new ExecResult(false, 1, msg);
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    /**
     * Ultra-fast single-line command execution (<= 240 UTF-8 bytes) for live 1015/1022 updates.
     */
    public static ExecResult execShort(String cmd, long timeoutMs) {
        Backend b = resolveBackend();
        if (b == Backend.PSERVER) {
            ExecResult r = runPServerRaw(cachedPServer, cmd);
            if (!r.ok && (cachedPServer == null || !cachedPServer.isBinderAlive())) {
                clearCache();
                if (resolveBackend() == Backend.PSERVER) {
                    r = runPServerRaw(cachedPServer, cmd);
                }
            }
            return r;
        }
        if (b == Backend.SU) {
            return runSuRaw(cachedSuPath, cmd, timeoutMs);
        }
        return new ExecResult(false, 127,
                lastBlockedBySelinux ? "Blocked by Force SeLinux" : "PServer / su unavailable");
    }

    /**
     * Runs an arbitrary multi-line shell script safely via PServerBinder (or su) without hitting
     * pservice's 256-byte buffer limit or single-line fgets()/SIGPIPE truncation.
     */
    public static ExecResult execScript(Context ctx, String scriptBody, long timeoutMs) {
        Backend b = resolveBackend();
        if (b == Backend.SU) {
            return runSuRaw(cachedSuPath, scriptBody, timeoutMs);
        }
        if (b != Backend.PSERVER) {
            return new ExecResult(false, 127,
                    lastBlockedBySelinux ? "Blocked by Force SeLinux" : "PServer / su unavailable");
        }

        synchronized (SCRIPT_LOCK) {
            try {
                File dir = ctx.createDeviceProtectedStorageContext().getFilesDir();
                if (!dir.exists()) {
                    dir.mkdirs();
                }
                // Ensure pservice (uid=0) can traverse and read the script, while app retains ownership of outFile
                File scriptFile = new File(dir, "o3_cmd.sh");
                File outFile = new File(dir, "o3_out.txt");

                // Pre-create empty app-owned output file so `> outFile` truncates in place without changing owner
                try (FileOutputStream fos = new FileOutputStream(outFile, false)) {
                    fos.write(new byte[0]);
                }
                outFile.setReadable(true, false);
                outFile.setWritable(true, false);

                String outPath = outFile.getAbsolutePath();
                String wrapped = "#!/system/bin/sh\n"
                        + "trap '' PIPE\n"
                        + "(\n"
                        + scriptBody + "\n"
                        + ") > " + shellQuote(outPath) + " 2>&1\n"
                        + "rc=$?\n"
                        + "echo \"__RC__=$rc\"\n";
                try (FileOutputStream fos = new FileOutputStream(scriptFile, false)) {
                    fos.write(wrapped.getBytes(StandardCharsets.UTF_8));
                }
                scriptFile.setReadable(true, false);

                String shortCmd = "sh " + shellQuote(scriptFile.getAbsolutePath());
                ExecResult raw = runPServerRaw(cachedPServer, shortCmd);
                if (!raw.ok) {
                    return raw;
                }

                int rc = 0;
                if (raw.output.contains("__RC__=")) {
                    int idx = raw.output.indexOf("__RC__=");
                    String tail = raw.output.substring(idx + 7).trim();
                    int sp = tail.indexOf('\n');
                    if (sp >= 0) tail = tail.substring(0, sp).trim();
                    try {
                        rc = Integer.parseInt(tail);
                    } catch (NumberFormatException ignored) {}
                }

                String fullOut = readFileUtf8(outFile).trim();
                return new ExecResult(rc == 0, rc, fullOut);
            } catch (Throwable t) {
                return new ExecResult(false, 1, String.valueOf(t.getMessage()));
            }
        }
    }

    public static String shellQuote(String s) {
        return "'" + s.replace("'", "'\\''") + "'";
    }

    private static String readFileUtf8(File f) {
        try (FileInputStream fis = new FileInputStream(f);
             ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = fis.read(buf)) != -1) {
                bos.write(buf, 0, n);
            }
            return bos.toString(StandardCharsets.UTF_8.name());
        } catch (Throwable t) {
            return "";
        }
    }

    private static ExecResult runSuRaw(String binary, String cmd, long timeoutMs) {
        Process proc = null;
        try {
            ProcessBuilder pb = new ProcessBuilder(binary, "-c", cmd);
            pb.redirectErrorStream(true);
            proc = pb.start();
            try {
                proc.getOutputStream().close();
            } catch (Throwable ignored) {}

            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            InputStream in = proc.getInputStream();
            Thread reader = new Thread(() -> {
                byte[] chunk = new byte[2048];
                int n;
                try {
                    while ((n = in.read(chunk)) != -1) {
                        buf.write(chunk, 0, n);
                    }
                } catch (Throwable ignored) {}
            });
            reader.start();

            boolean finished = proc.waitFor(timeoutMs, TimeUnit.MILLISECONDS);
            if (!finished) {
                proc.destroyForcibly();
                reader.join(300);
                return new ExecResult(false, 124, "Command timed out");
            }
            reader.join(500);
            int code = proc.exitValue();
            String out = buf.toString(StandardCharsets.UTF_8.name()).trim();
            return new ExecResult(code == 0, code, out);
        } catch (Throwable t) {
            if (proc != null) {
                proc.destroyForcibly();
            }
            return new ExecResult(false, 1, String.valueOf(t.getMessage()));
        }
    }
}
