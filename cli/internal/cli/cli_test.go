package cli

import (
	"bytes"
	"context"
	"flag"
	"os"
	"path/filepath"
	"strings"
	"testing"

	"concord-surge/cli/internal/ops"
	"concord-surge/cli/internal/testserver"
)

type env struct {
	*testserver.Server
	config string
	vars   map[string]string
}

func newEnv(t *testing.T) *env {
	s := testserver.New(t)
	return &env{s, filepath.Join(t.TempDir(), "concord-cli", "config.json"), map[string]string{"CONCORD_URL": s.URL, "CONCORD_TOKEN": testserver.Token}}
}

func (e *env) run(t *testing.T, stdin string, args ...string) (code int, out, errOut string) {
	t.Helper()
	var o, r bytes.Buffer
	a := New(strings.NewReader(stdin), &o, &r)
	a.Getenv = func(k string) string { return e.vars[k] }
	a.ConfigPath = func() (string, error) { return e.config, nil }
	a.Forward = func(_ context.Context, port int, serial string) error {
		if port != 19091 || serial != "S1" {
			t.Errorf("forward(%d, %q)", port, serial)
		}
		return nil
	}
	code = a.Run(t.Context(), args)
	return code, o.String(), r.String()
}

func contains(t *testing.T, s string, parts ...string) {
	t.Helper()
	for _, p := range parts {
		if !strings.Contains(s, p) {
			t.Errorf("missing %q in:\n%s", p, s)
		}
	}
}

