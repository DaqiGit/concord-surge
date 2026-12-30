// Package testserver is a stand-in for the Android controller, for tests only.
package testserver

import (
	"encoding/json"
	"io"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync"
	"testing"

	"concord-surge/cli/internal/client"
	"concord-surge/cli/internal/config"
)

const Token = "0123456789abcdef0123456789abcdef"

type Call struct {
	Method, Path, Query, Body string
}

type reply struct {
	status int
	body   string
}

type Server struct {
	*httptest.Server
	mu      sync.Mutex
	calls   []Call
	replies map[string]reply
}

func New(t testing.TB) *Server {
	s := &Server{replies: map[string]reply{}}
	s.Data("GET /api/v1/ping", `{"service":"concord-surge-mcp","version":"1.0.0","authRequired":true}`)
	s.Server = httptest.NewServer(http.HandlerFunc(s.serve))
	t.Cleanup(s.Close)
	return s
}

func (s *Server) serve(w http.ResponseWriter, r *http.Request) {
	body, _ := io.ReadAll(r.Body)
	w.Header().Set("Content-Type", "application/json")
	authorized := r.Header.Get("Authorization") == "Bearer "+Token || r.Header.Get("X-Key") == Token
	if r.URL.Path != "/api/v1/ping" && !authorized {
		w.WriteHeader(http.StatusUnauthorized)
		_, _ = io.WriteString(w, `{"ok":false,"error":{"code":"unauthorized","message":"Invalid or missing controller token"}}`)
		return
	}
	s.mu.Lock()
	s.calls = append(s.calls, Call{r.Method, r.URL.Path, r.URL.RawQuery, string(body)})
	rep, ok := s.replies[r.Method+" "+r.URL.Path]
	s.mu.Unlock()
	if !ok {
		rep = reply{200, `{"ok":true,"data":{}}`}
	}
	w.WriteHeader(rep.status)
	_, _ = io.WriteString(w, rep.body)
}

// Data makes route, such as "GET /api/v1/status", answer with a success envelope.
func (s *Server) Data(route, data string) { s.Raw(route, 200, `{"ok":true,"data":`+data+`}`) }

func (s *Server) Raw(route string, status int, body string) {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.replies[route] = reply{status, body}
}

// Last returns the latest authorized call and forgets all of them.
func (s *Server) Last(t testing.TB) Call {
	t.Helper()
	s.mu.Lock()
	defer s.mu.Unlock()
	if len(s.calls) == 0 {
		t.Fatal("no request reached the controller")
	}
	c := s.calls[len(s.calls)-1]
	s.calls = nil
	return c
}

func (s *Server) Count() int {
	s.mu.Lock()
	defer s.mu.Unlock()
	return len(s.calls)
}

func (s *Server) Client() *client.Client {
	return client.New(config.Config{URL: s.URL, Token: Token, Timeout: config.DefaultTimeout})
}

func SameJSON(t testing.TB, got, want string) {
	t.Helper()
	if norm(t, got) != norm(t, want) {
		t.Errorf("got  %s\nwant %s", got, want)
	}
}

func norm(t testing.TB, s string) string {
	t.Helper()
	if s == "" {
		return ""
	}
	dec := json.NewDecoder(strings.NewReader(s))
	dec.UseNumber()
	var v any
	if err := dec.Decode(&v); err != nil {
		t.Fatalf("bad JSON %q: %v", s, err)
	}
	raw, err := json.Marshal(v)
	if err != nil {
		t.Fatal(err)
	}
	return string(raw)
}
