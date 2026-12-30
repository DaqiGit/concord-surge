package mcp_test

import (
	"bytes"
	"context"
	"encoding/json"
	"io"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"

	"concord-surge/cli/internal/mcp"
	"concord-surge/cli/internal/ops"
	"concord-surge/cli/internal/testserver"
)

type reply struct {
	ID     json.RawMessage
	Result json.RawMessage
	Error  *struct{ Code int }
}

type result struct {
	Content []struct{ Type, Text string }
	IsError bool
}

func stdio(t *testing.T, s *testserver.Server, input string) []reply {
	t.Helper()
	var out bytes.Buffer
	if err := mcp.New(s.Client()).ServeStdio(t.Context(), strings.NewReader(input), &out); err != nil {
		t.Fatal(err)
	}
	var replies []reply
	for l := range strings.Lines(out.String()) {
		var r reply
		if err := json.Unmarshal([]byte(l), &r); err != nil {
			t.Fatalf("not one JSON message per line: %q", l)
		}
		replies = append(replies, r)
	}
	return replies
}

func callTool(t *testing.T, s *testserver.Server, name, args string) result {
	t.Helper()
	r := stdio(t, s, `{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"`+name+`","arguments":`+args+`}}`)
	if len(r) != 1 || r[0].Error != nil {
		t.Fatalf("%s: %+v", name, r)
	}
	var res result
	if err := json.Unmarshal(r[0].Result, &res); err != nil || len(res.Content) != 1 || res.Content[0].Type != "text" {
		t.Fatalf("%s: %s, %v", name, r[0].Result, err)
	}
	return res
}

func TestInitialize(t *testing.T) {
	s := testserver.New(t)
	for asked, want := range map[string]string{"2024-11-05": "2024-11-05", "2025-03-26": "2025-03-26", "2025-06-18": "2025-06-18", "2099-01-01": "2025-03-26"} {
		r := stdio(t, s, `{"jsonrpc":"2.0","id":0,"method":"initialize","params":{"protocolVersion":"`+asked+`","capabilities":{}}}`)
		var got struct {
			ProtocolVersion string
			Capabilities    struct{ Tools *struct{} }
			ServerInfo      struct{ Name, Version string }
			Instructions    string
		}
		if err := json.Unmarshal(r[0].Result, &got); err != nil {
			t.Fatal(err)
		}
		if got.ProtocolVersion != want || got.Capabilities.Tools == nil || got.ServerInfo.Name != "concord-surge-cli" ||
			got.ServerInfo.Version != "1.0.0" || got.Instructions != ops.Instructions {
			t.Errorf("%s: %+v", asked, got)
		}
	}
}

func TestToolSchemas(t *testing.T) {
	r := stdio(t, testserver.New(t), `{"jsonrpc":"2.0","id":"list","method":"tools/list"}`)
	var got struct {
		Tools []struct {
			Name, Description string
			InputSchema       struct {
				Type                 string
				Properties           map[string]struct{ Type, Description string }
				Required             []string
				AdditionalProperties *bool
			}
		}
	}
	if err := json.Unmarshal(r[0].Result, &got); err != nil {
		t.Fatal(err)
	}
	if string(r[0].ID) != `"list"` || len(got.Tools) != 38 {
		t.Fatalf("id %s, %d tools", r[0].ID, len(got.Tools))
	}
	for _, tool := range got.Tools {
		in := tool.InputSchema
		if tool.Description == "" || in.Type != "object" || in.Required == nil || in.AdditionalProperties == nil || *in.AdditionalProperties {
			t.Errorf("%s: incomplete schema", tool.Name)
		}
		for name, p := range in.Properties {
			if p.Type == "" || p.Description == "" || strings.ToLower(name) != name {
				t.Errorf("%s.%s: %+v", tool.Name, name, p)
			}
		}
		for _, name := range in.Required {
			if _, ok := in.Properties[name]; !ok {
				t.Errorf("%s requires unknown %s", tool.Name, name)
			}
		}
	}
}

func TestEveryToolDispatches(t *testing.T) {
	s := testserver.New(t)
	minimal := map[string]string{
		"control_vpn": `{"action":"start"}`, "set_outbound_mode": `{"mode":"rule"}`, "select_proxy": `{"group":"G","proxy":"P"}`,
		"test_delay": `{"target":"G"}`, "match_rule": `{"target":"a.com"}`, "edit_temporary_rules": `{"action":"flush"}`,
		"dns_lookup": `{"name":"a.com"}`, "geoip_lookup": `{"ip":"1.1.1.1"}`, "http_probe": `{"url":"http://a"}`,
		"kill_connection": `{"all":true}`, "get_mitm_exchange": `{"id":"1"}`, "switch_profile": `{"id":"default"}`,
		"add_profile": `{"url":"http://a"}`, "get_profile_section": `{"section":"rules"}`,
		"replace_profile_section": `{"section":"rules","content":"rules: []","revision":"r"}`, "validate_config": `{"content":"a: 1"}`,
		"edit_per_app_proxy": `{"enable":true}`, "edit_rules": `{"action":"add","rule":"DOMAIN,a.com,Proxy"}`,
		"edit_module": `{"action":"enable","name":"adblock"}`,
		"edit_tailscale": `{"enable":true}`, "tailscale_auth": `{"action":"login"}`,
		"tailscale_ping": `{"target":"100.64.0.2"}`,
	}
	for _, o := range ops.All {
		args := minimal[o.Name]
		if args == "" {
			args = `{}`
		}
		s.Data(o.Method+" "+o.Path, `{"tool":"`+o.Name+`"}`)
		res := callTool(t, s, o.Name, args)
		if res.IsError || res.Content[0].Text != `{"tool":"`+o.Name+`"}` {
			t.Errorf("%s: %+v", o.Name, res)
		}
		if got := s.Last(t); got.Method != o.Method || got.Path != o.Path {
			t.Errorf("%s went to %+v", o.Name, got)
		}
	}
}