func TestCommandRequests(t *testing.T) {
	e := newEnv(t)
	file := filepath.Join(t.TempDir(), "f")
	if err := os.WriteFile(file, []byte("#!name=mod\n"), 0o600); err != nil {
		t.Fatal(err)
	}
	for _, tc := range []struct{ args, path, query, body string }{
		{"status", "status", "", ""},
		{"vpn toggle", "vpn", "", `{"action":"toggle"}`},
		{"mode direct", "mode", "", `{"mode":"direct"}`},
		{"proxies list --group G --nodes", "proxies", "group=G&includeNodes=true", ""},
		{"proxies select G P", "proxies/select", "", `{"group":"G","proxy":"P"}`},
		{"proxies test G --url http://u --timeout 700", "proxies/delay", "", `{"target":"G","url":"http://u","timeoutMs":700}`},
		{"match-rule a.com --explain --process com.a --uid 1 --port 80 --protocol udp --source-ip 1.1.1.1 --source-port 2 --sni s --http-host h --user-agent u --no-resolve", "diagnostics/match-rule", "",
			`{"target":"a.com","explain":true,"process":"com.a","uid":1,"port":80,"protocol":"udp","sourceIp":"1.1.1.1","sourcePort":2,"sni":"s","httpHost":"h","userAgent":"u","resolve":false}`},
		{"match-rule --no-explain a.com", "diagnostics/match-rule", "", `{"target":"a.com","explain":false}`},
		{"temp-rules list", "diagnostics/temporary-rules", "", ""},
		{"temp-rules add DOMAIN,a,P", "diagnostics/temporary-rules", "", `{"action":"add","rule":"DOMAIN,a,P"}`},
		{"temp-rules remove R", "diagnostics/temporary-rules", "", `{"action":"remove","rule":"R"}`},
		{"temp-rules set-policy R P", "diagnostics/temporary-rules", "", `{"action":"set-policy","rule":"R","policy":"P"}`},
		{"temp-rules replace A B", "diagnostics/temporary-rules", "", `{"action":"replace","rules":["A","B"]}`},
		{"temp-rules flush", "diagnostics/temporary-rules", "", `{"action":"flush"}`},
		{"rules list --keyword example --limit 50", "rules", "keyword=example&limit=50", ""},
		{"rules add DOMAIN,a,P", "rules", "", `{"action":"add","rule":"DOMAIN,a,P","atTop":true}`},
		{"rules add DOMAIN,a,P --bottom", "rules", "", `{"action":"add","rule":"DOMAIN,a,P","atTop":false}`},
		{"rules remove DOMAIN,a,P", "rules", "", `{"action":"remove","rule":"DOMAIN,a,P"}`},
		{"rules replace A B", "rules", "", `{"action":"replace","rules":["A","B"]}`},
		{"dns lookup a.com --type aaaa", "diagnostics/dns", "", `{"name":"a.com","qtype":"AAAA"}`},
		{"dns flush --fake-ip", "diagnostics/dns/flush", "", `{"flushFakeIp":true}`},
		{"geoip 1.1.1.1", "diagnostics/geoip", "", `{"ip":"1.1.1.1"}`},
		{"probe http://u --proxy P --method HEAD --header A:b:c --header D:e --timeout 9 --follow-redirects", "diagnostics/probe", "",
			`{"url":"http://u","proxy":"P","method":"HEAD","headers":{"A":"b:c","D":"e"},"timeoutMs":9,"followRedirects":true}`},
		{"policy-stats --no-details", "diagnostics/policy-stats", "includeDetails=false", ""},
		{"connections list --state all --keyword k --process p --rule r --chain c --failed-only --limit 3", "connections", "chain=c&failedOnly=true&keyword=k&limit=3&process=p&rule=r&state=all", ""},
		{"connections kill 12", "connections/close", "", `{"id":"12"}`},
		{"connections kill --all", "connections/close", "", `{"all":true}`},
		{"connections kill --keyword k --process p", "connections/close", "", `{"keyword":"k","process":"p"}`},
		{"logs --level error --keyword k --limit 2", "logs", "keyword=k&level=error&limit=2", ""},
		{"mitm list --host h --method M --status 4xx --keyword k --app a --limit 2", "mitm/exchanges", "app=a&host=h&keyword=k&limit=2&method=M&status=4xx", ""},
		{"mitm show 5 --body", "mitm/exchange", "id=5&includeBody=true", ""},
		{"modules list", "mitm/modules", "", ""},
		{"modules enable adblock", "mitm/modules", "", `{"action":"enable","name":"adblock"}`},
		{"modules disable adblock", "mitm/modules", "", `{"action":"disable","name":"adblock"}`},
		{"modules install --url https://example.com/a.sgmodule --name adblock", "mitm/modules", "", `{"action":"install_url","url":"https://example.com/a.sgmodule","name":"adblock"}`},
		{"modules install --file " + file + " --name mod", "mitm/modules", "", `{"action":"install_text","content":"#!name=mod\n","name":"mod"}`},
		{"modules install --content #!name=inline", "mitm/modules", "", `{"action":"install_text","content":"#!name=inline"}`},
		{"modules install --file -", "mitm/modules", "", `{"action":"install_text","content":"from stdin"}`},
		{"modules update adblock", "mitm/modules", "", `{"action":"update","name":"adblock"}`},
		{"modules delete adblock", "mitm/modules", "", `{"action":"delete","name":"adblock"}`},
		{"profile list", "profiles", "", ""},
		{"profile switch default", "profiles/select", "", `{"id":"default"}`},
		{"profile update", "profiles/update", "", `{}`},
		{"profile update prof-1", "profiles/update", "", `{"id":"prof-1"}`},
		{"profile add --label L --url http://sub --activate", "profiles/add", "", `{"label":"L","url":"http://sub","activate":true}`},
		{"profile add --file " + file, "profiles/add", "", `{"content":"#!name=mod\n"}`},
		{"profile reload", "profiles/reload", "", `{}`},
		{"profile sections prof-1", "profiles/sections", "id=prof-1", ""},
		{"profile get-section rules --id prof-1 --offset 1 --limit 2", "profiles/section", "id=prof-1&limitLines=2&offsetLine=1&section=rules", ""},
		{"profile set-section rules --revision r --content c --id prof-1", "profiles/section", "", `{"section":"rules","revision":"r","content":"c","id":"prof-1"}`},
		{"profile set-section rules --revision r --file -", "profiles/section", "", `{"section":"rules","revision":"r","content":"from stdin"}`},
		{"profile set-section rules --revision r --empty", "profiles/section", "", `{"section":"rules","revision":"r","content":""}`},
		{"per-app show", "android/per-app", "", ""},
		{"per-app apps --query q --system --limit 2", "android/per-app", "includeSystem=true&limit=2&listApps=true&query=q", ""},
		{"per-app enable", "android/per-app", "", `{"enable":true}`},
		{"per-app disable", "android/per-app", "", `{"enable":false}`},
		{"per-app mode rejectSelected", "android/per-app", "", `{"mode":"rejectSelected"}`},
		{"per-app add a b", "android/per-app", "", `{"action":"add","packages":["a","b"]}`},
		{"per-app remove a", "android/per-app", "", `{"action":"remove","packages":["a"]}`},
		{"per-app replace a", "android/per-app", "", `{"action":"replace","packages":["a"]}`},
		{"tailscale status --no-peers --online-only", "tailscale", "includePeers=false&onlineOnly=true", ""},
		{"tailscale enable", "tailscale", "", `{"enable":true}`},
		{"tailscale disable", "tailscale", "", `{"enable":false}`},
		{"tailscale set --hostname phone --auth-key k --control-url https://hs.test --ephemeral=true --accept-routes=true --exit-node 100.64.0.2 --exit-node-lan=false --dialer-proxy Proxy --expose-controller=true --inbound-tcp 22,8080 --inbound-udp 5353",
			"tailscale", "", `{"hostname":"phone","authKey":"k","controlUrl":"https://hs.test","ephemeral":true,"acceptRoutes":true,"exitNode":"100.64.0.2","exitNodeAllowLanAccess":false,"dialerProxy":"Proxy","exposeControllerPort":true,"inboundTcpPorts":[22,8080],"inboundUdpPorts":[5353]}`},
		{"tailscale login", "tailscale/auth", "", `{"action":"login"}`},
		{"tailscale logout", "tailscale/auth", "", `{"action":"logout"}`},
		{"tailscale ping 100.64.0.2 --timeout 3000", "tailscale/ping", "", `{"target":"100.64.0.2","timeoutMs":3000}`},
	} {
		if code, _, errOut := e.run(t, "from stdin", strings.Fields(tc.args)...); code != 0 {
			t.Errorf("%s: exit %d: %s", tc.args, code, errOut)
			continue
		}
		got := e.Last(t)
		if got.Path != "/api/v1/"+tc.path || got.Query != tc.query {
			t.Errorf("%s: %s?%s", tc.args, got.Path, got.Query)
		}
		testserver.SameJSON(t, got.Body, tc.body)
	}
}

