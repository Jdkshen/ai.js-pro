"""Re-run the standalone dev-1897 API probes on a dedicated K40 via MCP run_test.

From the repository root, list batches or inspect a selection without touching adb.

    python -B tools/test-api-device-extended.py
    python -B tools/test-api-device-extended.py --engine nodejs --function opencv.waitKeyAsync

To dispatch the reviewed selection add --execute --serial SERIAL --output NEW_DIR.
Select --batch all explicitly for the complete standalone suite. Display-bound,
interactive and simulated probes use separate fixtures and are never sent here.
"""
import argparse
from collections import Counter
from importlib.util import module_from_spec, spec_from_file_location
import json
from pathlib import Path

import api97_app
import api97_boundaries
import api97_core
import api97_lookup
import api97_ui
import api97_vision


BATCHES = {
    "core": api97_core.cases,
    "app": api97_app.cases,
    "lookup": api97_lookup.cases,
    "ui": api97_ui.cases,
    "vision": api97_vision.cases,
    "media": api97_vision.updated_media_cases,
    "boundaries": api97_boundaries.cases,
}


def standalone(engine, module, name):
    # These checks require an owned virtual display, or already have their
    # own assertions in test-api-device.py. Do not rely on mutable testStatus.
    if module == "images" and name.split(".")[-1] in {
        "captureIndependent", "captureScreen", "captureWindow", "openFrameStream",
        "requestScreenCapture", "requestScreenCaptureAsync", "useSharedScreenCapture",
    }:
        return False
    if engine == "nodejs":
        return module != "media_projection" and name not in {
            "axios", "java_utils.bufferToByteArray", "accessibility.NotFoundError",
            "accessibility.Rect", "selector.NotFoundError", "ui_selector.NotFoundError",
        }
    return not (engine == "rhino" and name == "ui.inflate")


def catalog():
    path = Path("docs/guides/api-device-checks.json")
    rows = json.loads(path.read_text(encoding="utf8"))["rows"]
    inventory = [(e, a, m, n) for e, a, m, n, kind, _ in rows
                 if kind == "function" and standalone(e, m, n)]
    seen = set()
    for batch, make in BATCHES.items():
        for case in make(inventory):
            key = case[:3]
            if key in seen:
                raise ValueError(f"Duplicate case {key}")
            seen.add(key)
            yield batch, case


def select(parser, args):
    batches = set(args.batch or BATCHES)
    if "all" in batches:
        batches = set(BATCHES)
    selected = [(batch, case) for batch, case in catalog()
                if batch in batches
                and (not args.engine or case[0] in args.engine)
                and (not args.access or case[1] == args.access)
                and (not args.function or case[2] in args.function)]
    missing = set(args.function or []) - {case[2] for _, case in selected}
    if missing:
        parser.error("No matching standalone checks for " + ", ".join(sorted(missing)))
    if not selected:
        parser.error("No matching standalone checks")
    return selected


def run(args, selected):
    spec = spec_from_file_location("device", Path(__file__).with_name("test-api-device.py"))
    device = module_from_spec(spec)
    spec.loader.exec_module(device)
    device.serial, device.device_port, device.out = args.serial, args.port, args.output
    device.out.mkdir(exist_ok=False)
    results = []
    device.save("selection", selected)
    with device.forward() as device.url:
        for batch in BATCHES:
            # Avoid sharing stateful media, sensor, native allocator and
            # shutdown tests with another assertion in the same script.
            regular, single = [], []
            for label, case in selected:
                if label != batch:
                    continue
                name = case[2]
                isolated = name.startswith(("media.", "sensors.", "threads.", "handler_thread.",
                                           "opencv.dangerous", "timers.recycle", "events.recycle"))
                (single if isolated else regular).append(case)
            for cases, label, count in ((regular, batch, 8), (single, batch + "-single", 1)):
                if cases:
                    print(label, flush=True)
                    device.save(label + "-cases", cases)
                    results.extend(device.test_cases(cases, label, count))
    failed = [row for row in results if row[3] != 1]
    report = {"assertions": len(results), "passed": len(results) - len(failed),
              "failures": failed, "runs": len({row[4] for row in results})}
    device.save("summary", report)
    print(device.js(report)[:650])
    if failed or len(results) != len(selected):
        raise SystemExit(1)


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--batch", choices=[*BATCHES, "all"], action="append")
    parser.add_argument("--function", action="append", help="Exact member name, e.g. opencv.waitKeyAsync")
    parser.add_argument("--engine", choices=["rhino", "quickjs", "nodejs"], action="append")
    parser.add_argument("--access", choices=["require", "global"])
    parser.add_argument("--execute", action="store_true")
    parser.add_argument("--serial")
    parser.add_argument("--port", type=int, default=8765)
    parser.add_argument("--output", type=Path)
    args = parser.parse_args()
    if args.execute:
        if not (args.batch or args.function):
            parser.error("Choose --batch or --function before using --execute")
        if not (args.serial and args.serial.strip() and args.output and 1 <= args.port <= 65535):
            parser.error("--execute requires --serial SERIAL, --output NEW_DIR and a valid port")
        if not __debug__:
            parser.error("Run without -O to preserve test assertions")
    selected = select(parser, args)
    print("Standalone checks", len(selected), dict(Counter(batch for batch, _ in selected)))
    if args.execute:
        run(args, selected)
    elif args.batch or args.function:
        for batch, (engine, access, name, _, level) in selected:
            print(batch, engine, access, name, level)


if __name__ == "__main__":
    main()
