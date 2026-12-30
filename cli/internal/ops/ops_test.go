package ops_test

import (
	"encoding/json"
	"slices"
	"strings"
	"testing"

	"concord-surge/cli/internal/ops"
	"concord-surge/cli/internal/testserver"
)

const (
	profileUUID = "550e8400-e29b-41d4-a716-446655440000"
	profileQ    = `"` + profileUUID + `"`
)

// mapping gives each tool every parameter it has, against the contract's REST form.
var mapping = []struct{ tool, args, method, path, query, body string }{
	{"get_status", `{}`, "GET", "status", "", ""},
	{"control_vpn", `{"action":"restart"}`, "POST", "vpn", "", `{"action":"restart"}`},
	{"set_outbound_mode", `{"mode":"global"}`, "POST", "mode", "", `{"mode":"global"}`},
	{"list_proxy_groups", `{"group":"A B","include_nodes":true}`, "GET", "proxies", "group=A+B&includeNodes=true", ""},
	{"select_proxy", `{"group":"G","proxy":"🇭🇰 HK"}`, "POST", "proxies/select", "", `{"group":"G","proxy":"🇭🇰 HK"}`},
	{"test_delay", `{"target":"G","url":"http://u","timeout_ms":900}`, "POST", "proxies/delay", "", `{"target":"G","url":"http://u","timeoutMs":900}`},
	{"match_rule", `{"target":"a.com","port":80,"protocol":"udp","process":"com.a","uid":10123,"source_ip":"1.1.1.1","source_port":5,"sni":"s","http_host":"h","user_agent":"ua","resolve":false,"explain":true}`,
		"POST", "diagnostics/match-rule", "", `{"target":"a.com","port":80,"protocol":"udp","process":"com.a","uid":10123,"sourceIp":"1.1.1.1","sourcePort":5,"sni":"s","httpHost":"h","userAgent":"ua","resolve":false,"explain":true}`},
	{"list_temporary_rules", `{}`, "GET", "diagnostics/temporary-rules", "", ""},
	{"edit_temporary_rules", `{"action":"set-policy","rule":"R","policy":"P"}`, "POST", "diagnostics/temporary-rules", "", `{"action":"set-policy","rule":"R","policy":"P"}`},
	{"edit_temporary_rules", `{"action":"replace","rules":["A","B"]}`, "POST", "diagnostics/temporary-rules", "", `{"action":"replace","rules":["A","B"]}`},
	{"dns_lookup", `{"name":"a.com","qtype":"ALL"}`, "POST", "diagnostics/dns", "", `{"name":"a.com","qtype":"ALL"}`},
	{"flush_dns_cache", `{"flush_fake_ip":true}`, "POST", "diagnostics/dns/flush", "", `{"flushFakeIp":true}`},
	{"geoip_lookup", `{"ip":"1.1.1.1"}`, "POST", "diagnostics/geoip", "", `{"ip":"1.1.1.1"}`},
	{"http_probe", `{"url":"http://u","proxy":"P","method":"HEAD","headers":{"K":"V"},"timeout_ms":100,"follow_redirects":true}`,
		"POST", "diagnostics/probe", "", `{"url":"http://u","proxy":"P","method":"HEAD","headers":{"K":"V"},"timeoutMs":100,"followRedirects":true}`},
	{"get_policy_stats", `{"include_details":false}`, "GET", "diagnostics/policy-stats", "includeDetails=false", ""},
	{"list_connections", `{"state":"closed","keyword":"k","process":"p","rule":"r","chain":"c","failed_only":true,"limit":5}`,
		"GET", "connections", "chain=c&failedOnly=true&keyword=k&limit=5&process=p&rule=r&state=closed", ""},
	{"kill_connection", `{"id":7}`, "POST", "connections/close", "", `{"id":"7"}`},
	{"kill_connection", `{"all":false,"keyword":"k","process":"p"}`, "POST", "connections/close", "", `{"all":false,"keyword":"k","process":"p"}`},
	{"get_logs", `{"level":"error","keyword":"k","limit":9}`, "GET", "logs", "keyword=k&level=error&limit=9", ""},
	{"list_mitm_exchanges", `{"host":"h","method":"GET","status":"5xx","keyword":"k","app":"a","limit":3}`, "GET", "mitm/exchanges", "app=a&host=h&keyword=k&limit=3&method=GET&status=5xx", ""},
	{"get_mitm_exchange", `{"id":"12","include_body":true}`, "GET", "mitm/exchange", "id=12&includeBody=true", ""},
	{"list_profiles", `{}`, "GET", "profiles", "", ""},
	{"switch_profile", `{"id":"default"}`, "POST", "profiles/select", "", `{"id":"default"}`},
	{"update_profile", `{"id":` + profileQ + `}`, "POST", "profiles/update", "", `{"id":` + profileQ + `}`},
	{"add_profile", `{"label":"L","url":"http://u","activate":true}`, "POST", "profiles/add", "", `{"label":"L","url":"http://u","activate":true}`},
	{"add_profile", `{"content":"mode: rule"}`, "POST", "profiles/add", "", `{"content":"mode: rule"}`},
	{"reload_profile", `{}`, "POST", "profiles/reload", "", `{}`},
	{"list_profile_sections", `{"id":` + profileQ + `}`, "GET", "profiles/sections", "id=" + profileUUID, ""},
	{"get_profile_section", `{"id":` + profileQ + `,"section":"rules","offset_line":400,"limit_lines":50}`, "GET", "profiles/section", "id=" + profileUUID + "&limitLines=50&offsetLine=400&section=rules", ""},
	{"replace_profile_section", `{"id":` + profileQ + `,"section":"rules","content":"","revision":"r"}`, "POST", "profiles/section", "", `{"id":` + profileQ + `,"section":"rules","content":"","revision":"r"}`},
	{"validate_config", `{"content":"a: 1"}`, "POST", "profiles/validate", "", `{"content":"a: 1"}`},
	{"get_per_app_proxy", `{"list_apps":true,"query":"q","include_system":true,"limit":4}`, "GET", "android/per-app", "includeSystem=true&limit=4&listApps=true&query=q", ""},
	{"edit_per_app_proxy", `{"enable":false,"mode":"rejectSelected","action":"add","packages":["com.a"]}`, "POST", "android/per-app", "", `{"enable":false,"mode":"rejectSelected","action":"add","packages":["com.a"]}`},
	{"list_rules", `{"keyword":"example","limit":100}`, "GET", "rules", "keyword=example&limit=100", ""},
	{"edit_rules", `{"action":"add","rule":"DOMAIN-SUFFIX,example.com,Proxy","at_top":false}`, "POST", "rules", "", `{"action":"add","rule":"DOMAIN-SUFFIX,example.com,Proxy","atTop":false}`},
	{"edit_rules", `{"action":"remove","rule":"DOMAIN-SUFFIX,example.com,Proxy"}`, "POST", "rules", "", `{"action":"remove","rule":"DOMAIN-SUFFIX,example.com,Proxy"}`},
	{"edit_rules", `{"action":"replace","rules":["DOMAIN,a.com,Proxy","MATCH,DIRECT"]}`, "POST", "rules", "", `{"action":"replace","rules":["DOMAIN,a.com,Proxy","MATCH,DIRECT"]}`},
	{"list_modules", `{}`, "GET", "mitm/modules", "", ""},
	{"edit_module", `{"action":"enable","name":"adblock"}`, "POST", "mitm/modules", "", `{"action":"enable","name":"adblock"}`},
	{"edit_module", `{"action":"disable","name":"adblock"}`, "POST", "mitm/modules", "", `{"action":"disable","name":"adblock"}`},
	{"edit_module", `{"action":"install_url","url":"https://example.com/a.sgmodule","name":"adblock"}`, "POST", "mitm/modules", "", `{"action":"install_url","url":"https://example.com/a.sgmodule","name":"adblock"}`},
	{"edit_module", `{"action":"install_text","content":"#!name=test","name":"test"}`, "POST", "mitm/modules", "", `{"action":"install_text","content":"#!name=test","name":"test"}`},
	{"edit_module", `{"action":"update","name":"adblock"}`, "POST", "mitm/modules", "", `{"action":"update","name":"adblock"}`},
	{"edit_module", `{"action":"delete","name":"adblock"}`, "POST", "mitm/modules", "", `{"action":"delete","name":"adblock"}`},
	{"get_tailscale_status", `{"include_peers":false,"online_only":true}`, "GET", "tailscale", "includePeers=false&onlineOnly=true", ""},
	{"edit_tailscale", `{"enable":true,"hostname":"mi10","auth_key":"tskey-auth-1","control_url":"https://hs.test","ephemeral":false,"accept_routes":true,"exit_node":"100.64.0.2","exit_node_allow_lan_access":true,"dialer_proxy":"Proxy","expose_controller_port":true,"inbound_tcp_ports":[22,8080],"inbound_udp_ports":[5353]}`,
		"POST", "tailscale", "", `{"enable":true,"hostname":"mi10","authKey":"tskey-auth-1","controlUrl":"https://hs.test","ephemeral":false,"acceptRoutes":true,"exitNode":"100.64.0.2","exitNodeAllowLanAccess":true,"dialerProxy":"Proxy","exposeControllerPort":true,"inboundTcpPorts":[22,8080],"inboundUdpPorts":[5353]}`},
	{"tailscale_auth", `{"action":"login"}`, "POST", "tailscale/auth", "", `{"action":"login"}`},
	{"tailscale_ping", `{"target":"100.64.0.2","timeout_ms":3000}`, "POST", "tailscale/ping", "", `{"target":"100.64.0.2","timeoutMs":3000}`},
}