func TestCommandsReachEveryToolParameter(t *testing.T) {
	reached := map[string]bool{}
	for i := range commands {
		c := &commands[i]
		if c.op == "" {
			continue
		}
		op := ops.Find(c.op)
		if op == nil {
			t.Fatalf("%s: unknown operation %s", c.name, c.op)
		}
		b := &binder{fs: flag.NewFlagSet("", flag.ContinueOnError), app: New(strings.NewReader("x"), nil, nil), args: ops.Args{}}
		if c.flags != nil {
			c.flags(b)
		}
		b.fs.VisitAll(func(f *flag.Flag) {
			if !strings.Contains(c.synopsis, "--"+f.Name) {
				t.Errorf("%s: --%s is undocumented", c.name, f.Name)
			}
			for _, v := range []string{"1", "true", "a:b", `{"a":1}`} {
				clear(b.args)
				if f.Value.Set(v) == nil {
					break
				}
			}
			for name := range b.args {
				reached[c.op+"."+name] = true
			}
		})
		for name := range c.fixed {
			reached[c.op+"."+name] = true
		}
		for _, name := range strings.Fields(c.pos) {
			reached[c.op+"."+strings.TrimRight(name, "?.")] = true
		}
		reached[c.op] = true
	}
	for _, o := range ops.All {
		if !reached[o.Name] {
			t.Errorf("no command for %s", o.Name)
		}
		for _, p := range o.Params {
			if !reached[o.Name+"."+p.Name] {
				t.Errorf("no command sets %s.%s", o.Name, p.Name)
			}
		}
	}
}

