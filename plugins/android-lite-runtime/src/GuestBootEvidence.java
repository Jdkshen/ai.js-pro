// SPDX-License-Identifier: GPL-3.0-only
package com.jdkshen.aijspro.lite;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.util.regex.Pattern;

/** Evidence about the guest system, independent of the host's UI, network and storage. */
final class GuestBootEvidence {
    private GuestBootEvidence() {}

    // Appended to the existing, time-bounded guest probe. A successful boot property or
    // a registered Binder alone does not establish that the framework responds.
    private static final String MARKER = "LITE_FRAMEWORK=";
    static final String SERVICE_PROBE =
            "; if [ \"$(getprop sys.boot_completed)\" = 1 ] && [ \"$(getprop init.svc.zygote)\" = running ]"
            + " && am=$(cmd activity get-config 2>/dev/null) && [ \"${am#config: }\" != \"$am\" ]"
            + " && wm=$(cmd window size 2>/dev/null) && [ \"${wm#Physical size: }\" != \"$wm\" ]"
            + " && pm=$(cmd package path android 2>/dev/null) && [ \"${pm#package:}\" != \"$pm\" ]"
            + "; then echo " + MARKER + "1; else echo " + MARKER + "0; fi";

    static Boolean services(String output) {
        if (output == null || !output.startsWith("exit=0\n")) return null;
        Boolean result = null;
        for (String line : output.split("\n")) {
            if (!line.startsWith(MARKER)) continue;
            if (result != null) return null;
            if (line.equals(MARKER + "1")) result = true;
            else if (line.equals(MARKER + "0")) result = false;
            else return null;
        }
        return result;
    }

    // READY covers framework and frame availability only. It is not a claim about
    // host focus, touch delivery, or the result of any particular UI action.
    static String health(String state, boolean boot, Boolean services, boolean frame) {
        if ("STARTING".equals(state)) return "BOOTING";
        if ("FAILED".equals(state)) return "ERROR";
        if (!"RUNNING".equals(state)) return state;
        if (!boot) return "RUNNING";
        if (!frame || Boolean.FALSE.equals(services)) return "DEGRADED";
        return services == null ? "RUNNING" : "READY";
    }

    private static final String SOCKET = "Could not open uevent socket";
    private static final String[] MARKERS = { SOCKET, "critical process '", "InitFatalReboot:",
            "Got shutdown_command", "Reboot ending, jumping to kernel" };
    // Read only on failure or explicit diagnostics. Early init logs can exceed 256 KiB.
    static final int HEAD_LIMIT = 1024 * 1024;
    private static final int TAIL = 4096;
    private static final Pattern SECRET = Pattern.compile(
            "(?i)\\b(?:authorization|cookie|(?:access[_-]?)?token|password|passwd|api[_-]?key|secret)"
            + "[\"']?\\s*[:=][^\\r\\n]*");

    static int firstFatal(String text) {
        int first = -1;
        for (String marker : MARKERS) {
            int at = text.indexOf(marker);
            if (at >= 0 && (first < 0 || at < first)) first = at;
        }
        return first;
    }

    static boolean preparationFailure(Throwable error) {
        String message = error.getMessage();
        return message != null && (message.startsWith("Preparing the rootfs failed")
                || message.startsWith("Probe guest uevent socket")
                || message.startsWith("Guest uevent socket")
                || message.startsWith("UEVENT_"));
    }

    // prepare_rootfs truncates kmsg before starting init, even for a cached
    // rootfs. Errors during preparation can still leave an old kmsg on disk.
    static boolean initAttempted(Throwable error) {
        String message = error.getMessage();
        return message != null && (message.startsWith("Android stopped (init exited with ")
                || message.startsWith("Android did not finish booting in "));
    }

    static String firstError(File instance, Throwable error) {
        if (!initAttempted(error)) return "";
        try {
            File path = new File(instance.getCanonicalFile(), "rootless/rootfs/dev/kmsg");
            if (!path.equals(path.getCanonicalFile())
                    || !Files.isRegularFile(path.toPath(), LinkOption.NOFOLLOW_LINKS)) return "";
            try (RandomAccessFile input = new RandomAccessFile(path, "r")) {
                String text = read(input, 0, HEAD_LIMIT);
                int at = firstFatal(text);
                if (at < 0) return "";
                int end = text.indexOf('\n', at);
                return redact(text.substring(at, Math.min(at + 190, end < 0 ? text.length() : end)));
            }
        } catch (IOException | SecurityException ignored) {
            return "";
        }
    }

    static String failure(String fatal, Throwable error) {
        String detail = redact(error.toString());
        if (preparationFailure(error) || fatal == null || fatal.isEmpty()) return detail;
        String prefix = fatal.startsWith(SOCKET) || fatal.contains("'ueventd'")
                ? "客体设备服务 ueventd 启动失败 · " : "";
        return prefix + fatal + " · " + detail;
    }

    private static String read(RandomAccessFile input, long offset, int max) throws IOException {
        byte[] bytes = new byte[(int)Math.min(max, Math.max(0, input.length() - offset))];
        input.seek(offset);
        input.readFully(bytes);
        return normalize(new String(bytes, StandardCharsets.UTF_8));
    }

    private static String normalize(String text) {
        // The rootless guest may separate /dev/kmsg records with NUL bytes.
        return text.replace('\0', '\n').replace('\r', '\n');
    }

    static String redact(String text) {
        return SECRET.matcher(text).replaceAll("[redacted]");
    }

    static String excerpt(RandomAccessFile input, String head) throws IOException {
        String text = normalize(head);
        long length = input.length();
        int at = firstFatal(text);
        int end = at < 0 ? text.length() : Math.min(text.length(), at + 512);
        int start = Math.max(0, end - 18000);
        StringBuilder out = new StringBuilder();
        if (start > 0) out.append("[前文已截断]\n");
        out.append(redact(text.substring(start, end)));
        if (length > HEAD_LIMIT || end < text.length()) {
            if (length > HEAD_LIMIT || text.length() - end > TAIL) out.append("\n[中间已截断]\n");
            out.append(length > HEAD_LIMIT ? redact(read(input, length - TAIL, TAIL))
                    : redact(text.substring(Math.max(end, text.length() - TAIL))));
        }
        return out.toString();
    }
}
