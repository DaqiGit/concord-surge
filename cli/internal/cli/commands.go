package cli

import (
	"context"
	"fmt"
	"io"
	"strconv"
	"strings"

	"concord-surge/cli/internal/client"
	"concord-surge/cli/internal/config"
	"concord-surge/cli/internal/mcp"
	"concord-surge/cli/internal/ops"
)

type command struct {
	name string
	// pos names the parameters positionals fill: "a" required, "a?" optional, "a..." one or more.
	pos      string
	synopsis string
	help     string
	op       string
	fixed    ops.Args
	flags    func(*binder)
	check    func(*binder) error
	render   func(*printer, value)
	local    func(context.Context, *binder) error
}

func (c *command) usage() string { return strings.TrimSpace(c.name + " " + c.synopsis) }

func (c *command) bindPositionals(b *binder, pos []string) error {
	bad := func(problem string) error {
		return usagef("%s\nusage: concord-cli %s", problem, c.usage())
	}
	for _, field := range strings.Fields(c.pos) {
		name, variadic := strings.CutSuffix(field, "...")
		name, optional := strings.CutSuffix(name, "?")
		if len(pos) == 0 {
			if optional {
				return nil
			}
			return bad("missing <" + name + ">")
		}
		if variadic {
			b.args[name] = pos
			return nil
		}
		b.args[name] = pos[0]
		pos = pos[1:]
	}
	if len(pos) > 0 {
		return bad(fmt.Sprintf("unexpected argument %q", pos[0]))
	}
	return nil
}

func findCommand(args []string) (*command, []string) {
	for n := min(2, len(args)); n > 0; n-- {
		name := strings.Join(args[:n], " ")
		for i := range commands {
			if commands[i].name == name {
				return &commands[i], args[n:]
			}
		}
	}
	return nil, args[1:]
}

func isGroup(name string) bool {
	for i := range commands {
		if strings.HasPrefix(commands[i].name, name+" ") {
			return true
		}
	}
	return false
}

func idFlag(b *binder) { b.str("id", "id") }

var commands []command

