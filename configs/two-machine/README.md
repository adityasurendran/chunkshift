# ChunkShift two-machine example configuration
#
# These files mirror what `scripts/bootstrap.ps1 -WorkerBHost <PI_IP>` and
# `scripts/bootstrap.sh` generate under `runtime/`. Replace the placeholders:
#
#   <PI_LAN_IP>                 e.g. 192.168.1.50
#   <PI_LAN_OR_TAILSCALE_IP>    e.g. 192.168.1.50 or 100.64.0.10
#   <WORKER_TOKEN>              runtime/secrets/worker-token.txt
#
# Laptop: proxy (25565/8080) + worker A (25566/8081) + Velocity.
# Pi:     worker B (25567/8082). The Pi's existing Paper server on 25565 is
#         left alone; ChunkShift does not use 25565 there.
#
# IMPORTANT: run bootstrap on the laptop first, then copy these two shared
# files to the Pi BEFORE bootstrapping it:
#   runtime/secrets/worker-token.txt
#   runtime/proxy/forwarding.secret
# Otherwise the proxy token and Velocity modern-forwarding secret will differ.
#
# Paper-only files on each machine:
#   server.properties            port 25566 (A) / 25567 (B), online-mode=false
#   config/paper-global.yml      proxies.velocity.enabled=true, secret=<forwarding secret>
#   spigot.yml                   settings.bungeecord=false
#                                settings.connection-throttle=-1 (legacy, harmless)
#   bukkit.yml                   settings.connection-throttle=-1 (effective key)
#
# The -1 throttle matters because every player reaches Paper through the
# proxy, so Paper sees one IP for the whole server. Paper 1.21.11 reads the
# effective value from bukkit.yml (and also auto-disables it when Velocity
# forwarding is enabled; the explicit value is defense-in-depth). The
# spigot.yml line is kept for older builds.
# Velocity's own per-IP limit is disabled with login-ratelimit = 0.
