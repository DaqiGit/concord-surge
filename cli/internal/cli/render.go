package cli

import (
	"fmt"
	"io"
	"strconv"
	"strings"
	"time"
)

func renderStatus(p *printer, v value) {
	profile, tun, traffic := v.get("currentProfile"), v.get("tun"), v.get("traffic")
	name := "none"
	if !profile.none() {
		name = fmt.Sprintf("%s (%s, id %s)", profile.get("label").str(), profile.get("type").str(), profile.get("id").str())
	}
	perApp := onOff(tun.get("accessControlEnable"), "on", "off")
	if tun.get("accessControlEnable").yes() {
		perApp += ", " + tun.get("accessControlMode").str()
	}
	speed, total := "", ""
	if !traffic.none() {
		speed = fmt.Sprintf("up %s/s, down %s/s", size(traffic.get("up")), size(traffic.get("down")))
		total = fmt.Sprintf("up %s, down %s", size(traffic.get("totalUp")), size(traffic.get("totalDown")))
	}
	p.fields(
		"VPN", onOff(v.get("vpnRunning"), "running", "stopped"),
		"Core", v.get("coreState").str(),
		"Mode", v.get("mode").str(),
		"Profile", name,
		"Updated", when(profile.get("updatedAt"), time.DateTime),
		"TUN", onOff(tun.get("enable"), "on", "off"),
		"Bypass LAN", tun.get("bypassPrivateRoute").str(),
		"Per-app", perApp,
		"DNS mode", v.get("dnsMode").str(),
		"MITM", onOff(v.get("mitmEnabled"), "on", "off"),
		"Speed", speed,
		"Total", total,
		"Memory", size(v.get("memoryBytes")),
		"Temp rules", v.get("tempRuleCount").str(),
		"Local IPs", v.get("localIps").str(),
		"Tailscale IPs", v.get("tailscaleIps").str(),
		"Tailscale", tailscaleSummary(v.get("tailscale")),
		"Controller", v.get("controllerVersion").str(),
	)
}

func tailscaleSummary(ts value) string {
	if ts.none() {
		return ""
	}
	if !ts.get("enabled").yes() && ts.get("ips").str() == "" {
		return "off"
	}
	parts := []string{orElse(ts.get("state").str(), "stopped")}
	if net := ts.get("tailnetName").str(); net != "" {
		parts = append(parts, net)
	}
	if total := ts.get("totalPeers"); !total.none() && total.num() > 0 {
		parts = append(parts, fmt.Sprintf("%s/%s online", ts.get("onlinePeers").str(), total.str()))
	}
	return strings.Join(parts, ", ")
}

func renderProxies(p *printer, v value) {
	groups := v.get("groups").list()
	rows := make([][]string, 0, len(groups))
	for _, g := range groups {
		rows = append(rows, []string{g.get("name").str(), g.get("type").str(), g.get("now").str(), strconv.Itoa(len(g.get("all").list()))})
	}
	if mode := v.get("mode").str(); mode != "" {
		p.line("Mode: %s\n", mode)
	}
	p.table([]string{"GROUP", "TYPE", "SELECTED", "MEMBERS"}, rows)
	nodes := v.get("nodes")
	if len(groups) != 1 && nodes.none() {
		return
	}
	for _, g := range groups {
		p.line("\n%s", g.get("name").str())
		members := [][]string{}
		for _, m := range g.get("all").list() {
			name, mark := m.str(), ""
			if name == g.get("now").str() {
				mark = "*"
			}
			n := node(nodes, name)
			members = append(members, []string{mark, name, n.get("type").str(), nodeDelay(n)})
		}
		p.table([]string{"", "MEMBER", "TYPE", "DELAY"}, members)
	}
}

func node(nodes value, name string) value {
	if n := nodes.get(name); !n.none() {
		return n
	}
	for _, n := range nodes.list() {
		if n.get("name").str() == name {
			return n
		}
	}
	return value{}
}