func TestHumanOutput(t *testing.T) {
	e := newEnv(t)
	e.Data("GET /api/v1/status", `{"vpnRunning":true,"coreState":"running","mode":"rule","currentProfile":{"id":"default","label":"Home","type":"url"},"tun":{"enable":true,"accessControlEnable":true,"accessControlMode":"acceptSelected"},"traffic":{"up":10,"down":2048,"totalUp":0,"totalDown":1048576},"memoryBytes":52428800,"tempRuleCount":2,"localIps":["192.168.1.2"],"tailscaleIps":["100.64.0.1"],"tailscale":{"enabled":true,"state":"running","tailnetName":"example.com","onlinePeers":2,"totalPeers":3}}`)
	_, out, _ := e.run(t, "", "status")
	contains(t, out, "running", "Home (url, id default)", "on, acceptSelected", "down 2.0 KiB/s", "50.0 MiB", "192.168.1.2", "100.64.0.1", "running, example.com, 2/3 online")

	e.Data("GET /api/v1/tailscale", `{"enabled":true,"state":"running","tailnetName":"example.com","tailscaleIps":["100.64.0.1"],"own":{"name":"mi10","dnsName":"mi10.example.com"},"onlinePeers":1,"totalPeers":1,"effectiveInboundTcpPorts":[19091],"controllerExposed":true,"peers":[{"name":"mac","addrs":["100.64.0.2"],"os":"macOS","online":true,"exitOption":true,"isCurrentExit":false}]}`)
	_, out, _ = e.run(t, "", "tailscale", "status")
	contains(t, out, "example.com", "100.64.0.1", "19091", "mac", "100.64.0.2", "exit")

	e.Data("POST /api/v1/tailscale/ping", `{"target":"mac","addr":"100.64.0.2","peerName":"mac","ok":true,"latencyMs":12.4,"path":"direct","via":"1.2.3.4:41641"}`)
	_, out, _ = e.run(t, "", "tailscale", "ping", "mac")
	contains(t, out, "12.4 ms", "direct (1.2.3.4:41641)")

	e.Data("POST /api/v1/diagnostics/match-rule", `{"target":"api.anthropic.com","port":443,"protocol":"tcp","mode":"rule","resolvedIps":["160.79.104.10"],"fakeIp":null,"matched":true,"rule":{"type":"DOMAIN-SUFFIX","payload":"anthropic.com","target":"AI","index":12,"source":"temporary"},"finalOutbound":"US-01","outboundKind":"vless","chains":["US-01","AI"],"hops":[{"name":"AI","kind":"select","picked":"US-01","delayMs":null,"reason":"selected"},{"name":"US-01","kind":"vless","picked":null,"delayMs":138,"reason":"leaf outbound"}],"notes":["n1"]}`)
	_, out, _ = e.run(t, "", "match-rule", "api.anthropic.com", "--explain")
	contains(t, out, "DOMAIN-SUFFIX,anthropic.com,AI  #12  (temporary)", "US-01 (vless)", "138 ms", "leaf outbound", "note: n1")

	e.Data("POST /api/v1/diagnostics/temporary-rules", `{"rules":["DOMAIN,a,P"],"count":1,"warnings":["w1"]}`)
	_, out, _ = e.run(t, "", "temp-rules", "add", "DOMAIN,a,P")
	contains(t, out, "1  DOMAIN,a,P", "warning: w1")

	e.Data("GET /api/v1/rules", `{"rules":["DOMAIN-SUFFIX,example.com,Proxy","MATCH,DIRECT"],"totalCount":10,"activeCount":10,"availableTargets":["Proxy","DIRECT","REJECT"]}`)
	_, out, _ = e.run(t, "", "rules", "list")
	contains(t, out, "2 of 10 rules (10 active)", "1  DOMAIN-SUFFIX,example.com,Proxy", "2  MATCH,DIRECT", "Targets: Proxy, DIRECT, REJECT")

	e.Data("POST /api/v1/rules", `{"action":"add","ruleCount":3,"rules":["DOMAIN,a.com,Proxy"],"warnings":[{"code":"dup","level":"warning","message":"duplicate rule"}]}`)
	_, out, _ = e.run(t, "", "rules", "add", "DOMAIN,a.com,Proxy")
	contains(t, out, "Action:  add", "Rules:   3", "1  DOMAIN,a.com,Proxy", "warning: duplicate rule")

	e.Data("GET /api/v1/mitm/modules", `{"modules":[{"name":"adblock","enabled":true,"inForce":true,"sourceUrl":"https://example.com/ad.sgmodule","description":"Block ads","author":"alice","problem":""},{"name":"broken","enabled":true,"inForce":false,"sourceUrl":"","description":"Bad mod","author":"","problem":"syntax error"}]}`)
	_, out, _ = e.run(t, "", "modules", "list")
	contains(t, out, "adblock", "in force", "Block ads (alice)", "https://example.com/ad.sgmodule", "broken", "enabled: syntax error")

	e.Data("POST /api/v1/mitm/modules", `{"action":"enable","name":"adblock","message":"Enabled adblock","modules":[{"name":"adblock","enabled":true,"inForce":true,"sourceUrl":"","description":"Block ads","author":"","problem":""}]}`)
	_, out, _ = e.run(t, "", "modules", "enable", "adblock")
	contains(t, out, "Action:   enable", "Module:   adblock", "Message:  Enabled adblock", "in force")

	e.Data("GET /api/v1/android/per-app", `{"enable":true,"mode":"acceptSelected","packages":["com.a"],"installedApps":[{"packageName":"com.a","label":"微信","isSystem":false,"selected":true}]}`)
	_, out, _ = e.run(t, "", "per-app", "apps")
	contains(t, out, "acceptSelected", "*  com.a    微信   user")

	e.Data("GET /api/v1/connections", `{"totalMatched":9,"activeCount":4,"closedCount":5,"connections":[{"id":3,"start":1700000000000,"network":"tcp","host":"a.com","destinationPort":443,"packageName":"com.a","rule":"MATCH","rulePayload":"","chains":["US-01","AI"],"upload":1,"download":2048},{"id":4,"endReason":null,"endedAt":null}]}`)
	_, out, _ = e.run(t, "", "connections", "list")
	contains(t, out, "9 matched, 2 shown", "  active  ", "  closed  ", "a.com:443", "AI > US-01", "2.0 KiB")

	e.Data("GET /api/v1/logs", `{"totalBuffered":7,"logs":[{"time":1700000000000,"level":"info","text":"evil\u001b[2J\u202e"}]}`)
	_, out, _ = e.run(t, "", "logs")
	contains(t, out, "evil[2J")
	if strings.ContainsAny(out, "\x1b\u202e") {
		t.Errorf("control characters reached the terminal: %q", out)
	}

	e.Data("GET /api/v1/diagnostics/policy-stats", `{"since":"2026-01-01T00:00:00Z","totalHits":100,"proxyHits":60,"directHits":30,"rejectHits":10,"rejectRecentMinute":5,"rejectPeakPerMinute":12,"dnsTotalHits":88,"dnsRecentMinute":42,"dnsPeakPerMinute":75,"dnsFailedHits":19,"hasDnsStorm":true,"hotDnsDomains":[{"domain":"spam.ad.test","hits":50,"recentMinuteHits":30,"failedHits":18,"cachedHits":4}]}`)
	_, out, _ = e.run(t, "", "policy-stats")
	contains(t, out, "DNS:", "88 (1m: 42/min, peak: 75/min, failed: 19)", "Top DNS Domains", "spam.ad.test", "30/m")
}

