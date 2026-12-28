"""Serve the LAN update directory with single byte ranges and bounded reads."""

import argparse
import functools
import os
import re
import socket
from http.server import SimpleHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path


def byte_range(value, length):
    match = re.fullmatch(r"bytes=(\d{0,20})-(\d{0,20})", value.strip(), re.I | re.ASCII)
    if not match or not any(match.groups()) or not length:
        return None
    left, right = match.groups()
    if left:
        start = int(left)
        end = min(length - 1, int(right)) if right else length - 1
    else:
        start, end = max(0, length - int(right)), length - 1
    return (start, end) if start <= end else None


class UpdateHandler(SimpleHTTPRequestHandler):
    def end_headers(self):
        self.send_header("Accept-Ranges", "bytes")
        super().end_headers()

    def send_head(self):
        self.remaining = None
        path = self.translate_path(self.path)
        try:
            Path(path).resolve().relative_to(self.directory)
        except (ValueError, OSError, RuntimeError):
            self.send_error(403)
            return None
        ranges = self.headers.get_all("Range")
        if not ranges or not os.path.isfile(path) or path.endswith(("/", "\\")):
            return super().send_head()
        try:
            source = open(path, "rb")
        except OSError:
            self.send_error(404)
            return None
        keep = False
        try:
            stat = os.fstat(source.fileno())
            size = stat.st_size
            modified = self.date_time_string(stat.st_mtime)
            if self.headers.get("If-Range", modified) != modified:
                return super().send_head()
            bounds = byte_range(ranges[0], size) if len(ranges) == 1 else None
            if bounds is None:
                self.send_response(416)
                self.send_header("Content-Range", f"bytes */{size}")
                self.send_header("Content-Length", "0")
                self.end_headers()
                return None
            start, end = bounds
            source.seek(start)
            self.remaining = end - start + 1
            self.send_response(206)
            self.send_header("Content-Type", self.guess_type(path))
            self.send_header("Content-Range", f"bytes {start}-{end}/{size}")
            self.send_header("Content-Length", str(self.remaining))
            self.send_header("Last-Modified", modified)
            self.end_headers()
            keep = True
            return source
        finally:
            if not keep:
                source.close()

    def copyfile(self, source, outputfile):
        try:
            if self.remaining is None:
                return super().copyfile(source, outputfile)
            while self.remaining:
                block = source.read(min(self.remaining, 128 * 1024))
                if not block:
                    break
                outputfile.write(block)
                self.remaining -= len(block)
        except ConnectionError:
            # A paused client closes its active range requests.
            self.close_connection = True


class DualStackServer(ThreadingHTTPServer):
    address_family = socket.AF_INET6

    def server_bind(self):
        self.socket.setsockopt(socket.IPPROTO_IPV6, socket.IPV6_V6ONLY, 0)
        super().server_bind()


def create_server(directory, port, bind="0.0.0.0"):
    root = Path(directory).resolve(strict=True)
    if not root.is_dir():
        raise NotADirectoryError(root)
    handler = functools.partial(UpdateHandler, directory=str(root))
    server_type = DualStackServer if ":" in bind else ThreadingHTTPServer
    return server_type((bind, port), handler)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("port", type=int, nargs="?", default=8080)
    parser.add_argument("--directory", required=True)
    parser.add_argument("--bind", default="0.0.0.0")
    args = parser.parse_args()
    with create_server(args.directory, args.port, args.bind) as server:
        try:
            server.serve_forever()
        except KeyboardInterrupt:
            pass