func TestToolErrorsAreResults(t *testing.T) {
	s := testserver.New(t)
	s.Raw("POST /api/v1/profiles/section", 422, `{"ok":false,"error":{"code":"invalid_config","message":"rejected","details":{"issues":[{"severity":"error","line":42,"message":"no such policy"}]}}}`)
	res := callTool(t, s, "replace_profile_section", `{"section":"rules","content":"x","revision":"r"}`)
	if !res.IsError || !strings.Contains(res.Content[0].Text, "line 42: no such policy") {
		t.Errorf("%+v", res)
	}
	s.Raw("POST /api/v1/profiles/section", 409, `{"ok":false,"error":{"code":"revision_mismatch","message":"stale"}}`)
	res = callTool(t, s, "replace_profile_section", `{"section":"rules","content":"x","revision":"r"}`)
	if !res.IsError || !strings.Contains(res.Content[0].Text, "revision_mismatch") {
		t.Errorf("%+v", res)
	}
	if res = callTool(t, s, "match_rule", `{"host":"x"}`); !res.IsError {
		t.Errorf("%+v", res)
	}
	s.Close()
	if res = callTool(t, s, "get_status", `{}`); !res.IsError || !strings.Contains(res.Content[0].Text, "cannot reach") {
		t.Errorf("%+v", res)
	}
}

func TestStdioFraming(t *testing.T) {
	s := testserver.New(t)
	big := strings.Repeat("é<&\u2028", 1<<20)
	arg, _ := json.Marshal(big)
	r := stdio(t, s, strings.Join([]string{
		`{"jsonrpc":"2.0","method":"notifications/initialized"}`,
		``,
		`{"jsonrpc":"2.0","id":1,"method":"ping"}`,
		`{"jsonrpc":"2.0","id":9,"result":{}}`,
		`{oops`,
		`{"jsonrpc":"2.0","id":2,"method":"nope"}`,
		`{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"nope"}}`,
		`{"jsonrpc":"2.0","id":4,"method":"tools/call","params":{"name":"validate_config","arguments":{"content":` + string(arg) + `}}}`,
		`[{"jsonrpc":"2.0","method":"notifications/x"}]`,
		`{"jsonrpc":"2.0","id":5,"method":"ping"}`,
	}, "\n"))
	want := []struct {
		id   string
		code int
	}{{"1", 0}, {"null", -32700}, {"2", -32601}, {"3", -32602}, {"4", 0}, {"5", 0}}
	if len(r) != len(want) {
		t.Fatalf("%d replies", len(r))
	}
	for i, w := range want {
		code := 0
		if r[i].Error != nil {
			code = r[i].Error.Code
		}
		if string(r[i].ID) != w.id || code != w.code {
			t.Errorf("reply %d: id %s code %d", i, r[i].ID, code)
		}
	}
	var sent struct{ Content string }
	if err := json.Unmarshal([]byte(s.Last(t).Body), &sent); err != nil || sent.Content != big {
		t.Error("the large payload was altered")
	}
}

func TestStdioStopsOnCancel(t *testing.T) {
	ctx, cancel := context.WithCancel(t.Context())
	cancel()
	in, w := io.Pipe()
	defer w.Close()
	if err := mcp.New(testserver.New(t).Client()).ServeStdio(ctx, in, io.Discard); err != nil {
		t.Fatal(err)
	}
}

func TestHTTP(t *testing.T) {
	const ping = `{"jsonrpc":"2.0","id":1,"method":"ping"}`
	s := mcp.New(testserver.New(t).Client())
	for _, tc := range []struct {
		name, method, body, token string
		header                    map[string]string
		status                    int
	}{
		{"request", "POST", ping, "", nil, 200},
		{"notification", "POST", `{"jsonrpc":"2.0","method":"notifications/initialized"}`, "", nil, 202},
		{"get", "GET", "", "", nil, 405},
		{"delete", "DELETE", "", "", nil, 405},
		{"web page", "POST", ping, "", map[string]string{"Origin": "https://evil.example"}, 403},
		{"local page", "POST", ping, "", map[string]string{"Origin": "http://localhost:6274"}, 200},
		{"bad version", "POST", ping, "", map[string]string{"MCP-Protocol-Version": "1999-01-01"}, 400},
		{"no token", "POST", ping, "t", nil, 401},
		{"bearer", "POST", ping, "t", map[string]string{"Authorization": "Bearer t"}, 200},
		{"x-key", "POST", ping, "t", map[string]string{"X-Key": "t"}, 200},
	} {
		req := httptest.NewRequest(tc.method, "/mcp", strings.NewReader(tc.body))
		for k, v := range tc.header {
			req.Header.Set(k, v)
		}
		rec := httptest.NewRecorder()
		s.Handler(tc.token).ServeHTTP(rec, req)
		if rec.Code != tc.status {
			t.Errorf("%s: %d", tc.name, rec.Code)
		}
		if rec.Code == http.StatusOK && rec.Header().Get("Content-Type") != "application/json" {
			t.Errorf("%s: %s", tc.name, rec.Header())
		}
		if rec.Code == http.StatusAccepted && rec.Body.Len() != 0 {
			t.Errorf("%s: body %q", tc.name, rec.Body)
		}
	}
}

func TestHTTPNeedsTokenOffLoopback(t *testing.T) {
	err := mcp.New(testserver.New(t).Client()).ServeHTTP(t.Context(), ":0", "", io.Discard)
	if err == nil || !strings.Contains(err.Error(), "without a token") {
		t.Errorf("%v", err)
	}
}