func nodeDelay(n value) string {
	delay := n.get("delayMs", "delay")
	if history := n.get("history").list(); delay.none() && len(history) > 0 {
		delay = history[len(history)-1].get("delay")
		if delay.num() == 0 {
			return "failed"
		}
	}
	return millis(delay)
}

func renderDelays(p *printer, v value) {
	p.fields("Target", v.get("target").str(), "URL", v.get("url").str())
	rows := [][]string{}
	for _, r := range v.get("results").list() {
		delay := millis(r.get("delayMs"))
		if !r.get("ok").yes() {
			delay = "failed"
		}
		rows = append(rows, []string{r.get("name").str(), delay})
	}
	p.table([]string{"NODE", "DELAY"}, rows)
}

func renderMatch(p *printer, v value) {
	rule := "no rule matched"
	if r := v.get("rule"); !r.none() {
		parts := []string{}
		for _, k := range []string{"type", "payload", "target"} {
			if s := r.get(k).str(); s != "" {
				parts = append(parts, s)
			}
		}
		rule = strings.Join(parts, ",")
		if i := r.get("index"); !i.none() {
			rule += "  #" + i.str()
		}
		if s := r.get("source").str(); s != "" {
			rule += "  (" + s + ")"
		}
	}
	outbound := v.get("finalOutbound").str()
	if kind := v.get("outboundKind").str(); kind != "" {
		outbound += " (" + kind + ")"
	}
	p.fields(
		"Target", fmt.Sprintf("%s port %s/%s", v.get("target").str(), v.get("port").str(), v.get("protocol").str()),
		"Mode", v.get("mode").str(),
		"Resolved", v.get("resolvedIps").str(),
		"Fake IP", v.get("fakeIp").str(),
		"Rule", rule,
		"Outbound", outbound,
	)
	if hops := v.get("hops").list(); len(hops) > 0 {
		p.line("\nPolicy chain")
		rows := [][]string{}
		for i, h := range hops {
			rows = append(rows, []string{strconv.Itoa(i + 1), h.get("name").str(), h.get("kind").str(), h.get("picked").str(), millis(h.get("delayMs")), h.get("reason").str()})
		}
		p.table([]string{"#", "NAME", "KIND", "PICKED", "DELAY", "REASON"}, rows)
	}
	for _, n := range v.get("notes").list() {
		p.line("note: %s", n.str())
	}
}

func renderTempRules(p *printer, v value) {
	rules := v.get("rules").list()
	if len(rules) == 0 {
		p.line("No temporary rules")
	}
	for i, r := range rules {
		p.line("%3d  %s", i+1, r.str())
	}
	for _, w := range v.get("warnings").list() {
		p.line("warning: %s", orElse(w.get("message").str(), w.str()))
	}
}

func renderProfileRules(p *printer, v value) {
	rules := v.get("rules").list()
	if action := v.get("action").str(); action != "" {
		p.fields("Action", action, "Rules", v.get("ruleCount").str())
	} else if !v.get("totalCount").none() || !v.get("activeCount").none() {
		summary := fmt.Sprintf("%d shown", len(rules))
		if t := v.get("totalCount"); !t.none() {
			summary = fmt.Sprintf("%d of %s rules", len(rules), t.str())
		}
		if a := v.get("activeCount"); !a.none() {
			summary += fmt.Sprintf(" (%s active)", a.str())
		}
		p.line("%s", summary)
	}
	if len(rules) == 0 {
		p.line("No rules")
	}
	for i, r := range rules {
		p.line("%3d  %s", i+1, formatRuleEntry(r))
	}
	if targets := v.get("availableTargets").list(); len(targets) > 0 {
		p.line("\nTargets: %s", v.get("availableTargets").str())
	}
	for _, w := range v.get("warnings").list() {
		p.line("warning: %s", orElse(w.get("message").str(), w.str()))
	}
}

