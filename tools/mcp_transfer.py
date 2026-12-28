#!/usr/bin/env python3
"""Transfer raw files over AI.js Pro MCP. Requires Python 3.9+, no dependencies.

  python tools/mcp_transfer.py --url http://PHONE:8765/mcp/core upload lib.so libs/lib.so
  python tools/mcp_transfer.py --url http://PHONE:8765/mcp/core download libs/lib.so copy.so

Repeat the same command to resume. --stop-after N pauses after N new bytes.
Repeat with --cancel to discard a pending transfer and its partial data.
Use --overwrite only to explicitly replace an existing destination.
Only a short JSON receipt is printed. File data never enters a tools/call.
"""
import argparse
import hashlib
import http.client
import json
import os
from pathlib import Path
import re
import sys
import tempfile
import time
from urllib.parse import urlsplit
import uuid

MAX_CHUNK = 1024 * 1024
RETRIES = 3
STALE = {"TRANSFER_NOT_FOUND", "TRANSFER_EXPIRED", "TRANSFER_CORRUPT"}
RETRYABLE = {"NETWORK", "TRANSFER_BUSY", "OFFSET_MISMATCH", "BAD_CHUNK"}


class Failure(Exception):
    def __init__(self, code, message):
        self.code = code
        super().__init__(str(message)[:240])


def require(ok, message):
    if not ok:
        raise Failure("INVALID_TRANSFER", message)


def digest(stream, count=None):
    sha = hashlib.sha256()
    while count is None or count > 0:
        block = stream.read(MAX_CHUNK if count is None else min(MAX_CHUNK, count))
        if not block:
            break
        sha.update(block)
        if count is not None:
            count -= len(block)
    return sha


def retry(request):
    for n in range(RETRIES + 1):
        try:
            return request()
        except Failure as exc:
            if exc.code not in RETRYABLE or n == RETRIES:
                raise
            time.sleep(0.3 * 2 ** n)


class Client:
    def __init__(self, url):
        self.url = url.rstrip("/")
        self.server = urlsplit(self.url)
        s = self.server
        require(s.scheme in ("http", "https") and s.hostname and not s.username
                and not s.query and not s.fragment and s.path in ("/mcp", "/mcp/core"),
                "Use http[s]://host:port/mcp or /mcp/core")
        self.sequence = 0

    def request(self, method, path, body=None, length=None):
        # Use the supplied host only. Don't follow redirects or ambient proxy settings.
        s = self.server
        factory = http.client.HTTPSConnection if s.scheme == "https" else http.client.HTTPConnection
        connection = factory(s.hostname, s.port, timeout=90)
        headers = {"Accept": "application/json", "Connection": "close"}
        if method == "PUT":
            headers.update({"Content-Type": "application/octet-stream",
                            "X-Chunk-SHA256": hashlib.sha256(body).hexdigest()})
        elif method == "GET":
            headers["Accept"] = "application/octet-stream"
        else:
            headers.update({"Content-Type": "application/json", "MCP-Protocol-Version": "2025-06-18"})
        try:
            connection.request(method, path, body, headers)
            response = connection.getresponse()
            if response.status in (408, 429, 500, 502, 503, 504):
                raise Failure("NETWORK", f"HTTP {response.status}")
            if response.status == 200 and method == "GET":
                block = response.read(length + 1)
                if (len(block) != length or response.getheader("Content-Length") != str(length)
                        or response.getheader("X-Chunk-SHA256") != hashlib.sha256(block).hexdigest()):
                    raise Failure("BAD_CHUNK", "Download length or SHA-256 mismatch")
                return block
            raw = response.read(MAX_CHUNK + 1)
            require(len(raw) <= MAX_CHUNK, "Unexpected control response size")
            data = json.loads(raw)
            if response.status != 200:
                raise Failure(data.get("code", "HTTP_ERROR"), data.get("message", f"HTTP {response.status}"))
            return data
        except (OSError, http.client.HTTPException) as exc:
            raise Failure("NETWORK", type(exc).__name__) from exc
        except (UnicodeError, json.JSONDecodeError) as exc:
            raise Failure("INVALID_RESPONSE", f"Invalid HTTP {response.status} control response") from exc
        finally:
            connection.close()

    def call(self, name, **args):
        self.sequence += 1
        body = json.dumps({"jsonrpc": "2.0", "id": self.sequence, "method": "tools/call",
                           "params": {"name": name, "arguments": args}}).encode()
        return retry(lambda: self._call(name, body))

    def _call(self, name, body):
        reply = self.request("POST", self.server.path, body)
        require(reply.get("id") == self.sequence, "Wrong JSON-RPC response id")
        result = reply.get("result", {})
        structured = result.get("structuredContent", {})
        if "error" in reply or result.get("isError") or structured.get("ok") is False:
            error = reply.get("error") or structured.get("error") or {}
            code = result.get("errorCode") or structured.get("errorCode") or error.get("code")
            raise Failure(str(code or "MCP_ERROR"), error.get("message") or structured.get("message") or name)
        return structured.get("data", structured)


