import importlib.util
import io
import json
import tempfile
import unittest
from contextlib import redirect_stdout
from pathlib import Path

try:
    from PIL import Image
except ImportError:
    Image = None

spec = importlib.util.spec_from_file_location(
    "analyze_android_vm", Path(__file__).parents[1] / "analyze-android-vm.py")
vm = importlib.util.module_from_spec(spec)
spec.loader.exec_module(vm)


class AndroidVmLogTest(unittest.TestCase):
    def test_server_fatal_precedes_secondary_systemui_death(self):
        self.logcat.write_text(
            "832 1894 E WebViewZygote: Error connecting to webview zygote\n"
            "832 1894 E AndroidRuntime: *** FATAL EXCEPTION IN SYSTEM PROCESS: AsyncTask #1\n"
            "832 1894 I am_crash: [832,0,system_server,-1,PRIVATE_STRING]\n"
            "1856 1856 E AndroidRuntime: Process: com.android.systemui, PID: 1856\n"
            "1856 1856 E AndroidRuntime: DeadSystemException: PRIVATE_STRING\n", encoding="utf8")
        result = self.report("--fail-on-crash", status=1)
        self.assertTrue(result["systemServerCrashDetected"])
        self.assertEqual(1, result["logcat"]["firstWebViewZygoteConnectErrorLine"])
        self.assertEqual(2, result["logcat"]["firstSystemServerCrashLine"])
        self.assertEqual(1, result["logcat"]["systemUiCrashes"])
        self.assertEqual(4, result["logcat"]["firstSystemUiRuntimeCrashLine"])

    def test_isolated_server_failure_in_either_buffer_fails_the_run(self):
        for record in ("I am_crash: [0,42,system_server,0]",
                       "E/AndroidRuntime(42): *** FATAL EXCEPTION IN SYSTEM PROCESS: main"):
            with self.subTest(record=record):
                self.console.write_text(record, encoding="utf8")
                report = self.report("--console", self.console, "--fail-on-crash", status=1)
                self.assertTrue(report["systemServerCrashDetected"])
                self.assertFalse(report["systemUiCrashDetected"])
                self.assertFalse(report["systemServerWatchdogDetected"])

    def test_webview_diagnostic_alone_is_not_a_server_failure(self):
        self.logcat.write_text(
            "E WebViewZygote: Error connecting to webview zygote\n"
            "I am_crash: [1,0,system_server.test,0]\n"
            "E AndroidRuntime: FATAL EXCEPTION: main\n", encoding="utf8")
        report = self.report("--fail-on-crash")
        self.assertFalse(report["systemServerCrashDetected"])
        self.assertEqual(1, report["logcat"]["firstWebViewZygoteConnectErrorLine"])

    def test_anr_does_not_count_as_a_crash(self):
        self.logcat.write_text(
            "E ActivityManager: ANR in com.android.systemui.test\n"
            "I am_anr  : [0,1879,com.android.systemui,818462221,failed to complete startup]\n"
            "E ActivityManager: ANR in com.android.systemui\n", encoding="utf8")
        report = self.report("--fail-on-crash", status=1)
        self.assertFalse(report["systemUiCrashDetected"])
        self.assertTrue(report["systemUiAnrDetected"])
        self.assertEqual(2, report["logcat"]["firstSystemUiAnrLine"])

    def test_watchdog_restart_is_not_a_successful_desktop_or_system_ui_crash(self):
        self.logcat.write_text(
            "I DropBoxManagerService: add tag=system_server_watchdog\n"
            "W Watchdog: *** WATCHDOG KILLING SYSTEM PROCESS: blocked\n"
            "I wm_boot_animation_done: 456789\n", encoding="utf8")
        report = self.report("--fail-on-crash", status=1)
        self.assertFalse(report["systemUiCrashDetected"])
        self.assertTrue(report["systemServerWatchdogDetected"])
        self.assertEqual(1, report["logcat"]["systemServerWatchdogKills"])
        self.assertEqual(2, report["logcat"]["firstSystemServerWatchdogLine"])
        self.assertEqual(3, report["logcat"]["firstBootAnimationDoneLine"])
        self.assertIsNone(report["desktopReady"])

    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name)
        self.logcat = self.root / "logcat.log"
        self.logcat.touch()
        self.console = self.root / "console.log"
        self.png = self.root / "screen.png"

    def report(self, *args, status=0):
        output = io.StringIO()
        with redirect_stdout(output):
            code = vm.main(["--logcat", str(self.logcat), *map(str, args)])
        self.assertEqual(code, status)
        self.assertNotIn(str(self.root), output.getvalue())
        self.assertNotIn("PRIVATE_STRING", output.getvalue())
        return json.loads(output.getvalue())

    def test_scans_whole_file_with_interleaved_records_and_invalid_utf8(self):
        with self.logcat.open("wb") as f:
            f.write(b"BOOT_COMPLETED PRIVATE_STRING \xff\n")
            f.write(b"unrelated line\n" * 30000)
            f.write(b"1 2 W ActivityTaskManager: unsupported windowingMode=5\n")
            f.write(b"124 125 E AndroidRuntime: FATAL EXCEPTION: main\n")
            f.write(b"124 125 E AndroidRuntime: Process: com.android.systemui, PID: 124\n")
            f.write(b"124 125 E AndroidRuntime: error: unsupported windowingMode=5\n")
            f.write(b"124 125 E AndroidRuntime: caused by unsupported windowingMode=5\n")
            f.write(b"1 2 I am_crash: [124,0,com.android.systemui,0,PRIVATE_STRING]\n")
            f.write(b"tail\n" * 20000)
        result = self.report("--fail-on-crash", status=1)
        self.assertIsNone(result["desktopReady"])
        self.assertTrue(result["systemUiCrashDetected"])
        log = result["logcat"]
        self.assertEqual(log["lines"], 50007)
        self.assertEqual(log["firstSystemUiRuntimeCrashLine"], 30004)
        self.assertEqual(log["systemUiCrashes"], 1)
        self.assertEqual(log["unsupportedWindowingMode5Lines"], 3)
        self.assertEqual(log["systemUiRuntimeCrashesWithMode5"], 1)

    def test_dedup_across_buffers_handles_pid_order_and_missing_records(self):
        self.logcat.write_text(
            "I am_crash: [0,71,com.android.systemui,0]\n"
            "E/AndroidRuntime(71): Process: com.android.systemui, PID: 71\n"
            "E/AndroidRuntime(71): unsupported windowingMode = 5\n"
            "I am_crash: [72,0,com.android.systemui,0]\n"
            "E AndroidRuntime: Process: com.android.systemui, PID: 73\n"
            "E AndroidRuntime: Process: com.android.systemui, PID: 73\n",
            encoding="utf-8")
        log = self.report()["logcat"]
        self.assertEqual(log["systemUiCrashes"], 4)
        self.assertEqual(log["systemUiRuntimeRecords"], 3)
        self.assertEqual(log["systemUiAmCrashRecords"], 2)
        self.assertEqual(log["systemUiRuntimeCrashesWithMode5"], 1)

    def test_never_attributes_other_process_or_nonfatal_warning_to_systemui(self):
        self.logcat.write_text(
            "E AndroidRuntime: Process: com.android.systemui:worker, PID: 45\n"
            "I am_crash: [0,10,com.android.systemui.fake,0]\n"
            "W ActivityManager: com.android.systemui has crashed too many times\n"
            "E AndroidRuntime: Process: com.android.systemui, PID: 11\n"
            "12 13 E AndroidRuntime: unsupported windowingMode=5\n"
            "11 12 E AndroidRuntime: unsupported windowingMode=50\n"
            "W ActivityTaskManager: unsupported windowingMode=5\n",
            encoding="utf-8")
        log = self.report()["logcat"]
        self.assertEqual(log["systemUiCrashes"], 1)
        self.assertEqual(log["systemUiRuntimeCrashesWithMode5"], 0)
        self.assertEqual(log["unsupportedWindowingMode5Lines"], 2)

    def test_boot_property_and_broadcast_do_not_prove_readiness(self):
        self.logcat.write_text(
            "LOCKED_BOOT_COMPLETED\nsys.boot_completed=0\n"
            "Sending android.intent.action.BOOT_COMPLETED\n", encoding="utf-8")
        self.console.write_text(
            "init: processing action (sys.boot_completed=1) PRIVATE_STRING\n",
            encoding="utf-8")
        result = self.report("--console", self.console, "--fail-on-crash")
        self.assertIsNone(result["desktopReady"])
        self.assertFalse(result["systemUiCrashDetected"])
        self.assertEqual(result["logcat"]["firstBootCompletedBroadcastLine"], 3)
        self.assertIsNone(result["logcat"]["firstBootCompletedPropertyMentionLine"])
        self.assertIsNone(result["console"]["firstBootCompletedBroadcastLine"])
        self.assertEqual(result["console"]["firstBootCompletedPropertyMentionLine"], 1)

    def test_empty_log_and_missing_input(self):
        self.assertEqual(self.report()["logcat"]["lines"], 0)
        self.assertIn("error", self.report("--console", self.console, status=2))

    def test_first_boot_uses_event_ms_across_guest_clock_changes(self):
        self.logcat.write_text(
            "01-01 00:05:43.938   490   490 I boot_progress_start: 343937\n"
            "I/boot_progress_preload_start( 490): 445939\n"
            "I Zygote  : ...preloaded 18595 classes in 211831ms.\n"
            "I boot_progress_preload_end: 720179\n"
            "I boot_progress_pms_system_scan_start: 983622\n"
            "I boot_progress_pms_data_scan_start: 1607753\n"
            "I boot_progress_pms_scan_end: 1612718\n"
            "11-29 07:59:00.123  849  849 I boot_progress_ams_ready: 2270393\n",
            encoding="utf8")
        result = self.report("--fail-on-crash")
        boot = result["logcat"]["firstBoot"]
        self.assertEqual(343937, boot["eventsMs"]["boot_progress_start"])
        self.assertEqual(2270393, boot["eventsMs"]["boot_progress_ams_ready"])
        self.assertEqual(274240, boot["preloadMs"])
        self.assertEqual(18595, boot["preloadedClasses"])
        self.assertEqual(211831, boot["classPreloadMs"])
        self.assertEqual(624131, boot["systemScanMs"])
        self.assertEqual(4965, boot["dataScanToEndMs"])
        self.assertEqual(629096, boot["pmsScanMs"])
        self.assertIsNone(result["desktopReady"])

    def test_missing_boot_events_are_not_inferred_or_joined_across_buffers(self):
        self.logcat.write_text(
            "boot_progress_PRIVATE_STRING: 57293\n"
            "I/Zygote(22): ...preloaded 15 classes in 32ms.\n"
            "boot_progress_preload_end: 900\n"
            "boot_progress_pms_system_scan_start: 1000\n"
            "boot_progress_pms_data_scan_start: 1100junk\n"
            "boot_progress_pms_scan_end: 1200\n", encoding="utf8")
        self.console.write_text("boot_progress_pms_data_scan_start: 1100\n", encoding="utf8")
        result = self.report("--console", self.console)
        first = result["logcat"]["firstBoot"]
        self.assertEqual(15, first["preloadedClasses"])
        self.assertIsNone(first["preloadMs"])
        self.assertIsNone(first["systemScanMs"])
        self.assertIsNone(first["dataScanToEndMs"])
        self.assertEqual(200, first["pmsScanMs"])
        self.assertIsNone(result["console"]["firstBoot"]["systemScanMs"])

    def test_restart_cannot_complete_first_boot_or_hide_later_failures(self):
        for boundary in ("boot_progress_start: 300", "boot_progress_preload_start: 300",
                         "boot_progress_pms_data_scan_start: 12",
                         "WATCHDOG KILLING SYSTEM PROCESS: timeout",
                         "I am_crash: [0,42,system_server,0]"):
            with self.subTest(boundary=boundary):
                self.logcat.write_text(
                    "boot_progress_pms_system_scan_start: 200\n"
                    + boundary + "\n"
                    "boot_progress_pms_data_scan_start: 400\n"
                    "boot_progress_pms_scan_end: 450\n"
                    "E AndroidRuntime: *** FATAL EXCEPTION IN SYSTEM PROCESS: main\n",
                    encoding="utf8")
                result = self.report("--fail-on-crash", status=1)
                self.assertTrue(result["systemServerCrashDetected"])
                first = result["logcat"]["firstBoot"]
                self.assertEqual({"boot_progress_pms_system_scan_start": 200}, first["eventsMs"])
                self.assertIsNone(first["pmsScanMs"])

    @unittest.skipUnless(Image, "PNG check requires Pillow")
    def test_single_low_value_pixel_does_not_round_down_to_black(self):
        image = Image.new("RGB", (1280, 800))
        image.putpixel((1279, 799), (0, 1, 0))
        image.save(self.png)
        result = self.report("--png", self.png)
        self.assertIsNone(result["desktopReady"])
        shot = result["screenshot"]
        self.assertFalse(shot["allBlack"])
        self.assertEqual(shot["nonBlackPixels"], 1)
        self.assertEqual(shot["nonBlackBounds"], [1279, 799, 1280, 800])

    @unittest.skipUnless(Image, "PNG check requires Pillow")
    def test_black_frame_ignores_fully_transparent_rgb(self):
        image = Image.new("RGBA", (8, 8), (0, 0, 0, 255))
        image.putpixel((4, 5), (255, 255, 255, 0))
        image.save(self.png)
        shot = self.report("--png", self.png)["screenshot"]
        self.assertTrue(shot["allBlack"])
        self.assertEqual(shot["nonBlackPixels"], 0)
        self.assertIsNone(shot["nonBlackBounds"])


if __name__ == "__main__":
    unittest.main()
