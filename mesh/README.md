# Nebula mesh for the two-laptop demo

A small [Nebula](https://github.com/slackhq/nebula) overlay for the two demo
computers. The machine that runs this repo is **not** part of the mesh.

| Node | Nebula IP | Role |
|---|---|---|
| laptop-a | 10.42.0.1 | lighthouse |
| laptop-b | 10.42.0.2 | peer |

Once connected, use the `10.42.0.x` addresses instead of LAN IPs:

- Minecraft proxy: `10.42.0.x:25565`
- Operator panel / RCON / SSH: `10.42.0.x`

## Why this exists

If the venue Wi-Fi isolates clients (guest AP isolation), two laptops cannot
reach each other by LAN IP. Nebula gives them a private overlay that works as
long as at least one address is reachable.

## Generate the bundles

```powershell
# Windows build machine
powershell -ExecutionPolicy Bypass -File mesh\generate-nebula.ps1 `
  -LaptopAIp 192.0.2.50 -LaptopBIp 192.0.2.60
```

`-LaptopAIp` / `-LaptopBIp` are the **real reachable addresses** of each laptop
(LAN IP on the same network, or a public IP/DNS with `:4242` forwarded). Leave
them out to get `<OTHER_LAN_IP>` placeholders you edit on each laptop.

Output: `mesh\out\bundle-a.zip`, `mesh\out\bundle-b.zip`, and `mesh\out\pki\`.
Each bundle contains `nebula.exe`, `wintun.dll`, `ca.crt`, that host's
`.crt`/`.key`, `config.yml`, `README.md`, and `run-nebula.cmd`.

## On each laptop

1. Extract its bundle.
2. Confirm the other laptop's address in `config.yml` (`static_host_map`).
3. Allow **UDP 4242** through Windows Firewall.
4. Right-click `run-nebula.cmd` → **Run as administrator** (Wintun adapter).
5. `ping 10.42.0.1` / `ping 10.42.0.2`.

Start **laptop-a first** (it is the lighthouse).

## Use it

- Minecraft: connect to the peer's `10.42.0.x:25565`.
- The ChunkShift panel: `http://10.42.0.x:8080/`.

## Security

- `ca.key` never leaves the build machine. It is not in the bundles and is
  gitignored.
- Bundles contain host private keys — **do not commit them**. `*.key`,
  `*.crt`, `*.zip`, and `mesh/out/` are gitignored.
- These certs are for the isolated demo only.

## Limits

- Windows bundles. For macOS/Linux, replace the binary and `wintun.dll`; the
  certs and config are identical.
- Two nodes can only rendezvous if one address is reachable. Same LAN works; two
  different NATs without a port-forward need a reachable lighthouse (a small
  VPS), because two peers alone cannot punch through.
- Laptop-a is the only lighthouse here: if it is off, laptop-b cannot discover
  peers. Start A first.
