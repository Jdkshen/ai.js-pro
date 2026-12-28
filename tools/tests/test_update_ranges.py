"""Loopback tests for the LAN update server. Run with python -B tools/tests/test_update_ranges.py."""
import importlib.util
import json
import tempfile
import threading
import unittest
from concurrent.futures import ThreadPoolExecutor
from http.client import HTTPConnection
from pathlib import Path

spec = importlib.util.spec_from_file_location(
    "serve_update_ranges", Path(__file__).resolve().parents[1] / "serve_update_ranges.py"
)
server_module = importlib.util.module_from_spec(spec)
spec.loader.exec_module(server_module)


class UpdateRangesTest(unittest.TestCase):
    # A non-power-of-two period exposes offset mistakes even at MiB boundaries.
    data = bytes(range(251)) * 5003 + b"end"

    @classmethod
    def setUpClass(cls):
        tmp = tempfile.TemporaryDirectory(prefix="aijs-update-http-")
        cls.addClassCleanup(tmp.cleanup)
        root = Path(tmp.name)
        (root / "update.apk").write_bytes(cls.data)
        (root / "update.json").write_text('{"apkSize": %d}' % len(cls.data), encoding="utf-8")
        server = server_module.create_server(str(root), 0, bind="127.0.0.1")
        cls.addClassCleanup(server.server_close)
        cls.address = server.server_address
        thread = threading.Thread(target=server.serve_forever, args=(0.05,), daemon=True)
        thread.start()
        cls.addClassCleanup(thread.join)
        cls.addClassCleanup(server.shutdown)

    def request(self, interval=None, path="/update.apk", method="GET"):
        conn = HTTPConnection(*self.address, timeout=5)
        try:
            headers = {"Range": "bytes=" + interval} if interval else {}
            conn.request(method, path, headers=headers)
            with conn.getresponse() as response:
                return response.status, response.headers, response.read()
        finally:
            conn.close()

    def test_get_and_head(self):
        for method in ("GET", "HEAD"):
            with self.subTest(method=method):
                status, headers, body = self.request(method=method)
                self.assertEqual(200, status)
                self.assertEqual("bytes", headers["Accept-Ranges"])
                self.assertEqual(str(len(self.data)), headers["Content-Length"])
                self.assertNotIn("Content-Range", headers)
                self.assertEqual(self.data if method == "GET" else b"", body)

    def test_manifest_with_cache_buster(self):
        status, headers, body = self.request(path="/update.json?_aijs_update=123")
        self.assertEqual(200, status)
        self.assertEqual({"apkSize": len(self.data)}, json.loads(body))
        self.assertEqual(str(len(body)), headers["Content-Length"])

    def partial(self, interval, start, stop):
        status, headers, body = self.request(interval)
        self.assertEqual(206, status)
        self.assertEqual(f"bytes {start}-{stop - 1}/{len(self.data)}", headers["Content-Range"])
        self.assertEqual(str(stop - start), headers["Content-Length"])
        self.assertEqual(self.data[start:stop], body)
        return body

    def test_bounded_open_and_suffix_ranges(self):
        size = len(self.data)
        for interval, start, stop in (
            ("0-0", 0, 1),
            ("1877-444444", 1877, 444445),
            ("1000000-", 1000000, size),
            ("-31", size - 31, size),
            (f"{size - 2}-{size + 9}", size - 2, size),
        ):
            with self.subTest(interval=interval):
                self.partial(interval, start, stop)

    def test_unsatisfiable_ranges(self):
        size = len(self.data)
        for interval in (f"{size}-", f"{size + 1}-{size + 10}", "50-25", "-0"):
            with self.subTest(interval=interval):
                status, headers, _ = self.request(interval)
                self.assertEqual(416, status)
                self.assertEqual(f"bytes */{size}", headers["Content-Range"])

    def test_concurrent_parts_reassemble_original_bytes(self):
        def read(start):
            stop = min(start + chunk, len(self.data))
            return self.partial(f"{start}-{stop - 1}", start, stop)

        chunk = 220_003
        with ThreadPoolExecutor(max_workers=6) as pool:
            pieces = pool.map(read, range(0, len(self.data), chunk))
            self.assertEqual(self.data, b"".join(pieces))


if __name__ == "__main__":
    unittest.main()
