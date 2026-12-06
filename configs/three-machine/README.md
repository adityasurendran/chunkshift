# Three-laptop demo configuration

Templates for one proxy + three Paper workers, each worker on its own laptop.
Replace `__WORKER_A_HOST__`, `__WORKER_B_HOST__`, `__WORKER_C_HOST__` with the
three laptops' LAN (or Tailscale) IPs/hostnames.

- `velocity.toml` — proxy server list with three backends.
- `proxy/chunkshift-config.yml` — scheduler worker list (same file the proxy
  plugin writes to `runtime/proxy/plugins/chunkshift/config.yml`).
- `workers/worker-c.yml` — config for the third worker. Workers a/b use the
  existing `configs/one-machine/workers/*.yml`; only ids/ports differ.

Ports (keep them consistent):

| Worker | Paper port | Status HTTP |
|---|---:|---:|
| worker-a | 25566 | 8081 |
| worker-b | 25567 | 8082 |
| worker-c | 25568 | 8083 |

The proxy listens on `25565` and its control panel on `8080`.