def save(path, state):
    with tempfile.NamedTemporaryFile("w", dir=path.parent, delete=False) as out:
        temp = Path(out.name)
        json.dump(state, out)
    try:
        os.replace(temp, path)
    finally:
        temp.unlink(missing_ok=True)


def transfer(client, direction, local, remote, overwrite=False, stop_after=None, cancel=False):
    start = time.monotonic()
    upload = direction == "upload"
    local = Path(local).absolute()
    require(local.parent.is_dir(), "Local parent directory does not exist")
    key = hashlib.sha256(json.dumps([client.url, direction, str(local), remote]).encode()).hexdigest()[:24]
    checkpoint = local.parent / f".aijs-{key}.json"
    part = checkpoint.with_suffix(".part")
    require(not part.is_symlink() and not checkpoint.is_symlink(), "Invalid transfer checkpoint")
    state = json.loads(checkpoint.read_bytes()) if checkpoint.exists() else {}

    def resume(action="status"):
        return client.call("file_resume", transferId=state["id"], action=action)

    if cancel:
        require(state, "No local checkpoint for this transfer")
        try:
            result = resume("cancel")
            require(result["state"] == "cancelled", "Server did not cancel the transfer")
        except Failure as exc:
            if exc.code not in STALE:
                raise
        if not upload:
            part.unlink(missing_ok=True)
        checkpoint.unlink()
        return dict(status="cancelled", direction=direction, path=remote)

    require(not local.is_symlink(), "Refusing a local symbolic link")
    if upload:
        require(local.is_file(), "Upload source must be a regular file")
        with local.open("rb") as f:
            sha, size = digest(f).hexdigest(), f.tell()
        if state:
            require((sha, size) == (state["sha256"], state["size"]),
                    "Upload source changed. Use --cancel before restarting")
            version = state["targetVersion"]
        elif overwrite:
            version = client.call("file_stat", path=remote)["targetVersion"]
        else:
            version = "missing"
        require(version == "missing" or (overwrite and version), "Use --overwrite to replace an existing file")
    else:
        require(not local.exists() or (overwrite and local.is_file()), "Local target exists. Use --overwrite")
        require(state or not part.exists(), f"Orphaned partial file {part.name}")
        version = None

    session = None
    if state:
        try:
            session = resume()
        except Failure as exc:
            if exc.code not in STALE:
                raise
    if session is None:
        if upload:
            session = client.call("file_upload", path=remote, size=size, sha256=sha, targetVersion=version)
        else:
            expected = {"targetVersion": state["sha256"]} if state else {}
            session = client.call("file_download", path=remote, requestId=uuid.uuid4().hex, **expected)
    if not upload:
        sha, size = session["sha256"], session["size"]
        if state:
            require((sha, size) == (state["sha256"], state["size"]),
                    "Remote source changed. Use --cancel before restarting")
    require((direction, sha, size) == (session["direction"], session["sha256"], session["size"]),
            "Source and session metadata differ")
    tid = session["transferId"]
    endpoint = session["endpoint"]
    chunk = session["chunkSize"]
    require(re.fullmatch(r"[0-9a-f]{64}", tid) and endpoint == "/mcp/transfer/" + tid
            and 0 < chunk <= MAX_CHUNK and size >= 0 and re.fullmatch("[0-9a-f]{64}", sha),
            "Invalid transfer session")
    state.update(id=tid, sha256=sha, size=size, targetVersion=version)
    save(checkpoint, state)

    def receipt(status):
        return dict(status=status, direction=direction, path=session["path"], size=size,
                    offset=offset, resumedFrom=initial, sha256=sha,
                    elapsedSeconds=round(time.monotonic() - start, 3))

    if upload:
        offset = session["offset"]
        mode = "rb"
    else:
        # The server knows what it sent. Only the client knows what was persisted.
        offset = state.get("offset", 0) if part.exists() else 0
        mode = "r+b" if part.exists() else "x+b"
    require(0 <= offset <= size, "Invalid checkpoint offset")
    initial = offset
    with (local if upload else part).open(mode) as stream:
        if not upload:
            require(os.fstat(stream.fileno()).st_nlink == 1, "Invalid partial file")
            partial = digest(stream, offset)
            if stream.tell() != offset or (offset and partial.hexdigest() != state["prefix"]):
                partial, initial, offset = hashlib.sha256(), 0, 0
                stream.seek(0)
            stream.truncate(offset)
        while offset < size:
            length = min(chunk, size - offset)
            if stop_after is not None:
                remaining = stop_after - (offset - initial)
                if remaining <= 0:
                    return receipt("paused")
                length = min(length, remaining)
            if upload:
                stream.seek(offset)
                block = stream.read(length)
                require(len(block) == length, "Source truncated during upload")

                def put():
                    try:
                        return client.request("PUT", f"{endpoint}?offset={offset}", block)["offset"]
                    except Failure as exc:
                        if exc.code not in RETRYABLE and exc.code != "CHECKSUM_MISMATCH":
                            raise
                        # Lost acknowledgement: the server may already have committed this block.
                        confirmed = resume()["offset"]
                        if confirmed == offset:
                            if exc.code == "CHECKSUM_MISMATCH":
                                raise Failure("BAD_CHUNK", "Upload chunk SHA-256 mismatch") from exc
                            raise
                        return confirmed

                require(retry(put) == offset + length, "Unexpected upload acknowledgement")
            else:
                path = f"{endpoint}?offset={offset}&length={length}"
                block = retry(lambda: client.request("GET", path, length=length))
                stream.write(block)
                stream.flush()
                partial.update(block)
                state.update(offset=offset + length, prefix=partial.hexdigest())
                save(checkpoint, state)
            offset += length
        if not upload:
            os.fsync(stream.fileno())
            stream.seek(0)
            if digest(stream).hexdigest() != sha:
                # Even a self-consistent sequence of chunks can be the wrong file.
                # Never trust the resulting prefix or get stuck rechecking it.
                state.update(offset=0, prefix=hashlib.sha256().hexdigest())
                save(checkpoint, state)
                raise Failure("CHECKSUM_MISMATCH", "Final download SHA-256 mismatch")
    finished = resume("finish")
    require(finished.get("complete") is True and finished.get("sha256") == sha,
            "Server did not verify transfer")
    if not upload:
        if overwrite:
            os.replace(part, local)
        elif os.name == "nt":
            part.rename(local)  # Windows rejects an existing destination.
        else:
            os.link(part, local)  # Atomic no-replace publish.
            part.unlink()
    checkpoint.unlink()
    return receipt("complete")


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--url", required=True)
    commands = parser.add_subparsers(dest="direction", required=True)
    for name, paths in (("upload", ("local", "remote")), ("download", ("remote", "local"))):
        cmd = commands.add_parser(name)
        for path in paths:
            cmd.add_argument(path)
        cmd.add_argument("--overwrite", action="store_true")
        mode = cmd.add_mutually_exclusive_group()
        mode.add_argument("--stop-after", type=int, metavar="BYTES")
        mode.add_argument("--cancel", action="store_true")
    args = parser.parse_args()
    if args.stop_after is not None and args.stop_after <= 0:
        parser.error("--stop-after must be positive")
    try:
        result = transfer(Client(args.url), args.direction, args.local, args.remote,
                          args.overwrite, args.stop_after, args.cancel)
        print(json.dumps(result))
    except (Failure, OSError, ValueError, KeyError, TypeError, AttributeError) as exc:
        print(json.dumps({"status": "error", "code": getattr(exc, "code", type(exc).__name__),
                          "message": str(exc)[:240]}), file=sys.stderr)
        return 1
    except KeyboardInterrupt:
        print("Interrupted. Repeat the command to resume.", file=sys.stderr)
        return 130
    return 0


if __name__ == "__main__":
    sys.exit(main())
