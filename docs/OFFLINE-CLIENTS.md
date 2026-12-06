# Offline-mode clients for the demo

The demo servers already accept unauthenticated ("offline") clients:

- Velocity `online-mode = false`, `force-key-authentication = false`
- Paper `online-mode = false` on both workers
- Forwarding is `modern`, so clients must join through the proxy (`:25565`),
  not directly to a worker.

Verified: three offline bots (`Judge1`, `Judge2`, `Judge3`) joined through the
proxy, all landed on worker-a, and all reported the **same minecart position**
(max delta 0.000 blocks).

## Per person / per laptop

Use a launcher that supports offline profiles (PrismLauncher or MultiMC; both
are free and open source):

1. Install **PrismLauncher**.
2. Create an instance for **Minecraft 1.21.11**.
3. Accounts → **Add account** → **Offline** → pick a unique name
   (`Judge1`, `Judge2`, `Judge3`, ...). No Microsoft account needed.
4. Edit the instance → Servers → Add:
   `chunkshift.example:25565` (or the demo host's LAN/Tailscale IP:25565).
5. Join.

The official Mojang/Microsoft launcher does **not** offer offline profiles; it
requires a real Microsoft account. That is fine too — offline mode only means
the server does not verify them.

## Keep them in one world

For the minecart/redstone "everyone sees the same thing" demo, all clients must
be in **one world**. Either:

- run one active world (the failover setup), or
- pin placement to the cart worker: `/chunkshift mode pinned-a`, or press
  **Pin → A** on the panel.

If clients spread across workers, each worker has its own world and the cart
will not be identical.

## Notes

- Usernames must be unique; a second login with the same name is rejected.
- Offline mode means anyone can claim any name. Use it only on an isolated
  LAN/Tailscale demo, and switch to online mode / a whitelist for anything real.
- PrismLauncher offline accounts are legitimate for LAN/offline play; this is
  not a recommendation to pirate the game.