func TestSectionRoundTrip(t *testing.T) {
	e := newEnv(t)
	e.Data("GET /api/v1/profiles/section", `{"id":"default","section":"rules","revision":"abc","exists":true,"content":"rules:\n  - MATCH,P\n","totalLines":900,"truncated":true}`)
	code, out, errOut := e.run(t, "", "profile", "get-section", "rules")
	if code != 0 || out != "rules:\n  - MATCH,P\n" {
		t.Errorf("exit %d, stdout %q", code, out)
	}
	contains(t, errOut, "revision: abc", "incomplete", "900")

	e.Raw("POST /api/v1/profiles/section", 409, `{"ok":false,"error":{"code":"revision_mismatch","message":"stale"}}`)
	code, _, errOut = e.run(t, "", "profile", "set-section", "rules", "--revision", "old", "--content", "x")
	contains(t, errOut, "revision_mismatch", "HTTP 409")
	if code != exitFailure {
		t.Errorf("exit %d", code)
	}
	e.Raw("POST /api/v1/profiles/section", 422, `{"ok":false,"error":{"code":"invalid_config","message":"bad","details":{"issues":[{"line":42,"column":5,"message":"unknown policy"}]}}}`)
	_, _, errOut = e.run(t, "", "profile", "set-section", "rules", "--revision", "r", "--content", "x")
	contains(t, errOut, "line 42, column 5: unknown policy")
	_, _, errOut = e.run(t, "", "--json", "profile", "set-section", "rules", "--revision", "r", "--content", "x")
	contains(t, errOut, `"code":"invalid_config"`, `"line":42`)
}

func TestJSONOutputIsExact(t *testing.T) {
	e := newEnv(t)
	e.Data("GET /api/v1/profiles", `{"currentProfileId":"550e8400-e29b-41d4-a716-446655440000","url":"a&b<c>"}`)
	for _, args := range [][]string{{"--json", "profile", "list"}, {"profile", "list", "--json"}} {
		_, out, _ := e.run(t, "", args...)
		contains(t, out, "550e8400-e29b-41d4-a716-446655440000", "a&b<c>")
		testserver.SameJSON(t, out, `{"currentProfileId":"550e8400-e29b-41d4-a716-446655440000","url":"a&b<c>"}`)
	}
}