func TestEveryToolMapsToItsEndpoint(t *testing.T) {
	s := testserver.New(t)
	used := map[string]bool{}
	for _, m := range mapping {
		args, err := ops.DecodeArgs(json.RawMessage(m.args))
		if err != nil {
			t.Fatal(err)
		}
		for name := range args {
			used[m.tool+"."+name] = true
		}
		used[m.tool] = true
		if _, err := ops.Find(m.tool).Call(t.Context(), s.Client(), args); err != nil {
			t.Errorf("%s: %v", m.tool, err)
			continue
		}
		got := s.Last(t)
		if got.Method != m.method || got.Path != "/api/v1/"+m.path || got.Query != m.query {
			t.Errorf("%s: %s %s?%s", m.tool, got.Method, got.Path, got.Query)
		}
		testserver.SameJSON(t, got.Body, m.body)
	}
	for _, o := range ops.All {
		if !used[o.Name] {
			t.Errorf("%s is not covered", o.Name)
		}
		for _, p := range o.Params {
			if !used[o.Name+"."+p.Name] {
				t.Errorf("%s.%s is not covered", o.Name, p.Name)
			}
		}
	}
}

func TestToolSetMatchesContract(t *testing.T) {
	want := strings.Fields(`get_status control_vpn set_outbound_mode list_proxy_groups select_proxy test_delay match_rule
		list_temporary_rules edit_temporary_rules dns_lookup flush_dns_cache geoip_lookup http_probe get_policy_stats list_connections
		kill_connection get_logs list_mitm_exchanges get_mitm_exchange list_profiles switch_profile update_profile
		add_profile reload_profile list_profile_sections get_profile_section replace_profile_section validate_config
		get_per_app_proxy edit_per_app_proxy list_rules edit_rules list_modules edit_module
		get_tailscale_status edit_tailscale tailscale_auth tailscale_ping`)
	var got []string
	for _, o := range ops.All {
		got = append(got, o.Name)
	}
	if len(got) != 38 || !slices.Equal(got, want) {
		t.Errorf("tools (%d): %v", len(got), got)
	}
}

