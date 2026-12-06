"""Single-writer world replication: consistent snapshot from a live Paper
server to a standby directory, using RCON to pause disk writes.

This is deliberately single-writer. It never lets two servers write the same
world at once; the standby is only started after the primary is gone.

Usage:
  python sync_world.py --src runtime/worker-a --dst runtime/worker-standby \
      --rcon-pass-file runtime/secrets/rcon.txt [--loop 3]
"""
import argparse
import os
import subprocess
import sys
import time

from rcon import Rcon

WORLDS = ("world", "world_nether", "world_the_end", "chunkshift_arena")
EXCLUDE_FILES = ("session.lock",)
EXCLUDE_DIRS = ("logs",)


def robo_copy(src, dst):
    os.makedirs(dst, exist_ok=True)
    args = [
        "robocopy", src, dst, "/MIR", "/R:1", "/W:1",
        "/NFL", "/NDL", "/NJH", "/NJS", "/NP",
        "/XF", *EXCLUDE_FILES,
        "/XD", *EXCLUDE_DIRS,
    ]
    proc = subprocess.run(args, capture_output=True, text=True)
    # robocopy: 0-7 are success-ish, >=8 is failure
    if proc.returncode >= 8:
        raise RuntimeError(f"robocopy failed ({proc.returncode}) {src} -> {dst}: {proc.stdout[-400:]}")


def snapshot(src_root, dst_root, password):
    r = Rcon(password=password)
    try:
        r.command("save-off")
        r.command("save-all flush")
        copied = []
        for world in WORLDS:
            src = os.path.join(src_root, world)
            if os.path.isdir(src):
                robo_copy(src, os.path.join(dst_root, world))
                copied.append(world)
        r.command("save-on")
        return copied
    finally:
        r.close()


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--src", required=True)
    ap.add_argument("--dst", required=True)
    ap.add_argument("--rcon-pass-file", required=True)
    ap.add_argument("--host", default="127.0.0.1")
    ap.add_argument("--port", type=int, default=25575)
    ap.add_argument("--loop", type=float, default=0,
                    help="repeat every N seconds (0 = one snapshot)")
    ap.add_argument("--max-cycles", type=int, default=0)
    args = ap.parse_args()

    password = open(args.rcon_pass_file, encoding="utf-8").read().strip()
    cycles = 0
    while True:
        start = time.time()
        try:
            copied = snapshot(args.src, args.dst, password)
            print(f"[sync] {time.strftime('%H:%M:%S')} snapshot {copied} in {time.time()-start:.2f}s", flush=True)
        except Exception as e:
            print(f"[sync] ERROR: {e}", file=sys.stderr, flush=True)
        cycles += 1
        if args.loop <= 0:
            break
        if args.max_cycles and cycles >= args.max_cycles:
            break
        time.sleep(max(0.0, args.loop - (time.time() - start)))


if __name__ == "__main__":
    main()