func formatRuleEntry(r value) string {
	if _, ok := r.v.(map[string]any); !ok {
		return r.str()
	}
	if raw := r.get("raw", "text", "rule", "value").str(); raw != "" {
		return raw
	}
	parts := []string{}
	for _, k := range []string{"type", "payload", "target"} {
		if s := r.get(k).str(); s != "" {
			parts = append(parts, s)
		}
	}
	if len(parts) > 0 {
		return strings.Join(parts, ",")
	}
	return r.str()
}

func renderModules(p *printer, v value) {
	action, msg := v.get("action").str(), v.get("message").str()
	if action != "" || msg != "" {
		p.fields("Action", action, "Module", v.get("name").str(), "Message", msg)
	}
	modules := v.get("modules").list()
	if len(modules) == 0 && action != "" && !v.has("modules") {
		return
	}
	if action != "" || msg != "" {
		p.line("")
	}
	rows := make([][]string, 0, len(modules))
	for _, m := range modules {
		mark := ""
		state := "disabled"
		if m.get("enabled").yes() {
			mark = "*"
			state = "enabled"
			if m.get("inForce").yes() {
				state = "in force"
			}
		}
		if prob := m.get("problem").str(); prob != "" {
			state += ": " + prob
		}
		desc := m.get("description").str()
		if author := m.get("author").str(); author != "" {
			if desc != "" {
				desc += " (" + author + ")"
			} else {
				desc = author
			}
		}
		rows = append(rows, []string{
			mark,
			m.get("name").str(),
			state,
			desc,
			m.get("sourceUrl").str(),
		})
	}
	p.table([]string{"", "NAME", "STATE", "DESCRIPTION", "SOURCE"}, rows)
}

func renderProbe(p *printer, v value) {
	status := v.get("status").str()
	if e := v.get("error").str(); e != "" {
		status = strings.TrimSpace("failed " + v.get("errorKind").str() + ": " + e)
	}
	final := v.get("finalUrl").str()
	if final == v.get("url").str() {
		final = ""
	}
	p.fields("URL", v.get("url").str(), "Final URL", final, "Status", status, "Delay", millis(v.get("delayMs")),
		"Proxy", v.get("proxy").str(), "Chain", chain(v.get("chains")))
	if h := v.get("headers"); h.str() != "{}" && !h.none() {
		p.line("\nHeaders")
		p.nested(h, "  ")
	}
	if body := v.get("bodyPreview").str(); body != "" {
		p.line("\n%s", body)
	}
}

// chain prints a leaf-first outbound chain in traffic order, group first.
func chain(v value) string {
	items := v.list()
	names := make([]string, len(items))
	for i, item := range items {
		names[len(items)-1-i] = item.str()
	}
	return strings.Join(names, " > ")
}