func init() {
	commands = []command{
		{name: "status", help: "Show VPN, core, profile and traffic state", op: "get_status", render: renderStatus},
		{name: "vpn", pos: "action", synopsis: "<start|stop|restart|toggle>", help: "Control the VPN", op: "control_vpn"},
		{name: "mode", pos: "mode", synopsis: "<rule|global|direct>", help: "Set the outbound mode", op: "set_outbound_mode"},

		{name: "proxies list", synopsis: "[--group G] [--nodes]", help: "List policy groups", op: "list_proxy_groups", render: renderProxies,
			flags: func(b *binder) { b.str("group", "group"); b.boolean("nodes", "include_nodes", true) }},
		{name: "proxies select", pos: "group proxy", synopsis: "<group> <proxy>", help: "Select a group member", op: "select_proxy"},
		{name: "proxies test", pos: "target", synopsis: "<target> [--url U] [--timeout MS]", help: "Test the delay of a node or group", op: "test_delay", render: renderDelays,
			flags: func(b *binder) { b.str("url", "url"); b.integer("timeout", "timeout_ms") }},

		{name: "match-rule", pos: "target", synopsis: "<target> [--explain] [--no-explain] [--process PKG] [--uid UID] [--port P] [--protocol tcp|udp] [--source-ip IP] [--source-port P] [--sni SNI] [--http-host H] [--user-agent UA] [--no-resolve]",
			help: "Show which rule and outbound a destination gets", op: "match_rule", render: renderMatch,
			flags: func(b *binder) {
				b.boolean("explain", "explain", true)
				b.boolean("no-explain", "explain", false)
				b.str("process", "process")
				b.integer("uid", "uid")
				b.integer("port", "port")
				b.str("protocol", "protocol")
				b.str("source-ip", "source_ip")
				b.integer("source-port", "source_port")
				b.str("sni", "sni")
				b.str("http-host", "http_host")
				b.str("user-agent", "user_agent")
				b.boolean("no-resolve", "resolve", false)
			}},

		{name: "temp-rules list", help: "List temporary rules", op: "list_temporary_rules", render: renderTempRules},
		{name: "temp-rules add", pos: "rule", synopsis: "<rule>", help: "Add a rule ahead of all others", op: "edit_temporary_rules", fixed: ops.Args{"action": "add"}, render: renderTempRules},
		{name: "temp-rules remove", pos: "rule", synopsis: "<rule>", help: "Remove a rule by its text", op: "edit_temporary_rules", fixed: ops.Args{"action": "remove"}, render: renderTempRules},
		{name: "temp-rules set-policy", pos: "rule policy", synopsis: "<rule> <policy>", help: "Change a rule's policy", op: "edit_temporary_rules", fixed: ops.Args{"action": "set-policy"}, render: renderTempRules},
		{name: "temp-rules replace", pos: "rules...", synopsis: "<rule>...", help: "Replace the whole list", op: "edit_temporary_rules", fixed: ops.Args{"action": "replace"}, render: renderTempRules},
		{name: "temp-rules flush", help: "Remove every temporary rule", op: "edit_temporary_rules", fixed: ops.Args{"action": "flush"}, render: renderTempRules},

		{name: "rules list", synopsis: "[--keyword K] [--limit 200]", help: "List active profile routing rules", op: "list_rules", render: renderProfileRules,
			flags: func(b *binder) { b.str("keyword", "keyword"); b.integer("limit", "limit") }},
		{name: "rules add", pos: "rule", synopsis: "<rule> [--bottom]", help: "Add a permanent rule to the active profile", op: "edit_rules", fixed: ops.Args{"action": "add", "at_top": true}, render: renderProfileRules,
			flags: func(b *binder) { b.boolean("bottom", "at_top", false) }},
		{name: "rules remove", pos: "rule", synopsis: "<rule>", help: "Remove a rule from the active profile", op: "edit_rules", fixed: ops.Args{"action": "remove"}, render: renderProfileRules},
		{name: "rules replace", pos: "rules...", synopsis: "<rule>...", help: "Replace the active profile's rule list", op: "edit_rules", fixed: ops.Args{"action": "replace"}, render: renderProfileRules},

		{name: "dns lookup", pos: "name", synopsis: "<name> [--type A|AAAA|ALL]", help: "Resolve a name through Concord Surge", op: "dns_lookup",
			flags: func(b *binder) {
				b.fs.Func("type", "", func(s string) error {
					b.args["qtype"] = strings.ToUpper(s)
					return nil
				})
			}},
		{name: "dns flush", synopsis: "[--fake-ip]", help: "Clear the DNS cache", op: "flush_dns_cache",
			flags: func(b *binder) { b.boolean("fake-ip", "flush_fake_ip", true) }},
		{name: "geoip", pos: "ip", synopsis: "<ip>", help: "Look up country and ASN", op: "geoip_lookup"},
		{name: "probe", pos: "url", synopsis: "<url> [--proxy P] [--method GET] [--header K:V]... [--timeout MS] [--follow-redirects]", help: "Send an HTTP request from the device", op: "http_probe", render: renderProbe,
			flags: func(b *binder) {
				b.str("proxy", "proxy")
				b.str("method", "method")
				b.header("header", "headers")
				b.integer("timeout", "timeout_ms")
				b.boolean("follow-redirects", "follow_redirects", true)
			}},

		{name: "policy-stats", synopsis: "[--no-details]", help: "Show per-policy hit counts and REJECT storm alerts", op: "get_policy_stats", render: renderPolicyStats,
			flags: func(b *binder) { b.boolean("no-details", "include_details", false) }},

		{name: "connections list", synopsis: "[--state active|closed|all] [--keyword K] [--process PKG] [--rule R] [--chain C] [--failed-only] [--limit 50]", help: "List connections", op: "list_connections", render: renderConnections,
			flags: func(b *binder) {
				b.str("state", "state")
				b.str("keyword", "keyword")
				b.str("process", "process")
				b.str("rule", "rule")
				b.str("chain", "chain")
				b.boolean("failed-only", "failed_only", true)
				b.integer("limit", "limit")
			}},
		{name: "connections kill", pos: "id?", synopsis: "[<id>] [--all] [--keyword K] [--process PKG]", help: "Close connections", op: "kill_connection",
			flags: func(b *binder) {
				b.boolean("all", "all", true)
				b.str("keyword", "keyword")
				b.str("process", "process")
			}},
		{name: "logs", synopsis: "[--level debug|info|warning|error] [--keyword K] [--limit 100]", help: "Show recent core logs", op: "get_logs", render: renderLogs,
			flags: func(b *binder) { b.str("level", "level"); b.str("keyword", "keyword"); b.integer("limit", "limit") }},

		{name: "mitm list", synopsis: "[--host H] [--method M] [--status S] [--keyword K] [--app PKG] [--limit 32]", help: "List captured HTTP exchanges", op: "list_mitm_exchanges", render: renderExchanges,
			flags: func(b *binder) {
				b.str("host", "host")
				b.str("method", "method")
				b.str("status", "status")
				b.str("keyword", "keyword")
				b.str("app", "app")
				b.integer("limit", "limit")
			}},
		{name: "mitm show", pos: "id", synopsis: "<id> [--body]", help: "Show one captured exchange", op: "get_mitm_exchange",
			flags: func(b *binder) { b.boolean("body", "include_body", true) }},

		{name: "modules list", help: "List installed MITM modules", op: "list_modules", render: renderModules},
		{name: "modules enable", pos: "name", synopsis: "<name>", help: "Enable a MITM module", op: "edit_module", fixed: ops.Args{"action": "enable"}, render: renderModules},
		{name: "modules disable", pos: "name", synopsis: "<name>", help: "Disable a MITM module", op: "edit_module", fixed: ops.Args{"action": "disable"}, render: renderModules},
		{name: "modules install", synopsis: "(--url U | --file F | --content C) [--name N]", help: "Install a MITM module from a URL, file, or text", op: "edit_module", render: renderModules,
			flags: func(b *binder) {
				b.str("url", "url")
				b.text("content", "content")
				b.str("name", "name")
			},
			check: func(b *binder) error {
				_, hasURL := b.args["url"]
				_, hasContent := b.args["content"]
				if hasURL == hasContent {
					return usagef("give exactly one of --url, --file, or --content\nusage: concord-cli modules install (--url U | --file F | --content C) [--name N]")
				}
				if hasURL {
					b.args["action"] = "install_url"
				} else {
					b.args["action"] = "install_text"
				}
				return nil
			}},
		{name: "modules update", pos: "name", synopsis: "<name>", help: "Update a MITM module from its source URL", op: "edit_module", fixed: ops.Args{"action": "update"}, render: renderModules},
		{name: "modules delete", pos: "name", synopsis: "<name>", help: "Delete a MITM module", op: "edit_module", fixed: ops.Args{"action": "delete"}, render: renderModules},

		{name: "profile list", help: "List profiles", op: "list_profiles", render: renderProfiles},
		{name: "profile switch", pos: "id", synopsis: "<id>", help: "Switch to another profile", op: "switch_profile"},
		{name: "profile update", pos: "id?", synopsis: "[<id>]", help: "Download a subscription again", op: "update_profile"},
		{name: "profile add", synopsis: "[--label L] (--url U | --file F | --content C) [--activate]", help: "Add a profile", op: "add_profile",
			flags: func(b *binder) {
				b.str("label", "label")
				b.str("url", "url")
				b.text("content", "content")
				b.boolean("activate", "activate", true)
			}},
		{name: "profile reload", help: "Re-apply the current profile", op: "reload_profile"},
		{name: "profile sections", pos: "id?", synopsis: "[<id>]", help: "List a profile's YAML sections", op: "list_profile_sections", render: renderSections},
		{name: "profile get-section", pos: "section", synopsis: "<section> [--id ID] [--offset 0] [--limit 400]", help: "Print one section; its revision goes to stderr", op: "get_profile_section", render: renderSection,
			flags: func(b *binder) { idFlag(b); b.integer("offset", "offset_line"); b.integer("limit", "limit_lines") }},
		{name: "profile set-section", pos: "section", synopsis: "<section> --revision REV (--file F | --content C | --empty) [--id ID]", help: "Replace, create or (--empty) delete a section", op: "replace_profile_section",
			flags: func(b *binder) {
				idFlag(b)
				b.str("revision", "revision")
				b.text("content", "content")
				b.fs.BoolFunc("empty", "", func(s string) error {
					if _, dup := b.args["content"]; dup {
						return fmt.Errorf("--empty cannot be combined with content")
					}
					if on, err := strconv.ParseBool(s); err != nil || !on {
						return err
					}
					b.args["content"] = ""
					return nil
				})
			},
			check: func(b *binder) error {
				if _, ok := b.args["content"]; !ok {
					return usagef("give --file, --content, or --empty to delete the section")
				}
				return nil
			}},
		{name: "profile validate", synopsis: "(--file F | --content C)", help: "Check a config without saving it", op: "validate_config", render: renderValidation,
			flags: func(b *binder) { b.text("content", "content") }},

		{name: "per-app show", help: "Show per-app proxy settings", op: "get_per_app_proxy", render: renderPerApp},
		{name: "per-app apps", synopsis: "[--query Q] [--system] [--limit 100]", help: "List installed apps", op: "get_per_app_proxy", fixed: ops.Args{"list_apps": true}, render: renderPerApp,
			flags: func(b *binder) {
				b.str("query", "query")
				b.boolean("system", "include_system", true)
				b.integer("limit", "limit")
			}},
		{name: "per-app enable", help: "Turn per-app proxy on", op: "edit_per_app_proxy", fixed: ops.Args{"enable": true}, render: renderPerApp},
		{name: "per-app disable", help: "Turn per-app proxy off", op: "edit_per_app_proxy", fixed: ops.Args{"enable": false}, render: renderPerApp},
		{name: "per-app mode", pos: "mode", synopsis: "<acceptSelected|rejectSelected>", help: "Set what the chosen apps mean", op: "edit_per_app_proxy", render: renderPerApp},
		{name: "per-app add", pos: "packages...", synopsis: "<pkg>...", help: "Choose more apps", op: "edit_per_app_proxy", fixed: ops.Args{"action": "add"}, render: renderPerApp},
		{name: "per-app remove", pos: "packages...", synopsis: "<pkg>...", help: "Drop chosen apps", op: "edit_per_app_proxy", fixed: ops.Args{"action": "remove"}, render: renderPerApp},
		{name: "per-app replace", pos: "packages...", synopsis: "<pkg>...", help: "Replace the chosen apps", op: "edit_per_app_proxy", fixed: ops.Args{"action": "replace"}, render: renderPerApp},

		{name: "tailscale status", synopsis: "[--no-peers] [--online-only]", help: "Show built-in Tailscale state, IPs, and peers", op: "get_tailscale_status", render: renderTailscale,
			flags: func(b *binder) {
				b.boolean("no-peers", "include_peers", false)
				b.boolean("online-only", "online_only", true)
			}},
		{name: "tailscale enable", help: "Enable built-in Tailscale", op: "edit_tailscale", fixed: ops.Args{"enable": true}, render: renderTailscale},
		{name: "tailscale disable", help: "Disable built-in Tailscale", op: "edit_tailscale", fixed: ops.Args{"enable": false}, render: renderTailscale},
		{name: "tailscale set", synopsis: "[--hostname H] [--auth-key K] [--control-url U] [--ephemeral true|false] [--accept-routes true|false] [--exit-node N] [--exit-node-lan true|false] [--dialer-proxy P] [--expose-controller true|false] [--inbound-tcp 22,8080] [--inbound-udp 5353]",
			help: "Update built-in Tailscale settings", op: "edit_tailscale", render: renderTailscale,
			flags: func(b *binder) {
				b.str("hostname", "hostname")
				b.str("auth-key", "auth_key")
				b.str("control-url", "control_url")
				b.boolean("ephemeral", "ephemeral", true)
				b.boolean("accept-routes", "accept_routes", true)
				b.str("exit-node", "exit_node")
				b.boolean("exit-node-lan", "exit_node_allow_lan_access", true)
				b.str("dialer-proxy", "dialer_proxy")
				b.boolean("expose-controller", "expose_controller_port", true)
				b.intList("inbound-tcp", "inbound_tcp_ports")
				b.intList("inbound-udp", "inbound_udp_ports")
			}},
		{name: "tailscale login", help: "Request interactive Tailscale browser login URL", op: "tailscale_auth", fixed: ops.Args{"action": "login"}, render: renderTailscaleAuth},
		{name: "tailscale logout", help: "Log out of the current tailnet", op: "tailscale_auth", fixed: ops.Args{"action": "logout"}, render: renderTailscaleAuth},
		{name: "tailscale ping", pos: "target", synopsis: "<ip|name> [--timeout MS]", help: "Ping a Tailscale peer", op: "tailscale_ping", render: renderTailscalePing,
			flags: func(b *binder) { b.integer("timeout", "timeout_ms") }},

		{name: "mcp", synopsis: "[--http ADDR]", help: "Serve the same operations as MCP tools, on stdio or HTTP", local: serveMCP,
			flags: func(b *binder) { b.str("http", "http") }},
		{name: "ping", help: "Check connectivity and the token", local: ping},
		{name: "config set", synopsis: "[--url URL] [--token TOKEN] [--adb true|false] [--adb-serial SERIAL] [--timeout 15s]", help: "Save connection settings", local: configSet,
			flags: func(b *binder) { b.str("adb", "adb") }},
		{name: "config show", synopsis: "[--show-token]", help: "Show the effective settings", local: configShow,
			flags: func(b *binder) { b.boolean("show-token", "show_token", true) }},
		{name: "adb-forward", synopsis: "[--port 19091] [--serial S]", help: "Forward the controller port over USB", local: adbForward,
			flags: func(b *binder) { b.integer("port", "port"); b.str("serial", "serial") }},
		{name: "version", help: "Print the version", local: func(_ context.Context, b *binder) error {
			_, err := fmt.Fprintln(b.app.Out, "concord-cli", mcp.ServerVersion)
			return err
		}},
	}
}

