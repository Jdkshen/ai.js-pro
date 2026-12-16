#!/usr/bin/env python3
"""Summarize full Android VM captures without printing log text or device identifiers.

Use --fail-on-crash for regression jobs. A clean scan cannot establish that the
launcher is interactive. Pillow is only required for the optional --png check.
"""

import argparse
import json
import re
from collections import Counter
from pathlib import Path


BOOT_BROADCAST = re.compile(r"\b(?:android\.intent\.action\.)?BOOT_COMPLETED\b")
BOOT_PROPERTY = re.compile(r"\bsys\.boot_completed\]?\s*[:=]\s*\[?1\b")
MODE_5 = re.compile(r"\bunsupported\s+windowingMode\s*=\s*5\b", re.I)
SYSTEM_UI_ANR = re.compile(
    r"(?:\bANR in com\.android\.systemui(?:\s|$)|"
    r"\bam_anr\s*:\s*\[\s*\d+\s*,\s*\d+\s*,\s*com\.android\.systemui\s*,)"
)
# threadtime (PID TID E Tag: ...), brief (E/Tag(PID): ...), or plain Tag: ...
RUNTIME = re.compile(
    r"(?:(?P<pid>\d+)\s+\d+\s+[EF]\s+)?\bAndroidRuntime"
    r"(?:\(\s*(?P<brief>\d+)\s*\))?\s*:\s*(?P<message>.*)"
)
PROCESS = re.compile(r"Process:\s*com\.android\.systemui\s*,\s*PID:\s*(\d+)\b")
AM_CRASH = re.compile(
    r"\bam_crash(?:\(\s*\d+\s*\))?\s*:\s*\[\s*(\d+)\s*,\s*(\d+)\s*,"
    r"\s*(com\.android\.systemui|system_server)\s*(?:,|\])"
)
SERVER_FATAL = re.compile(r"^(?:\*\*\*\s*)?FATAL EXCEPTION IN SYSTEM PROCESS(?:\s*:|$)")
WEBVIEW_CONNECT_ERROR = re.compile(
    r"\bWebViewZygote(?:\(\s*\d+\s*\))?\s*:\s*Error connecting to webview zygote\b"
)
BOOT_STAGES = (
    "start", "preload_start", "preload_end", "system_run", "pms_start",
    "pms_system_scan_start", "pms_data_scan_start", "pms_scan_end",
    "pms_ready", "ams_ready", "enable_screen",
)
BOOT_EVENT = re.compile(
    r"\bboot_progress_(" + "|".join(BOOT_STAGES) + r")(?:\(\s*\d+\s*\))?\s*:\s*([0-9]{1,19})\s*$"
)
CLASS_PRELOAD = re.compile(
    r"\bZygote(?:64|32)?(?:\(\s*\d+\s*\))?\s*:\s*(?:\.\.\.)?"
    r"preloaded ([0-9]{1,9}) classes in ([0-9]{1,19})\s*ms\.?\s*$"
)


class FirstBoot:
    """Measure one observed boot per buffer. Guest wall time may jump during boot."""

    def __init__(self):
        self.events = {}
        self.last_stage = self.last_ms = -1
        self.classes = self.class_ms = None
        self.closed = False

    def observe(self, line):
        if self.closed:
            return
        if "boot_progress_" in line and (match := BOOT_EVENT.search(line)):
            stage, ms = BOOT_STAGES.index(match[1]), int(match[2])
            # A restarted framework may reuse the kernel's still-increasing clock.
            if stage <= self.last_stage or ms < self.last_ms:
                self.closed = True
                return
            self.events[match[1]] = ms
            self.last_stage, self.last_ms = stage, ms
        elif "preloaded" in line and (match := CLASS_PRELOAD.search(line)):
            if self.classes is None and self.last_stage < BOOT_STAGES.index("preload_end"):
                self.classes, self.class_ms = map(int, match.groups())
                self.last_stage = BOOT_STAGES.index("preload_start")

    def report(self):
        def span(start, end):
            if start in self.events and end in self.events:
                return self.events[end] - self.events[start]
            return None

        return {
            "eventsMs": {"boot_progress_" + k: v for k, v in self.events.items()},
            "preloadMs": span("preload_start", "preload_end"),
            "preloadedClasses": self.classes,
            "classPreloadMs": self.class_ms,
            "systemScanMs": span("pms_system_scan_start", "pms_data_scan_start"),
            # The interval includes post-scan work, not just non-system APK parsing.
            "dataScanToEndMs": span("pms_data_scan_start", "pms_scan_end"),
            "pmsScanMs": span("pms_system_scan_start", "pms_scan_end"),
        }


def count_crashes(runtime: Counter, events: Counter) -> int:
    # Some Android builds log [pid,user,...], others [user,pid,...].
    # Pair each event with at most one runtime record, including PID reuse.
    unmatched = runtime.copy()
    for candidates, count in events.items():
        for pid in candidates:
            pairs = min(unmatched[pid], count)
            unmatched[pid] -= pairs
            count -= pairs
    return sum(events.values()) + sum(unmatched.values())