func renderPolicyStats(p *printer, v value) {
	fields := []string{
		"Since", when(v.get("since"), time.DateTime),
		"Total", v.get("totalHits").str(),
		"Proxy", v.get("proxyHits").str(),
		"Direct", v.get("directHits").str(),
		"Reject", fmt.Sprintf("%s (1m: %s/min, peak: %s/min)", v.get("rejectHits").str(), v.get("rejectRecentMinute").str(), v.get("rejectPeakPerMinute").str()),
	}
	if !v.get("dnsTotalHits").none() {
		fields = append(fields,
			"DNS",
			fmt.Sprintf(
				"%s (1m: %s/min, peak: %s/min, failed: %s)",
				v.get("dnsTotalHits").str(),
				v.get("dnsRecentMinute").str(),
				v.get("dnsPeakPerMinute").str(),
				v.get("dnsFailedHits").str(),
			),
		)
	}
	p.fields(fields...)
	if storms := v.get("storms").list(); len(storms) > 0 {
		p.line("\nREJECT Storm Alerts")
		rows := make([][]string, 0, len(storms))
		for _, s := range storms {
			app := orElse(s.get("topAppPackage").str(), s.get("topApp").str())
			rows = append(rows, []string{
				s.get("policy").str(),
				s.get("severity").str(),
				s.get("recentMinuteHits").str() + "/m",
				s.get("peakPerMinute").str() + "/m",
				s.get("topHost").str(),
				app,
			})
		}
		p.table([]string{"POLICY", "SEVERITY", "1M RATE", "PEAK", "TOP HOST", "TOP APP"}, rows)
	}
	if exits := v.get("exitPolicies").list(); len(exits) > 0 {
		p.line("\nExit Policies")
		rows := make([][]string, 0, len(exits))
		for _, e := range exits {
			rows = append(rows, []string{
				e.get("name").str(),
				e.get("hits").str(),
				e.get("recentMinuteHits").str() + "/m",
				e.get("peakPerMinute").str() + "/m",
				e.get("activeCount").str(),
				size(e.get("uploadBytes")),
				size(e.get("downloadBytes")),
			})
		}
		p.table([]string{"POLICY", "HITS", "1M", "PEAK", "ACTIVE", "UP", "DOWN"}, rows)
	}
	if groups := v.get("groupPolicies").list(); len(groups) > 0 {
		p.line("\nPolicy Groups")
		rows := make([][]string, 0, len(groups))
		for _, g := range groups {
			rows = append(rows, []string{
				g.get("name").str(),
				g.get("hits").str(),
				g.get("recentMinuteHits").str() + "/m",
				g.get("peakPerMinute").str() + "/m",
				g.get("activeCount").str(),
			})
		}
		p.table([]string{"GROUP", "HITS", "1M", "PEAK", "ACTIVE"}, rows)
	}
	if targets := v.get("hotRejectTargets").list(); len(targets) > 0 {
		p.line("\nTop Rejected Hosts")
		rows := make([][]string, 0, len(targets))
		for _, t := range targets {
			rows = append(rows, []string{t.get("key").str(), t.get("policy").str(), t.get("hits").str(), t.get("recentMinuteHits").str() + "/m"})
		}
		p.table([]string{"HOST", "POLICY", "HITS", "1M"}, rows)
	}
	if apps := v.get("hotRejectApps").list(); len(apps) > 0 {
		p.line("\nTop Rejected Apps")
		rows := make([][]string, 0, len(apps))
		for _, a := range apps {
			name := orElse(a.get("packageName").str(), a.get("key").str())
			rows = append(rows, []string{name, a.get("policy").str(), a.get("hits").str(), a.get("recentMinuteHits").str() + "/m"})
		}
		p.table([]string{"APP", "POLICY", "HITS", "1M"}, rows)
	}
	if domains := v.get("hotDnsDomains").list(); len(domains) > 0 {
		p.line("\nTop DNS Domains")
		rows := make([][]string, 0, len(domains))
		for _, d := range domains {
			rows = append(rows, []string{
				d.get("domain").str(),
				d.get("hits").str(),
				d.get("recentMinuteHits").str() + "/m",
				d.get("failedHits").str(),
				d.get("cachedHits").str(),
			})
		}
		p.table([]string{"DOMAIN", "HITS", "1M", "FAILED", "CACHED"}, rows)
	}
}

func renderConnections(p *printer, v value) {
	list := v.get("connections").list()
	rows := make([][]string, 0, len(list))
	for _, c := range list {
		host := orElse(c.get("host", "sniffHost").str(), c.get("destinationIp").str())
		state := "active"
		if c.has("endedAt") || c.has("endReason") {
			state = "closed"
		}
		if f := c.get("failure", "error"); !f.none() {
			state = strings.TrimSpace("failed " + f.get("kind").str())
		}
		rows = append(rows, []string{
			c.get("id").str(), when(c.get("start"), time.TimeOnly), state, c.get("network").str(),
			host + ":" + c.get("destinationPort").str(), c.get("packageName", "process").str(),
			strings.Trim(c.get("rule").str()+","+c.get("rulePayload").str(), ","), chain(c.get("chains", "chain")),
			size(c.get("upload", "up")), size(c.get("download", "down")),
		})
	}
	p.line("%s matched, %d shown (%s active, %s closed)\n", v.get("totalMatched").str(), len(list), v.get("activeCount").str(), v.get("closedCount").str())
	p.table([]string{"ID", "START", "STATE", "NET", "DESTINATION", "APP", "RULE", "CHAIN", "UP", "DOWN"}, rows)
}