func (a *App) help(w io.Writer, only string) {
	if only == "" {
		fmt.Fprint(w, "concord-cli controls and diagnoses Concord Surge on Android.\n\n")
	}
	fmt.Fprint(w, "Usage: concord-cli [global flags] <command> [flags]\n\n")
	for i := range commands {
		c := &commands[i]
		if only == "" || c.name == only || strings.HasPrefix(c.name, only+" ") {
			fmt.Fprintf(w, "  %s\n        %s\n", c.usage(), c.help)
		}
	}
	fmt.Fprint(w, `
Global flags (a command's own flag of the same name wins after the command):
  --url URL          controller address, CONCORD_URL (default http://127.0.0.1:19091)
  --token TOKEN      controller token, CONCORD_TOKEN
  --timeout 15s      request timeout, CONCORD_TIMEOUT
  --adb              run adb forward when a loopback URL refuses, CONCORD_ADB=1
  --adb-serial S     adb device, CONCORD_ADB_SERIAL
  --json             print the raw JSON result
A --file of - reads standard input.
`)
}

func ping(ctx context.Context, b *binder) error {
	c, err := b.app.client()
	if err != nil {
		return err
	}
	hello, err := c.Do(ctx, client.Request{Method: "GET", Path: "/api/v1/ping"})
	if err != nil {
		return err
	}
	status, err := ops.Find("get_status").Call(ctx, c, nil)
	if err != nil {
		return fmt.Errorf("the controller answers, but the authenticated status call failed: %w", err)
	}
	if b.app.json {
		return b.app.printJSON(map[string]any{"ping": hello, "status": status})
	}
	h, err := decode(hello)
	if err != nil {
		return err
	}
	s, err := decode(status)
	if err != nil {
		return err
	}
	p := &printer{out: b.app.Out, err: b.app.Err}
	p.fields("Service", h.get("service").str()+" "+h.get("version").str(), "Token", "accepted", "VPN", onOff(s.get("vpnRunning"), "running", "stopped"))
	return nil
}

