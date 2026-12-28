"""End-to-end CLI tests with a local server. Run via python tools/tests/test_mcp_transfer.py."""
import hashlib
from http.server import BaseHTTPRequestHandler, HTTPServer
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import threading
import unittest
from urllib.parse import parse_qs, urlsplit

CLI = Path(__file__).resolve().parents[1] / "mcp_transfer.py"
BLOCK = 512 * 1024
DATA = b"\x7fELF" + bytes(range(256)) * 5000
REMOTE = "编译/lib测试.so"
TRANSFER_ID = "de" * 32


def sha(block):
    return hashlib.sha256(block).hexdigest()


class MockPhone(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def reply(self, data, status=200):
        self.send_response(status)
        if isinstance(data, bytes):
            self.send_header("Content-Type", "application/octet-stream")
            checksum = "0" * 64 if self.server.corrupt else sha(data)
            self.send_header("X-Chunk-SHA256", checksum)
        else:
            self.send_header("Content-Type", "application/json")
            data = json.dumps(data).encode()
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def do_POST(self):
        phone = self.server
        message = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        params = message["params"]
        phone.calls.append(params)
        args, name = params["arguments"], params["name"]
        if name == "file_resume":
            state = phone.session
            if not state:
                self.reply(dict(id=message["id"], result=dict(isError=True, errorCode=phone.stale)))
                return
            if args["action"] == "finish":
                assert sha(phone.file) == state["sha256"]
                state["complete"] = True
                if phone.lose_finish:
                    phone.lose_finish = False
                    self.close_connection = True
                    return
            elif args["action"] == "cancel":
                state["state"] = "cancelled"
        elif name == "file_stat":
            state = dict(targetVersion=sha(phone.file))
        else:
            assert args["path"] == REMOTE and name in ("file_upload", "file_download")
            if name == "file_upload":
                assert args["targetVersion"] == (sha(phone.file) if phone.file else "missing")
                assert "requestId" not in args
                phone.file = b""
            else:
                assert len(bytes.fromhex(args["requestId"])) == 16
                if "targetVersion" in args:
                    assert args["targetVersion"] == sha(phone.file)
            state = phone.session = dict(
                transferId=TRANSFER_ID, endpoint="/mcp/transfer/" + TRANSFER_ID, direction=name[5:],
                size=args.get("size", len(phone.file)), sha256=args.get("sha256", phone.forced_sha or sha(phone.file)),
                path=REMOTE, offset=0, complete=False, chunkSize=BLOCK)
        content = dict(ok=True, data=state)
        self.reply(dict(id=message["id"], result=dict(structuredContent=content)))

    def do_PUT(self):
        offset = int(parse_qs(urlsplit(self.path).query)["offset"][0])
        phone = self.server
        data = self.rfile.read(int(self.headers["Content-Length"]))
        assert self.headers["Content-Type"] == "application/octet-stream"
        assert self.headers["X-Chunk-SHA256"] == sha(data)
        assert len(data) <= BLOCK and len(phone.file) == offset
        if phone.bad_upload:
            phone.bad_upload = False
            self.reply(dict(code="CHECKSUM_MISMATCH"), 422)
            return
        phone.file += data
        phone.session.update(offset=len(phone.file))
        if phone.lose_ack:
            phone.lose_ack = False
            self.close_connection = True
            return
        self.reply(dict(offset=len(phone.file)))

    def do_GET(self):
        args = parse_qs(urlsplit(self.path).query)
        offset, length = int(args["offset"][0]), int(args["length"][0])
        assert 0 < length <= BLOCK
        self.server.offsets.append(offset)
        self.reply(self.server.file[offset:offset + length])


class TransferTest(unittest.TestCase):
    def setUp(self):
        self.phone = HTTPServer(("127.0.0.1", 0), MockPhone)
        self.phone.calls, self.phone.offsets = [], []
        self.phone.lose_ack = self.phone.lose_finish = self.phone.corrupt = self.phone.bad_upload = False
        self.phone.forced_sha = None
        self.phone.stale = "TRANSFER_EXPIRED"
        self.phone.file = b""
        thread = threading.Thread(target=self.phone.serve_forever, args=(0.01,), daemon=True)
        thread.start()
        self.addCleanup(self.phone.server_close)
        self.addCleanup(self.phone.shutdown)
        work = tempfile.TemporaryDirectory()
        self.addCleanup(work.cleanup)
        self.local = Path(work.name) / "测试 lib.so"

    def cli(self, *args, fail=False):
        url = f"http://127.0.0.1:{self.phone.server_port}/mcp/core"
        result = subprocess.run([sys.executable, str(CLI), "--url", url, *args],
                                capture_output=True, timeout=18)
        self.assertEqual(result.returncode, int(fail), result.stderr[:500])
        self.assertLess(len(result.stdout) + len(result.stderr), 1024)
        return json.loads(result.stderr if fail else result.stdout)

    def test_roundtrip_resume_and_lost_ack(self):
        self.phone.lose_ack = self.phone.lose_finish = True
        self.local.write_bytes(DATA)
        up = ["upload", self.local, REMOTE]
        self.assertEqual(self.cli(*up, "--stop-after", "600003")["status"], "paused")
        self.assertEqual(self.cli(*up)["resumedFrom"], 600003)
        self.assertEqual(self.phone.file, DATA)
        other = self.local.with_name("copy.so")
        down = ["download", REMOTE, other]
        self.assertEqual(self.cli(*down, "--stop-after", "567890")["offset"], 567890)
        self.assertFalse(other.exists())
        self.phone.session = None
        self.assertEqual(self.cli(*down)["resumedFrom"], 567890)
        self.assertEqual(other.read_bytes(), DATA)
        self.assertFalse(list(other.parent.glob(".aijs-*")))
        requests = [c["arguments"]["requestId"] for c in self.phone.calls if c["name"] == "file_download"]
        self.assertEqual(len(set(requests)), 2)
        self.assertTrue(all(len(json.dumps(c)) < 1024 for c in self.phone.calls))

    def test_retry_rejected_upload_chunk(self):
        self.local.write_bytes(DATA)
        self.phone.bad_upload = True
        self.cli("upload", self.local, REMOTE)
        self.assertEqual(self.phone.file, DATA)

    def test_overwrite_guard_and_partial_corruption(self):
        self.local.write_bytes(b"old")
        self.phone.file = DATA
        down = ["download", REMOTE, self.local]
        self.cli(*down, fail=True)
        self.assertFalse(self.phone.calls)
        self.cli(*down, "--overwrite", "--stop-after", "100")
        self.assertEqual(self.local.read_bytes(), b"old")
        next(self.local.parent.glob("*.part")).write_bytes(b"!" * 100)
        self.assertEqual(self.cli(*down, "--overwrite")["resumedFrom"], 0)
        self.assertEqual(self.local.read_bytes(), DATA)
        self.local.write_bytes(b"new")
        self.cli("upload", self.local, REMOTE, "--overwrite")
        self.assertEqual(self.phone.file, b"new")

    def test_changed_upload_source_rejected(self):
        self.local.write_bytes(DATA)
        args = ["upload", self.local, REMOTE]
        self.cli(*args, "--stop-after", "100")
        self.local.write_bytes(b"new")
        self.cli(*args, fail=True)
        self.assertEqual(self.phone.file, DATA[:100])
        self.assertEqual(self.cli(*args, "--cancel")["status"], "cancelled")
        self.assertEqual(self.local.read_bytes(), b"new")
        self.assertFalse(list(self.local.parent.glob(".aijs-*")))

    def test_cancel_expired_download_keeps_original(self):
        self.local.write_bytes(b"old")
        self.phone.file = DATA
        args = ["download", REMOTE, self.local]
        self.cli(*args, "--overwrite", "--stop-after", "2048")
        self.phone.session = None
        self.cli(*args, "--cancel")
        self.assertEqual(self.local.read_bytes(), b"old")
        self.assertFalse(list(self.local.parent.glob(".aijs-*")))

    def test_corrupt_session_reopens_and_resumes_partial(self):
        self.phone.file = DATA
        args = ["download", REMOTE, self.local]
        self.cli(*args, "--stop-after", "501")
        self.phone.session = None
        self.phone.stale = "TRANSFER_CORRUPT"
        self.assertEqual(self.cli(*args)["resumedFrom"], 501)
        self.assertEqual(self.local.read_bytes(), DATA)

    def test_bad_block_never_published(self):
        self.phone.file, self.phone.corrupt = DATA, True
        result = self.cli("download", REMOTE, self.local, fail=True)
        self.assertEqual(result["code"], "BAD_CHUNK")
        self.assertEqual(self.phone.offsets, [0] * 4)
        self.assertFalse(self.local.exists())

    def test_whole_digest_mismatch_restarts_even_if_blocks_passed(self):
        self.phone.file = DATA
        self.phone.forced_sha = sha(DATA[::-1])
        args = ["download", REMOTE, self.local]
        self.assertEqual(self.cli(*args, fail=True)["code"], "CHECKSUM_MISMATCH")
        self.assertFalse(self.local.exists())
        self.phone.file = DATA[::-1]
        self.assertEqual(self.cli(*args)["resumedFrom"], 0)
        self.assertEqual(self.local.read_bytes(), DATA[::-1])

    def test_empty_file_is_committed_and_verified(self):
        self.local.write_bytes(b"")
        self.assertEqual(self.cli("upload", self.local, REMOTE)["sha256"], sha(b""))
        other = self.local.with_name("empty.so")
        self.assertEqual(self.cli("download", REMOTE, other)["offset"], 0)
        self.assertEqual(other.read_bytes(), b"")
        self.assertFalse(self.phone.offsets)


if __name__ == "__main__":
    unittest.main()
