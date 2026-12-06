# 3-minute demo card

## Links (update if the tunnel rotates)

- **Room (any device):** https://mpg-configurations-lottery-printable.trycloudflare.com/room
- **Minecraft address:** enwlt-82-198-128-243.run.pinggy-free.link:33863
- **LAN address (same Wi-Fi only):** 10.204.41.112:25565
- **Operator dashboard:** http://127.0.0.1:8080/

The free tunnel expires roughly every 60 minutes. Run
`powershell -ExecutionPolicy Bypass -File scripts\rotate-public.ps1`
to get a fresh address; it updates the room page automatically.

## Run sheet

| Time | Do | Say |
|---|---|---|
| 0:00 | Room page on screen, two devices joined | "One address for every device — and every machine behind it." |
| 0:20 | Point at the room roster | "Open the page on a phone or laptop and you appear here. No account, no client mod." |
| 0:35 | Dashboard: load worker A with 600 mobs | "The judge picks which machine to overload." |
| 0:55 | Connect a client to the address | "A new session lands on B, with the measured reason on screen." |
| 1:30 | Open the decision row / export | "Every placement is explainable: both workers' MSPT, slots, the choice, the outcome." |
| 2:00 | Replicated evidence card | "Every worker keeps a copy. We deleted the leader's log and rebuilt it from a worker." |
| 2:30 | Close | "One address, many machines, a reason for every placement, and a copy of the evidence on every PC." |

## Numbers — quote with the label

All of these are **BOT / SINGLE-MACHINE, n=1**, both workers on this laptop:

- Pinned to loaded A: host median **9.98 ms**, p95 **10.88 ms**
- Adaptive (A loaded): host median **0.66 ms**, p95 **0.94 ms**
- Reverse control (B loaded): adaptive chose A, **0.54 ms** vs **6.48 ms** on B

Do **not** call these two-machine results. The Pi run is unverified.

## Q&A — short answers

**"Why not MultiPaper?"**
Different axis. MultiPaper shards **one world** across a uniform cluster and needs
multi-server-aware plugins; it is public beta (their docs warn of item dupes and
corrupted chunks). We place **many independent sessions** across mismatched
machines with unmodified Paper, measured tick time, reservations and an
exportable reason. If you need one 1000-player survival world, use MultiPaper.
If you need five dungeon runs on five spare PCs, use us.

**"Is this measured capacity?"**
Say: "Measured tick time plus configured session slots." `capacity: 4` is a
config value; MSPT, freshness and reservations are live.

**"What if the proxy dies?"**
"Live sessions disconnect; the decision/evidence history survives on every
worker. This is evidence survivability, not live failover."

**"Why did the LAN address fail?"**
Guest Wi-Fi isolates clients. The public tunnel is the demo path; the LAN
address works on a network you control.

**"Is it Minecraft-only?"**
"Minecraft is verified end to end. Terraria has a real TShock adapter with load
and placement verified; its client transport is unverified. Hytale is a tested
referral library only."

**"Two players and the last slot?"**
"Reservation before redirect, unit-tested with 32 concurrent starts against
capacity 1."

**"Security?"**
"Demo defaults are offline-mode with a public tunnel. For anything real:
online-mode, whitelist, TLS in front, rotate the admin token."

## What not to say

- "Two-machine benchmark" / "real-player speedup"
- "Seamless failover" / "live migration"
- "We scale one world"
- "Realm" if you mean the browser roster
- "Stable address" while the tunnel rotates
