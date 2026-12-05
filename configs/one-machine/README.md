# ChunkShift single-machine example configuration
#
# These files are examples for humans. `scripts/bootstrap.ps1` / `bootstrap.sh`
# generate the real files under `runtime/`; keep the two in sync.
#
# Layout:
#   velocity.toml                  -> runtime/proxy/velocity.toml
#   proxy/chunkshift-config.yml    -> runtime/proxy/plugins/chunkshift/config.yml
#   workers/worker-a.yml           -> runtime/worker-a/plugins/ChunkShiftWorker/config.yml
#   workers/worker-b.yml           -> runtime/worker-b/plugins/ChunkShiftWorker/config.yml
#   env/*.env.example              -> runtime/*.env
#
# Paper-only files (runtime/worker-a and runtime/worker-b):
#
#   server.properties (worker A; worker B differs in port/name and capacity)
#     server-ip=0.0.0.0
#     server-port=25566
#     motd=ChunkShift Worker A
#     max-players=6 (capacity 4 + 2 headroom); worker B uses 5 (capacity 3 + 2)
#     online-mode=false
#     enforce-secure-profile=false
#     allow-nether=false
#     generate-structures=false
#     spawn-protection=0
#     view-distance=6
#     simulation-distance=4
#     difficulty=normal
#     gamemode=survival
#     enable-rcon=false
#     network-compression-threshold=256
#     sync-chunk-writes=false
#
#   config/paper-global.yml
#     proxies:
#       velocity:
#         enabled: true
#         online-mode: false
#         secret: "<same value as runtime/proxy/forwarding.secret>"
#
#   spigot.yml
#     settings:
#       bungeecord: false
#       connection-throttle: -1    # legacy location; harmless on 1.21.11
#
#   bukkit.yml
#     settings:
#       connection-throttle: -1    # effective Paper 1.21.11 login-throttle key
#
# Why -1: every player reaches Paper through Velocity, so Paper sees the
# proxy's IP for everyone. With the default 4000 ms throttle, the second bot
# or player joining within 4 seconds can be kicked with "You are logging in
# too fast". Paper 1.21.11 reads this setting from bukkit.yml and also
# auto-disables it when Velocity forwarding is enabled; the explicit value is
# defense-in-depth. The spigot.yml copy is kept for older builds.