func renderLogs(p *printer, v value) {
	logs := v.get("logs").list()
	for _, l := range logs {
		p.line("%s %s %s", when(l.get("time"), "15:04:05.000"), pad(l.get("level").str(), 7), clean(l.get("text").str()))
	}
	fmt.Fprintf(p.err, "%d of %s buffered entries\n", len(logs), v.get("totalBuffered").str())
}

func renderExchanges(p *printer, v value) {
	rows := [][]string{}
	for _, e := range v.get("exchanges").list() {
		status := e.get("status").str()
		if e.get("pending").yes() {
			status = "pending"
		} else if e.get("error").str() != "" {
			status = "failed"
		}
		app := e.get("app")
		name := app.get("packageName", "process").str()
		if s, ok := app.v.(string); ok {
			name = s
		}
		rows = append(rows, []string{e.get("id").str(), e.get("method").str(), status, size(e.get("response-size", "responseSize")),
			millis(e.get("duration")), name, e.get("url").str()})
	}
	p.table([]string{"ID", "METHOD", "STATUS", "SIZE", "TIME", "APP", "URL"}, rows)
	if c := v.get("capturing"); !c.none() && !c.yes() {
		p.line("note: MITM is not capturing")
	}
}

func renderProfiles(p *printer, v value) {
	rows := [][]string{}
	for _, f := range v.get("profiles").list() {
		mark := ""
		if f.get("current").yes() {
			mark = "*"
		}
		rows = append(rows, []string{mark, f.get("id").str(), f.get("label").str(), f.get("type").str(), when(f.get("lastUpdated"), time.DateTime), f.get("ruleCount").str(), f.get("urlMasked").str()})
	}
	p.table([]string{"", "ID", "LABEL", "TYPE", "UPDATED", "RULES", "URL"}, rows)
}

func renderSections(p *printer, v value) {
	p.fields("Profile", fmt.Sprintf("%s (id %s)", v.get("label").str(), v.get("id").str()), "Type", v.get("type").str(),
		"Revision", v.get("revision").str(), "Warning", v.get("warning").str())
	rows := [][]string{}
	for _, s := range v.get("sections").list() {
		rows = append(rows, []string{s.get("name").str(), s.get("kind").str(), s.get("itemCount").str(), s.get("lineCount").str()})
	}
	p.line("")
	p.table([]string{"SECTION", "KIND", "ITEMS", "LINES"}, rows)
}

// renderSection keeps stdout to the exact content, so it can be edited and passed back.
func renderSection(p *printer, v value) {
	content := v.get("content").str()
	_, _ = io.WriteString(p.out, content)
	if content != "" && !strings.HasSuffix(content, "\n") {
		fmt.Fprintln(p.out)
	}
	notes := &printer{out: p.err, err: p.err}
	if e := v.get("exists"); !e.none() && !e.yes() {
		notes.line("section %s does not exist", v.get("section").str())
	}
	notes.line("revision: %s", v.get("revision").str())
	if v.get("truncated").yes() {
		notes.line("warning: incomplete, the section has %s lines; read the rest with --offset or --limit before using set-section", v.get("totalLines").str())
	}
}

func renderValidation(p *printer, v value) {
	p.line("%s", onOff(v.get("valid"), "valid", "invalid"))
	for _, i := range v.get("issues").list() {
		at := i.get("path").str()
		if l := i.get("line"); !l.none() {
			at = strings.TrimSpace(at + " line " + l.str())
			if c := i.get("column"); !c.none() {
				at += ":" + c.str()
			}
		}
		p.line("  %s %s: %s", i.get("severity").str(), at, i.get("message").str())
	}
}

