# concord-cli

Control and diagnose Concord Surge on Android from a terminal or an AI agent. A single Go binary, standard library only.
Every operation is both a CLI command and an MCP tool, driven by the same 34-operation table (`internal/ops/table.go`).

`concord-cli` uses its own port (`19091`), config path (`~/.config/concord-cli/config.json`), environment variables
(`CONCORD_*`), and MCP server identity (`concord-surge-cli`), so it coexists cleanly alongside `flclash-cli`.

## Quickstart (macOS)

1. In Concord Surge on the phone, enable the remote controller in settings and copy its token.
2. Build, then save the connection. The file is `~/.config/concord-cli/config.json`, mode `0600`.

```sh
cd cli
CGO_ENABLED=0 go build -trimpath -ldflags="-s -w" -o bin/concord-cli ./cmd/concord-cli
bin/concord-cli config set --token <TOKEN> --adb true
bin/concord-cli ping
```

Settings resolve in this order: flags, environment, config file, defaults.

| Flag | Environment | Default |
|---|---|---|
| `--url` | `CONCORD_URL` | `http://127.0.0.1:19091` |
| `--token` | `CONCORD_TOKEN` | |
| `--timeout` | `CONCORD_TIMEOUT` | `15s`; slow operations wait longer unless you set it |
| `--adb` | `CONCORD_ADB=1` | off |
| `--adb-serial` | `CONCORD_ADB_SERIAL` | |
| `--json` | | off |

## MCP

Claude Code:

```sh
claude mcp add concord-surge -- /path/to/concord-cli mcp
```

Alma and other clients that take MCP JSON:

```json
{
  "mcpServers": {
    "concord-surge": {
      "command": "/path/to/concord-cli",
      "args": ["mcp"],
      "env": { "CONCORD_TOKEN": "<TOKEN>", "CONCORD_ADB": "1" }
    }
  }
}
```

Drop `env` if you ran `config set`. For Streamable HTTP, run `concord-cli mcp --http 127.0.0.1:19192` and use
`http://127.0.0.1:19192/mcp`. On loopback it asks for no authentication, so any local process can use it. On any other
address callers must send the controller token as `Authorization: Bearer` or `X-Key`. Requests from web pages that are
not on localhost are refused.

## Reaching the phone

- **USB**: with `--adb`, a refused loopback connection runs `adb forward tcp:19091 tcp:19091` and retries once.
  `concord-cli adb-forward` does it by hand.
- **LAN or Tailscale**: bind the controller to `0.0.0.0` in Concord Surge, then
  `concord-cli config set --url http://<phone-ip>:19091 --adb false`. The connection is plain HTTP, so prefer Tailscale
  on networks you do not trust. HTTP proxy variables are ignored, to keep the token off proxies.
- **Termux, on the phone itself**:

```sh
CGO_ENABLED=0 GOOS=android GOARCH=arm64 go build -trimpath -ldflags="-s -w" -o bin/concord-cli-android-arm64 ./cmd/concord-cli
adb push bin/concord-cli-android-arm64 /sdcard/Download/
# in Termux, after termux-setup-storage:
install -m 700 ~/storage/downloads/concord-cli-android-arm64 $PREFIX/bin/concord-cli
concord-cli config set --token <TOKEN>
```

  Use IP addresses in `--url` there: Android has no `resolv.conf` for the binary to resolve names with.

## Usage

```sh
concord-cli status
concord-cli match-rule api.anthropic.com --process com.android.chrome
concord-cli temp-rules add DOMAIN-SUFFIX,example.com,Proxy
concord-cli probe https://cp.cloudflare.com/generate_204 --proxy Auto
concord-cli policy-stats
concord-cli connections list --process com.android.chrome --failed-only

# Permanent active-profile rules
concord-cli rules list --keyword example --limit 200
concord-cli rules add DOMAIN-SUFFIX,example.com,Proxy
concord-cli rules add DOMAIN-SUFFIX,example.org,DIRECT --bottom
concord-cli rules remove DOMAIN-SUFFIX,example.com,Proxy
concord-cli rules replace DOMAIN-SUFFIX,example.com,Proxy MATCH,DIRECT

# MITM modules
concord-cli modules list
concord-cli modules install --url https://example.com/adblock.sgmodule --name adblock
concord-cli modules install --file ./rewrite.sgmodule
concord-cli modules enable adblock
concord-cli modules disable adblock
concord-cli modules update adblock
concord-cli modules delete adblock
```

Edit one YAML section. The content goes to stdout, the revision and any truncation warning to stderr:

```sh
concord-cli profile get-section rules --limit 100000 > rules.yaml
concord-cli profile set-section rules --revision <REV> --file rules.yaml
```

- `concord-cli help [command]` lists everything; `--file -` reads standard input.
- `--json` prints the controller's `data`; errors go to stderr as JSON.
- A command's own flag hides the global one of that name (`proxies test`, `profile add`, and `modules install` take
  `--url`; `proxies test` and `probe` take `--timeout` in milliseconds). Put global flags before the command, as in
  `concord-cli --url http://127.0.0.1:19091 profile add --url https://example.com/sub.yaml`.
- Exit codes: `0` success, `1` failure or an invalid config, `2` wrong usage.

## Development

```sh
go vet ./... && go test -v ./...
```
