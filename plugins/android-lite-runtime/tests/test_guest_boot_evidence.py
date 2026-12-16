# SPDX-License-Identifier: GPL-3.0-only
"""Guest boot evidence regression; only fixtures and mocked guest shell commands."""
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

CHECKS = r"""
package com.jdkshen.aijspro.lite;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

public final class EvidenceTest {
    private static void check(boolean ok, String reason) {
        if (!ok) throw new AssertionError(reason);
    }

    public static void main(String[] args) throws Exception {
        File instance = new File("instance");
        Path kmsg = instance.toPath().resolve("rootless/rootfs/dev/kmsg");
        Files.createDirectories(kmsg.getParent());
        String first = "Could not open uevent socket";
        String start = "<2>ueventd: " + first + "\0<6>init: Service 'ueventd' received signal 6\n"
                + "<2>init: critical process 'ueventd' exited 4 times before boot completed\n"
                + "<3>init: InitFatalReboot: signal 6\n";
        IOException exit = new IOException("Android stopped (init exited with 139)");
        check(GuestBootEvidence.firstError(instance, exit).isEmpty(), "no logs");
        try (RandomAccessFile f = new RandomAccessFile(kmsg.toFile(), "rw")) {
            f.write(start.getBytes(StandardCharsets.UTF_8));
            f.setLength(GuestBootEvidence.HEAD_LIMIT + 10000L);
            f.seek(f.length());
            f.writeBytes("token=private_value\nend marker\n");
            check(GuestBootEvidence.firstFatal(start) == start.indexOf(first), "first cause");
            String fatal = GuestBootEvidence.firstError(instance, exit);
            check(fatal.equals(first), "NUL-delimited fatal line");
            String message = GuestBootEvidence.failure(fatal, exit);
            check(message.contains("ueventd") && message.contains(first) && message.contains("139"),
                    "first cause and exit status");
            String shown = GuestBootEvidence.excerpt(f, start);
            check(shown.contains(first) && shown.contains("end marker") && !shown.contains("private_value")
                    && shown.indexOf('\0') < 0 && shown.length() < 24000, "bounded head and tail");
        }

        try (RandomAccessFile f = new RandomAccessFile(kmsg.toFile(), "rw")) {
            f.setLength(0);
            f.seek(350000);
            f.writeBytes(start);
            check(GuestBootEvidence.firstError(instance, exit).equals(first), "large init log");
        }
        IOException preparation = new IOException("Preparing the rootfs failed: UEVENT_BIND errno=1");
        check(GuestBootEvidence.preparationFailure(preparation), "native preparation failure");
        check(GuestBootEvidence.firstError(instance, preparation).isEmpty(), "old kmsg not this boot");
        check(GuestBootEvidence.firstError(instance, new IOException("lost helper")).isEmpty(), "missing epoch");
        for (String detail : new String[]{null, "", "139", "prepare exited with 139"}) {
            check(GuestBootEvidence.firstError(instance, new IOException(detail)).isEmpty(),
                    "unattributed failure cannot borrow an old init log");
        }
        String message = GuestBootEvidence.failure(first, preparation);
        check(message.contains("UEVENT_BIND") && message.contains("errno=1") && !message.contains(first),
                "preparation reason must win");
        Files.write(kmsg, "ordinary boot messages\n".getBytes(StandardCharsets.UTF_8));
        check(GuestBootEvidence.firstError(instance, exit).isEmpty(), "139 alone is not a buffer failure");
        check(GuestBootEvidence.failure("", exit).contains("139"), "exit preserved");
        check(GuestBootEvidence.firstFatal("ordinary boot") == -1, "clean boot");
        check(GuestBootEvidence.firstFatal("critical process 'zygote' crashed\n" + start) == 0,
                "chronology over pattern priority");
        check(GuestBootEvidence.services("exit=0\nLITE_FRAMEWORK=1\n") == Boolean.TRUE, "services");
        check(GuestBootEvidence.services("exit=0\nLITE_FRAMEWORK=0\n") == Boolean.FALSE, "failure");
        for (String bad : new String[]{null, "exit=0\nboot=1", "exit=1\nLITE_FRAMEWORK=1\n",
                "exit=0\nLITE_FRAMEWORK=1\nLITE_FRAMEWORK=0\n", "exit=0\nLITE_FRAMEWORK=unknown"})
            check(GuestBootEvidence.services(bad) == null, "incomplete or ambiguous probe");
        check("BOOTING".equals(GuestBootEvidence.health("STARTING", true, true, true)), "launching");
        check("RUNNING".equals(GuestBootEvidence.health("RUNNING", true, null, true)), "probe pending");
        check("DEGRADED".equals(GuestBootEvidence.health("RUNNING", true, false, true)), "lost services");
        check("DEGRADED".equals(GuestBootEvidence.health("RUNNING", true, true, false)), "no frame");
        check("READY".equals(GuestBootEvidence.health("RUNNING", true, true, true)), "ready");
        check("PAUSED".equals(GuestBootEvidence.health("PAUSED", true, true, false)), "paused");
        check("ERROR".equals(GuestBootEvidence.health("FAILED", false, null, false)), "failed");
        check("STOPPED".equals(GuestBootEvidence.health("STOPPED", false, null, false)), "closed");
        check(!GuestBootEvidence.SERVICE_PROBE.matches("(?s).*[\\r\\n\\t\\\\].*"), "helper protocol");
        System.out.print(GuestBootEvidence.SERVICE_PROBE);
    }
}
"""

# Accept the exact service request(s) used on the Android 13 guest. No device calls.
SHELL_FIXTURE = """
getprop() {
    case "$1" in
        sys.boot_completed) if [ "$failed" = boot ]; then echo 0; else echo 1; fi ;;
        init.svc.zygote) if [ "$failed" = zygote ]; then echo restarting; else echo running; fi ;;
        *) return 1 ;;
    esac
}
cmd() {
    if [ "$failed" = "$1" ]; then echo "Can't find service"; return 1; fi
    if [ "$failed" = empty ]; then return 0; fi
    case "$*" in
        'activity get-config') echo 'config: b+zh+Hans+CN,en-rUS' ;;
        'window size') echo 'Physical size: 584x1280' ;;
        'package path android') echo 'package:/system/framework/framework-res.apk' ;;
        *) return 1 ;;
    esac
}
echo begin"""


class BootEvidenceTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        source = Path(__file__).resolve().parents[1] / "src" / "GuestBootEvidence.java"
        with tempfile.TemporaryDirectory() as folder:
            (Path(folder) / "EvidenceTest.java").write_text(CHECKS, encoding="utf8")
            subprocess.run(["javac", "-encoding", "UTF-8", "-proc:none", "-d", ".",
                            str(source), "EvidenceTest.java"], cwd=folder, check=True)
            cls.probe = subprocess.check_output(["java", "-cp", ".", "com.jdkshen.aijspro.lite.EvidenceTest"],
                                                cwd=folder, text=True)

    def test_evidence_and_helper_protocol(self):
        self.assertTrue(self.probe.startswith("; "))

    @unittest.skipUnless(shutil.which("sh"), "POSIX shell required for guest probe fixture")
    def test_guest_framework_probe(self):
        for failed in ("none", "boot", "zygote", "activity", "window", "package", "empty"):
            with self.subTest(failed=failed):
                cmd = "failed=" + failed + "\n" + SHELL_FIXTURE + self.probe
                result = subprocess.check_output(["sh", "-c", cmd], text=True, timeout=5)
                self.assertEqual("begin\nLITE_FRAMEWORK=" + ("1" if failed == "none" else "0") + "\n", result)


if __name__ == "__main__":
    unittest.main()
