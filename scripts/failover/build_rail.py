"""Build a looping powered-rail + minecart contraption in the ChunkShift arena.

Players spawn at (0,71,8.5) looking north at the loop. Everyone in the same
world sees the same cart, because the server is authoritative.

Usage:
  python build_rail.py --pass-file runtime/secrets/rcon.txt [--center 0 71 0] [--radius 4]
"""
import argparse
import time

from rcon import Rcon

DIM = "minecraft:chunkshift_arena"


def cmd(r, c):
    out = r.command(f"execute in {DIM} run {c}")
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--pass-file", required=True)
    ap.add_argument("--center", nargs=3, type=int, default=[0, 71, 0])
    ap.add_argument("--radius", type=int, default=4)
    args = ap.parse_args()

    cx, cy, cz = args.center
    rad = args.radius
    password = open(args.pass_file, encoding="utf-8").read().strip()
    r = Rcon(password=password)
    try:
        # Clear old carts and the test marker in this world.
        cmd(r, "kill @e[type=minecraft:minecart]")

        # Lay a square loop of powered rails.
        # Straight edges.
        for x in range(cx - rad + 1, cx + rad):
            cmd(r, f"setblock {x} {cy} {cz - rad} minecraft:powered_rail[shape=east_west]")
            cmd(r, f"setblock {x} {cy} {cz + rad} minecraft:powered_rail[shape=east_west]")
            cmd(r, f"setblock {x} {cy - 1} {cz - rad} minecraft:redstone_block")
            cmd(r, f"setblock {x} {cy - 1} {cz + rad} minecraft:redstone_block")
        for z in range(cz - rad + 1, cz + rad):
            cmd(r, f"setblock {cx - rad} {cy} {z} minecraft:powered_rail[shape=north_south]")
            cmd(r, f"setblock {cx + rad} {cy} {z} minecraft:powered_rail[shape=north_south]")
            cmd(r, f"setblock {cx - rad} {cy - 1} {z} minecraft:redstone_block")
            cmd(r, f"setblock {cx + rad} {cy - 1} {z} minecraft:redstone_block")

        # Corners use normal curved rails (powered_rail in this build rejects
        # the curved shape values), with a solid block beneath.
        corners = {
            (cx - rad, cz - rad): "south_east",
            (cx + rad, cz - rad): "south_west",
            (cx - rad, cz + rad): "north_east",
            (cx + rad, cz + rad): "north_west",
        }
        for (x, z), shape in corners.items():
            cmd(r, f"setblock {x} {cy} {z} minecraft:rail[shape={shape}]")
            cmd(r, f"setblock {x} {cy - 1} {z} minecraft:stone")

        # A lamp ring so the audience sees the redstone is live.
        for dx, dz in [(-rad - 1, 0), (rad + 1, 0), (0, -rad - 1), (0, rad + 1)]:
            cmd(r, f"setblock {cx + dx} {cy + 1} {cz + dz} minecraft:redstone_lamp")
            cmd(r, f"setblock {cx + dx} {cy} {cz + dz} minecraft:redstone_block")

        # Place the cart on the south edge and give the loop a gentle nudge.
        cmd(r, f"summon minecart {cx + 0.5} {cy + 0.0625} {cz + rad + 0.5}")
        cmd(r, "data merge entity @e[type=minecraft:minecart,limit=1] {Motion:[0.08d,0.0d,0.0d]}")
        time.sleep(0.5)
        print(cmd(r, 'data get entity @e[type=minecraft:minecart,limit=1] Pos'))
    finally:
        r.close()


if __name__ == "__main__":
    main()