func TestUsageErrorsSendNothing(t *testing.T) {
	e := newEnv(t)
	empty := filepath.Join(t.TempDir(), "empty")
	if err := os.WriteFile(empty, nil, 0o600); err != nil {
		t.Fatal(err)
	}
	for _, args := range []string{
		"", "nope", "profile", "rules", "modules", "vpn", "vpn explode", "status extra", "status --nope",
		"proxies select G", "temp-rules replace", "rules add", "rules remove", "rules replace",
		"modules enable", "modules disable", "modules update", "modules delete",
		"modules install", "modules install --url http://a --content x",
		"connections kill", "connections kill 1 --all", "profile set-section rules --revision r",
		"profile set-section rules --content c", "profile set-section rules --revision r --file " + empty,
		"profile set-section rules --revision r --content c --empty", "profile validate",
		"per-app add", "logs --limit many", "config set",
	} {
		if code, _, errOut := e.run(t, "", strings.Fields(args)...); code != exitUsage || errOut == "" {
			t.Errorf("%q: exit %d, %q", args, code, errOut)
		}
	}
	if e.Count() != 0 {
		t.Errorf("%d requests were sent", e.Count())
	}
}

func TestValidateExitCode(t *testing.T) {
	e := newEnv(t)
	e.Data("POST /api/v1/profiles/validate", `{"valid":false,"issues":[{"severity":"error","path":null,"line":4,"column":2,"message":"boom"}]}`)
	code, out, _ := e.run(t, "", "profile", "validate", "--content", "x")
	contains(t, out, "invalid", "error line 4:2: boom")
	if code != exitFailure {
		t.Errorf("exit %d", code)
	}
	e.Data("POST /api/v1/profiles/validate", `{"valid":true,"issues":[]}`)
	if code, _, _ = e.run(t, "", "profile", "validate", "--content", "x"); code != 0 {
		t.Errorf("exit %d", code)
	}
}

func TestConfigCommands(t *testing.T) {
	e := newEnv(t)
	url := e.vars["CONCORD_URL"]
	e.vars = map[string]string{}
	if code, _, errOut := e.run(t, "", "config", "set", "--url", url, "--token", testserver.Token, "--adb", "true", "--adb-serial", "S1"); code != 0 {
		t.Fatal(errOut)
	}
	if code, _, errOut := e.run(t, "", "config", "set", "--adb", "false"); code != 0 {
		t.Fatal(errOut)
	}
	info, err := os.Stat(e.config)
	if err != nil || info.Mode().Perm() != 0o600 {
		t.Fatalf("%v, %v", info, err)
	}
	_, out, _ := e.run(t, "", "config", "show")
	contains(t, out, url, "0123************************cdef", "false", "S1")
	_, out, _ = e.run(t, "", "config", "show", "--show-token")
	contains(t, out, testserver.Token)
	code, out, errOut := e.run(t, "", "ping")
	contains(t, out, "concord-surge-mcp 1.0.0", "accepted")
	if code != 0 {
		t.Error(errOut)
	}
	if code, _, errOut = e.run(t, "", "ping", "--token", "wrong"); code != exitFailure {
		t.Errorf("exit %d", code)
	}
	contains(t, errOut, "unauthorized")
	if code, _, errOut = e.run(t, "", "adb-forward"); code != 0 {
		t.Error(errOut)
	}
	code, out, errOut = e.run(t, "", "version")
	if code != 0 || errOut != "" || strings.TrimSpace(out) != "concord-cli 1.0.0" {
		t.Errorf("version: code=%d out=%q err=%q", code, out, errOut)
	}
}

func TestMCPOverStdio(t *testing.T) {
	e := newEnv(t)
	code, out, errOut := e.run(t, `{"jsonrpc":"2.0","method":"notifications/initialized"}`+"\n"+`{"jsonrpc":"2.0","id":1,"method":"ping"}`+"\n", "mcp")
	if code != 0 || errOut != "" || out != `{"jsonrpc":"2.0","id":1,"result":{}}`+"\n" {
		t.Errorf("exit %d, out %q, err %q", code, out, errOut)
	}
}
