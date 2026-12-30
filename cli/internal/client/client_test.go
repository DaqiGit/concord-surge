package client_test

import (
	"context"
	"errors"
	"net"
	"net/http"
	"net/http/httptest"
	"net/url"
	"strconv"
	"strings"
	"testing"
	"time"

	"concord-surge/cli/internal/client"
	"concord-surge/cli/internal/config"
	"concord-surge/cli/internal/testserver"
)

var status = client.Request{Method: "GET", Path: "/api/v1/status"}

func TestAuth(t *testing.T) {
	s := testserver.New(t)
	if _, err := s.Client().Do(t.Context(), status); err != nil {
		t.Fatal(err)
	}
	for _, token := range []string{"", "wrong"} {
		c := client.New(config.Config{URL: s.URL, Token: token, Timeout: time.Second})
		_, err := c.Do(t.Context(), status)
		var api *client.Error
		if !errors.As(err, &api) || api.Status != 401 || api.Code != "unauthorized" {
			t.Errorf("token %q: %v", token, err)
		}
		if !strings.Contains(err.Error(), "--token") || !strings.Contains(err.Error(), "CONCORD_TOKEN") {
			t.Errorf("no hint in %v", err)
		}
	}
}

func TestRedirectDoesNotLeakToken(t *testing.T) {
	leaked := false
	other := httptest.NewServer(http.HandlerFunc(func(http.ResponseWriter, *http.Request) { leaked = true }))
	defer other.Close()
	s := httptest.NewServer(http.RedirectHandler(other.URL, http.StatusFound))
	defer s.Close()
	c := client.New(config.Config{URL: s.URL, Token: "secret", Timeout: time.Second})
	if _, err := c.Do(t.Context(), status); err == nil || leaked {
		t.Errorf("err %v, leaked %v", err, leaked)
	}
}

func TestErrorShapes(t *testing.T) {
	s := testserver.New(t)
	for name, tc := range map[string]struct {
		status int
		body   string
		want   []string
	}{
		"issues object": {422, `{"ok":false,"error":{"code":"invalid_config","message":"bad","details":{"issues":[{"severity":"error","path":null,"line":42,"column":5,"message":"unknown policy"}]}}}`, []string{"invalid_config", "line 42, column 5: unknown policy", "nothing was saved"}},
		"issues array":  {422, `{"ok":false,"error":{"code":"invalid_config","message":"bad","details":[{"line":7,"message":"boom"}]}}`, []string{"error at line 7: boom"}},
		"other details": {409, `{"ok":false,"error":{"code":"revision_mismatch","message":"stale","details":{"current":"abc"}}}`, []string{"revision_mismatch", `{"current":"abc"}`, "read the section again"}},
		"ok false 200":  {200, `{"ok":false,"error":{"code":"x","message":"y"}}`, []string{"x: y"}},
		"no error":      {500, `{"ok":false}`, []string{"unknown_error"}},
		"not envelope":  {404, `<html>`, []string{"unexpected_response", "HTTP 404", "<html>"}},
	} {
		s.Raw("GET /api/v1/status", tc.status, tc.body)
		_, err := s.Client().Do(t.Context(), status)
		if err == nil {
			t.Errorf("%s: no error", name)
			continue
		}
		for _, w := range tc.want {
			if !strings.Contains(err.Error(), w) {
				t.Errorf("%s: %q lacks %q", name, err, w)
			}
		}
	}
}

func refusedURL(t *testing.T) string {
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer ln.Close()
	return "http://" + ln.Addr().String()
}

func TestADBForwardRetriesOnce(t *testing.T) {
	target := refusedURL(t)
	u, _ := url.Parse(target)
	calls, hits := 0, 0
	c := client.New(config.Config{URL: target, ADB: true, ADBSerial: "S1", Timeout: 5 * time.Second})
	c.Forward = func(_ context.Context, port int, serial string) error {
		calls++
		if strconv.Itoa(port) != u.Port() || serial != "S1" {
			t.Errorf("forward(%d, %q)", port, serial)
		}
		ln, err := net.Listen("tcp", u.Host)
		if err != nil {
			return err
		}
		srv := &httptest.Server{Listener: ln, Config: &http.Server{Handler: http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
			hits++
			_, _ = w.Write([]byte(`{"ok":true,"data":1}`))
		})}}
		srv.Start()
		t.Cleanup(srv.Close)
		return nil
	}
	if data, err := c.Do(t.Context(), client.Request{Method: "POST", Path: "/x"}); err != nil || string(data) != "1" {
		t.Fatalf("%s, %v", data, err)
	}
	if calls != 1 || hits != 1 {
		t.Errorf("forwarded %d times, %d hits", calls, hits)
	}
}

func TestADBForwardNotRepeatedOrMisused(t *testing.T) {
	calls := 0
	forward := func(context.Context, int, string) error { calls++; return nil }
	target := refusedURL(t)
	c := client.New(config.Config{URL: target, ADB: true, Timeout: time.Second})
	c.Forward = forward
	if _, err := c.Do(t.Context(), status); err == nil || calls != 1 {
		t.Errorf("still refused: err %v, %d forwards", err, calls)
	}
	calls = 0
	c = client.New(config.Config{URL: target, Timeout: time.Second})
	c.Forward = forward
	if _, err := c.Do(t.Context(), status); err == nil || calls != 0 || !strings.Contains(err.Error(), "--adb") {
		t.Errorf("adb off: err %v, %d forwards", err, calls)
	}
}

func TestTimeouts(t *testing.T) {
	s := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		time.Sleep(150 * time.Millisecond)
		_, _ = w.Write([]byte(`{"ok":true,"data":1}`))
	}))
	defer s.Close()
	do := func(set bool, r client.Request) error {
		_, err := client.New(config.Config{URL: s.URL, Timeout: 30 * time.Millisecond, TimeoutSet: set}).Do(t.Context(), r)
		return err
	}
	slow, budget := status, status
	slow.MinTimeout, budget.Budget = time.Second, time.Millisecond
	if err := do(true, slow); err == nil || !strings.Contains(err.Error(), "did not answer within 30ms") {
		t.Errorf("an explicit timeout must hold: %v", err)
	}
	if err := do(false, slow); err != nil {
		t.Errorf("slow operation: %v", err)
	}
	if err := do(true, budget); err != nil {
		t.Errorf("device-side budget: %v", err)
	}
}