func configSet(_ context.Context, b *binder) error {
	set := b.app.flags
	if v, ok := b.args["adb"].(string); ok {
		on, err := strconv.ParseBool(v)
		if err != nil {
			return usagef("--adb: want true or false, got %q", v)
		}
		set.ADB = &on
	}
	if set == (config.File{}) {
		return usagef("nothing to set; give --url, --token, --adb, --adb-serial or --timeout")
	}
	path, err := b.app.ConfigPath()
	if err != nil {
		return err
	}
	f, err := config.Load(path)
	if err != nil {
		return err
	}
	if set.URL != "" {
		if f.URL, err = config.NormalizeURL(set.URL); err != nil {
			return usagef("%v", err)
		}
	}
	if set.Timeout != "" {
		if _, err := config.ParseTimeout(set.Timeout); err != nil {
			return usagef("%v", err)
		}
		f.Timeout = set.Timeout
	}
	if set.Token != "" {
		f.Token = set.Token
	}
	if set.ADB != nil {
		f.ADB = set.ADB
	}
	if set.ADBSerial != "" {
		f.ADBSerial = set.ADBSerial
	}
	if err := config.Save(path, f); err != nil {
		return err
	}
	if b.app.json {
		return b.app.printJSON(map[string]any{"path": path})
	}
	_, err = fmt.Fprintln(b.app.Out, "Saved", path)
	return err
}