func renderPerApp(p *printer, v value) {
	p.fields("Per-app", onOff(v.get("enable"), "on", "off"), "Mode", v.get("mode").str(),
		"Packages", strconv.Itoa(len(v.get("packages").list())), "Restarted VPN", v.get("restartedVpn").str())
	apps := v.get("installedApps")
	if apps.none() {
		for _, name := range v.get("packages").list() {
			p.line("  %s", name.str())
		}
		return
	}
	rows := [][]string{}
	for _, a := range apps.list() {
		mark, kind := "", "user"
		if a.get("selected").yes() {
			mark = "*"
		}
		if a.get("isSystem").yes() {
			kind = "system"
		}
		rows = append(rows, []string{mark, a.get("packageName").str(), a.get("label").str(), kind})
	}
	p.line("")
	p.table([]string{"", "PACKAGE", "LABEL", "KIND"}, rows)
}

func renderTailscale(p *printer, v value) {
	own := v.get("own")
	p.fields(
		"Enabled", onOff(v.get("enabled"), "on", "off"),
		"State", v.get("state").str(),
		"Tailnet", v.get("tailnetName").str(),
		"Device", own.get("name").str(),
		"MagicDNS", own.get("dnsName").str(),
		"Tailscale IPs", v.get("tailscaleIps").str(),
		"Exit node", v.get("exitNode").str(),
		"Login URL", v.get("loginUrl").str(),
		"Error", orElse(v.get("error").str(), v.get("loginError").str()),
		"Inbound TCP", v.get("effectiveInboundTcpPorts").str(),
		"Inbound UDP", v.get("effectiveInboundUdpPorts").str(),
		"MCP exposed", onOff(v.get("controllerExposed"), "yes", "no"),
		"tsnet memory", size(v.get("goMemoryBytes")),
		"Message", v.get("message").str(),
	)
	if peers := v.get("peers").list(); len(peers) > 0 {
		p.line("\nPeers (%s/%s online)", v.get("onlinePeers").str(), v.get("totalPeers").str())
		rows := make([][]string, 0, len(peers))
		for _, peer := range peers {
			mark := ""
			if peer.get("online").yes() {
				mark = "*"
			}
			role := ""
			if peer.get("isCurrentExit").yes() {
				role = "exit (active)"
			} else if peer.get("exitOption").yes() {
				role = "exit"
			} else if routes := peer.get("routes").list(); len(routes) > 0 {
				role = fmt.Sprintf("%d routes", len(routes))
			}
			rows = append(rows, []string{
				mark,
				peer.get("name").str(),
				peer.get("addrs").str(),
				peer.get("os").str(),
				role,
			})
		}
		p.table([]string{"", "NAME", "ADDRESSES", "OS", "ROLE"}, rows)
	}
}

func renderTailscaleAuth(p *printer, v value) {
	p.fields(
		"Action", v.get("action").str(),
		"State", v.get("state").str(),
		"Login URL", v.get("loginUrl").str(),
		"Tailscale IPs", v.get("tailscaleIps").str(),
		"Message", v.get("message").str(),
	)
}

func renderTailscalePing(p *printer, v value) {
	latency := ""
	if v.get("ok").yes() && !v.get("latencyMs").none() {
		latency = fmt.Sprintf("%.1f ms", v.get("latencyMs").float())
	}
	path := v.get("path").str()
	if via := v.get("via").str(); via != "" {
		path = strings.TrimSpace(path + " (" + via + ")")
	}
	p.fields(
		"Target", v.get("target").str(),
		"Address", v.get("addr").str(),
		"Peer", v.get("peerName").str(),
		"Result", onOff(v.get("ok"), "ok", "failed"),
		"Latency", latency,
		"Path", path,
		"Error", v.get("error").str(),
	)
}
