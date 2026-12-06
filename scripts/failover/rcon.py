"""Minimal Minecraft RCON client (no dependencies).

Usage:
  python rcon.py --port 25575 --pass-file path/to/rcon.txt "say hello"
"""
import argparse
import socket
import struct
import sys

TYPE_AUTH = 3
TYPE_AUTH_RESPONSE = 2
TYPE_COMMAND = 2
TYPE_RESPONSE = 0


class Rcon:
    def __init__(self, host="127.0.0.1", port=25575, password="", timeout=5.0):
        self.sock = socket.create_connection((host, port), timeout=timeout)
        self.sock.settimeout(timeout)
        self._req = 0
        self._send(TYPE_AUTH, password)
        rid, typ, _ = self._recv()
        if rid == -1 or typ == TYPE_RESPONSE and rid == -1:
            raise PermissionError("RCON auth failed")

    def _send(self, typ, payload):
        self._req += 1
        body = struct.pack("<ii", self._req, typ) + payload.encode("utf-8") + b"\x00\x00"
        self.sock.sendall(struct.pack("<i", len(body)) + body)
        return self._req

    def _recv(self):
        raw = self._read_exact(4)
        (length,) = struct.unpack("<i", raw)
        data = self._read_exact(length)
        rid, typ = struct.unpack("<ii", data[:8])
        payload = data[8:-2].decode("utf-8", "replace")
        return rid, typ, payload

    def _read_exact(self, n):
        buf = b""
        while len(buf) < n:
            chunk = self.sock.recv(n - len(buf))
            if not chunk:
                raise ConnectionError("RCON connection closed")
            buf += chunk
        return buf

    def command(self, cmd):
        self._send(TYPE_COMMAND, cmd)
        _, _, payload = self._recv()
        return payload

    def close(self):
        try:
            self.sock.close()
        except OSError:
            pass


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--host", default="127.0.0.1")
    ap.add_argument("--port", type=int, default=25575)
    ap.add_argument("--pass-file", required=True)
    ap.add_argument("command", nargs="+")
    args = ap.parse_args()
    password = open(args.pass_file, encoding="utf-8").read().strip()
    r = Rcon(args.host, args.port, password)
    print(r.command(" ".join(args.command)))
    r.close()


if __name__ == "__main__":
    main()