func TestBadArgumentsNeverReachTheDevice(t *testing.T) {
	s := testserver.New(t)
	for _, tc := range []struct{ tool, args, want string }{
		{"match_rule", `{}`, `"target"`},
		{"match_rule", `{"target":" "}`, "non-empty"},
		{"match_rule", `{"target":"a","sourceIp":"1"}`, "source_ip"},
		{"match_rule", `{"target":"a","port":70000}`, "65535"},
		{"match_rule", `{"target":"a","port":1.5}`, "integer"},
		{"control_vpn", `{"action":"explode"}`, "restart"},
		{"get_status", `{"x":1}`, "no arguments"},
		{"edit_temporary_rules", `{"action":"add"}`, "needs rule"},
		{"edit_temporary_rules", `{"action":"replace"}`, "needs rules"},
		{"edit_temporary_rules", `{"action":"flush","rule":"R"}`, "does not take"},
		{"kill_connection", `{}`, "say what to close"},
		{"kill_connection", `{"all":false}`, "say what to close"},
		{"kill_connection", `{"all":true,"keyword":"k"}`, "only one"},
		{"add_profile", `{"url":"u","content":"c"}`, "exactly one"},
		{"add_profile", `{"label":"L"}`, "exactly one"},
		{"replace_profile_section", `{"section":"rules","content":""}`, `"revision"`},
		{"replace_profile_section", `{"section":"rules","revision":"r"}`, `"content"`},
		{"switch_profile", `{"id":123}`, "a string"},
		{"switch_profile", `{"id":" "}`, "non-empty"},
		{"edit_per_app_proxy", `{}`, "give enable"},
		{"edit_per_app_proxy", `{"packages":["a"]}`, "go together"},
		{"http_probe", `{"url":"u","headers":{"a":1}}`, "string values"},
		{"list_rules", `{"limit":0}`, "between 1 and 2000"},
		{"list_rules", `{"limit":2001}`, "between 1 and 2000"},
		{"edit_rules", `{"action":"add"}`, "needs rule"},
		{"edit_rules", `{"action":"add","rule":"R","rules":["R"]}`, "does not take"},
		{"edit_rules", `{"action":"remove"}`, "needs rule"},
		{"edit_rules", `{"action":"remove","rule":"R","at_top":false}`, "does not take"},
		{"edit_rules", `{"action":"replace"}`, "needs rules"},
		{"edit_rules", `{"action":"replace","rules":["R"],"at_top":true}`, "does not take"},
		{"list_modules", `{"x":1}`, "no arguments"},
		{"edit_module", `{"action":"enable"}`, "needs name"},
		{"edit_module", `{"action":"disable"}`, "needs name"},
		{"edit_module", `{"action":"update"}`, "needs name"},
		{"edit_module", `{"action":"delete"}`, "needs name"},
		{"edit_module", `{"action":"enable","name":"m","url":"http://u"}`, "does not take"},
		{"edit_module", `{"action":"install_url"}`, "needs url"},
		{"edit_module", `{"action":"install_url","url":"http://u","content":"c"}`, "does not take"},
		{"edit_module", `{"action":"install_text"}`, "needs content"},
		{"edit_module", `{"action":"install_text","content":"c","url":"http://u"}`, "does not take"},
		{"edit_tailscale", `{}`, "give at least one"},
		{"edit_tailscale", `{"inbound_tcp_ports":[1]}`, "reserved"},
		{"edit_tailscale", `{"inbound_udp_ports":[70000]}`, "between 1 and 65535"},
		{"tailscale_auth", `{"action":"reset"}`, "logout"},
		{"tailscale_ping", `{}`, `"target"`},
		{"tailscale_ping", `{"target":"100.64.0.2","timeout_ms":100}`, "between 500 and 30000"},
	} {
		args, err := ops.DecodeArgs(json.RawMessage(tc.args))
		if err == nil {
			_, err = ops.Find(tc.tool).Call(t.Context(), s.Client(), args)
		}
		if err == nil || !strings.Contains(err.Error(), tc.want) {
			t.Errorf("%s %s: %v", tc.tool, tc.args, err)
		}
	}
	if s.Count() != 0 {
		t.Errorf("%d requests were sent", s.Count())
	}
}