def scan_log(path: Path) -> dict:
    # One crash can appear in both buffers. Keep independent per-PID counts
    # so a dropped event in one buffer does not hide a different process's crash.
    runtime, events = Counter(), Counter()
    boot = FirstBoot()
    lines = mode_lines = mode_crashes = 0
    watchdog_kills = 0
    first_watchdog = boot_animation_done = None
    first_server_crash = first_webview_error = None
    first_system_ui_anr = None
    first_broadcast = first_property = None
    first_crash = last_crash = None
    # A mode diagnostic in ActivityTaskManager is not a second exception.
    # Only attribute the nearby AndroidRuntime exception to its own process.
    current_pid = None
    process_line = 0
    with path.open("r", encoding="utf-8", errors="replace") as source:
        for lines, line in enumerate(source, 1):
            boot.observe(line)
            if first_system_ui_anr is None and "systemui" in line and SYSTEM_UI_ANR.search(line):
                first_system_ui_anr = lines
            if "WATCHDOG KILLING SYSTEM PROCESS:" in line:
                boot.closed = True
                watchdog_kills += 1
                first_watchdog = first_watchdog or lines
            if boot_animation_done is None and re.search(r"\bwm_boot_animation_done\s*:", line):
                boot_animation_done = lines
            if first_broadcast is None and "BOOT_COMPLETED" in line and BOOT_BROADCAST.search(line):
                first_broadcast = lines
            if first_property is None and "sys.boot_completed" in line and BOOT_PROPERTY.search(line):
                first_property = lines
            mode = "windowingmode" in line.lower() and MODE_5.search(line)
            if mode:
                mode_lines += 1
            # A WebView connection failure may recover. Expose it as evidence
            # separately from a fatal system_server failure in either buffer.
            if first_webview_error is None and "WebViewZygote" in line and WEBVIEW_CONNECT_ERROR.search(line):
                first_webview_error = lines
            if "am_crash" in line:
                event = AM_CRASH.search(line)
                if event:
                    if event[3] == "system_server":
                        boot.closed = True
                        first_server_crash = first_server_crash or lines
                    else:
                        events[event.group(1, 2)] += 1
            if "AndroidRuntime" not in line:
                continue
            record = RUNTIME.search(line)
            if not record:
                continue
            message = record["message"]
            if SERVER_FATAL.match(message):
                boot.closed = True
                current_pid = None
                first_server_crash = first_server_crash or lines
            elif message.startswith(("FATAL EXCEPTION", "Process:")):
                current_pid = None
                process = PROCESS.match(message)
                if process:
                    current_pid = process[1]
                    runtime[current_pid] += 1
                    first_crash = first_crash or lines
                    last_crash = process_line = lines
            elif mode and current_pid and lines - process_line <= 64:
                sender = record["pid"] or record["brief"]
                if sender is None or sender == current_pid:
                    mode_crashes += 1
                    current_pid = None

    return {
        "lines": lines,
        "firstBoot": boot.report(),
        "systemServerWatchdogKills": watchdog_kills,
        "firstSystemServerCrashLine": first_server_crash,
        "firstWebViewZygoteConnectErrorLine": first_webview_error,
        "firstSystemUiAnrLine": first_system_ui_anr,
        "firstSystemServerWatchdogLine": first_watchdog,
        "firstBootAnimationDoneLine": boot_animation_done,
        "firstBootCompletedBroadcastLine": first_broadcast,
        "firstBootCompletedPropertyMentionLine": first_property,
        "systemUiCrashes": count_crashes(runtime, events),
        "systemUiRuntimeRecords": sum(runtime.values()),
        "systemUiAmCrashRecords": sum(events.values()),
        "firstSystemUiRuntimeCrashLine": first_crash,
        "lastSystemUiRuntimeCrashLine": last_crash,
        "unsupportedWindowingMode5Lines": mode_lines,
        "systemUiRuntimeCrashesWithMode5": mode_crashes,
    }


def scan_png(path: Path) -> dict:
    from PIL import Image, ImageChops

    with Image.open(path, formats=["PNG"]) as image:
        # Examine every pixel at native resolution. Any channel > 0 with
        # alpha > 0 counts, including single-pixel details lost by thumbnails.
        red, green, blue, alpha = image.convert("RGBA").split()
        brightest = ImageChops.lighter(ImageChops.lighter(red, green), blue)
        visible = ImageChops.darker(brightest, alpha)
        non_black = image.width * image.height - visible.histogram()[0]
        return {
            "width": image.width,
            "height": image.height,
            "allBlack": non_black == 0,
            "nonBlackPixels": non_black,
            "nonBlackBounds": visible.getbbox(),  # right and bottom exclusive
        }


def main(argv=None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--logcat", required=True, type=Path)
    parser.add_argument("--console", type=Path)
    parser.add_argument("--png", type=Path, help="Full-resolution PNG (requires Pillow)")
    parser.add_argument("--fail-on-crash", action="store_true",
                        help="Return 1 on SystemUI crashes/ANRs or a system_server crash/watchdog kill, 2 on input errors")
    args = parser.parse_args(argv)
    report = {"desktopReady": None}
    for key, path, scan in (("logcat", args.logcat, scan_log),
                            ("console", args.console, scan_log),
                            ("screenshot", args.png, scan_png)):
        if path is None:
            continue
        try:
            report[key] = scan(path)
        except ImportError:
            print(json.dumps({"error": "PNG inspection requires Pillow"}))
            return 2
        except (OSError, ValueError, SyntaxError):
            print(json.dumps({"error": "Cannot read " + key}))
            return 2
    # The console may mirror logcat. Report sources separately, never add them.
    crashed = any(report.get(key, {}).get("systemUiCrashes") for key in ("logcat", "console"))
    report["systemUiCrashDetected"] = crashed
    server = any(report.get(key, {}).get("firstSystemServerCrashLine") for key in ("logcat", "console"))
    report["systemServerCrashDetected"] = server
    watchdog = any(report.get(key, {}).get("systemServerWatchdogKills") for key in ("logcat", "console"))
    report["systemServerWatchdogDetected"] = watchdog
    anr = any(report.get(key, {}).get("firstSystemUiAnrLine") for key in ("logcat", "console"))
    report["systemUiAnrDetected"] = anr
    print(json.dumps(report, indent=2))
    return 1 if args.fail_on_crash and (crashed or server or watchdog or anr) else 0


if __name__ == "__main__":
    raise SystemExit(main())