func configShow(_ context.Context, b *binder) error {
	cfg, err := b.app.config()
	if err != nil {
		return err
	}
	path, err := b.app.ConfigPath()
	if err != nil {
		return err
	}
	token := cfg.Token
	if show, _ := b.args["show_token"].(bool); !show {
		token = config.Redact(token)
	}
	if b.app.json {
		return b.app.printJSON(map[string]any{"path": path, "url": cfg.URL, "token": token,
			"timeout": cfg.Timeout.String(), "adb": cfg.ADB, "adbSerial": cfg.ADBSerial})
	}
	p := &printer{out: b.app.Out, err: b.app.Err}
	p.fields("File", path, "URL", cfg.URL, "Token", orElse(token, "(not set)"), "Timeout", cfg.Timeout.String(),
		"ADB", strconv.FormatBool(cfg.ADB), "ADB serial", cfg.ADBSerial)
	return nil
}

func adbForward(ctx context.Context, b *binder) error {
	cfg, err := b.app.config()
	if err != nil {
		return err
	}
	port := int64(config.DefaultPort)
	if v, ok := b.args["port"].(int64); ok {
		port = v
	}
	if port < 1 || port > 65535 {
		return usagef("--port must be between 1 and 65535")
	}
	serial := cfg.ADBSerial
	if v, ok := b.args["serial"].(string); ok {
		serial = v
	}
	ctx, cancel := context.WithTimeout(ctx, cfg.Timeout)
	defer cancel()
	if err := b.app.Forward(ctx, int(port), serial); err != nil {
		return err
	}
	if b.app.json {
		return b.app.printJSON(map[string]any{"port": port, "serial": serial})
	}
	_, err = fmt.Fprintf(b.app.Out, "Forwarding 127.0.0.1:%d to the device\n", port)
	return err
}
