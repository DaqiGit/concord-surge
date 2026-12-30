// Package client talks to the Concord Surge Android controller's /api/v1 REST API.
package client

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/url"
	"os/exec"
	"strconv"
	"strings"
	"syscall"
	"time"

	"concord-surge/cli/internal/config"
)

const maxResponse = 64 << 20

// Error is a failure reported by the controller.
type Error struct {
	Status  int             `json:"status"`
	Code    string          `json:"code"`
	Message string          `json:"message"`
	Details json.RawMessage `json:"details,omitempty"`
}

func (e *Error) Error() string {
	s := fmt.Sprintf("%s: %s (HTTP %d)", e.Code, e.Message, e.Status)
	if d := formatDetails(e.Details); d != "" {
		s += "\n" + d
	}
	if h := hints[e.Code]; h != "" {
		s += "\nhint: " + h
	}
	return s
}

var hints = map[string]string{
	"unauthorized":         "set the token shown in Concord Surge's controller settings with --token, CONCORD_TOKEN or `concord-cli config set --token`",
	"revision_mismatch":    "the profile changed since it was read; read the section again, reapply the edit and pass the new revision",
	"invalid_config":       "nothing was saved; fix the reported lines and retry with the same revision",
	"vpn_consent_required": "open Concord Surge on the device once and accept the Android VPN prompt, then retry",
}

type issue struct {
	Severity string  `json:"severity"`
	Path     *string `json:"path"`
	Line     *int    `json:"line"`
	Column   *int    `json:"column"`
	Message  string  `json:"message"`
}

func (i issue) String() string {
	var b strings.Builder
	if i.Severity == "" {
		i.Severity = "error"
	}
	b.WriteString(i.Severity)
	if i.Line != nil {
		fmt.Fprintf(&b, " at line %d", *i.Line)
		if i.Column != nil {
			fmt.Fprintf(&b, ", column %d", *i.Column)
		}
	}
	if i.Path != nil && *i.Path != "" {
		b.WriteString(" in " + *i.Path)
	}
	return b.String() + ": " + i.Message
}

// The contract leaves details open, so known issue shapes are listed and anything else is shown raw.
func formatDetails(raw json.RawMessage) string {
	raw = bytes.TrimSpace(raw)
	if len(raw) == 0 || string(raw) == "null" {
		return ""
	}
	var wrapped struct {
		Issues []issue `json:"issues"`
	}
	var list []issue
	var one issue
	switch {
	case json.Unmarshal(raw, &wrapped) == nil && len(wrapped.Issues) > 0:
		list = wrapped.Issues
	case json.Unmarshal(raw, &list) == nil && len(list) > 0:
	case json.Unmarshal(raw, &one) == nil && one.Message != "":
		list = []issue{one}
	}
	lines := make([]string, 0, len(list))
	for _, i := range list {
		if i.Message == "" {
			return "details: " + string(raw)
		}
		lines = append(lines, "  "+i.String())
	}
	if len(lines) == 0 {
		return "details: " + string(raw)
	}
	return strings.Join(lines, "\n")
}

type Client struct {
	cfg  config.Config
	http *http.Client
	// Forward runs `adb forward`; tests replace it.
	Forward func(ctx context.Context, port int, serial string) error
}

func New(cfg config.Config) *Client {
	return &Client{
		cfg: cfg,
		http: &http.Client{
			// A proxy or redirect would hand the controller token to another host.
			Transport: &http.Transport{Proxy: nil, IdleConnTimeout: 30 * time.Second},
			CheckRedirect: func(*http.Request, []*http.Request) error {
				return http.ErrUseLastResponse
			},
		},
		Forward: ADBForward,
	}
}

type Request struct {
	Method string
	Path   string
	Query  url.Values
	Body   any
	// MinTimeout widens the default timeout for operations known to be slow.
	MinTimeout time.Duration
	// Budget is time the device was asked to spend; it always extends the timeout.
	Budget time.Duration
}

func (c *Client) timeout(r Request) time.Duration {
	t := c.cfg.Timeout
	if !c.cfg.TimeoutSet {
		t = max(t, r.MinTimeout)
	}
	if r.Budget > 0 {
		t = max(t, r.Budget+5*time.Second)
	}
	return t
}

func (c *Client) Do(ctx context.Context, r Request) (json.RawMessage, error) {
	var body []byte
	if r.Method != http.MethodGet {
		b := r.Body
		if b == nil {
			b = struct{}{}
		}
		var err error
		if body, err = json.Marshal(b); err != nil {
			return nil, err
		}
	}
	limit := c.timeout(r)
	data, err := c.once(ctx, r, body, limit)
	if err != nil && c.canForward(err) {
		port := c.port()
		fctx, cancel := context.WithTimeout(ctx, limit)
		defer cancel()
		if ferr := c.Forward(fctx, port, c.cfg.ADBSerial); ferr != nil {
			return nil, fmt.Errorf("%s refused the connection and adb forward failed: %w", c.cfg.URL, ferr)
		}
		data, err = c.once(ctx, r, body, limit)
	}
	if err != nil {
		return nil, c.explain(err, limit)
	}
	return data, nil
}

// A refused connection never delivered the request, so repeating it is safe for writes too.
func (c *Client) canForward(err error) bool {
	if !c.cfg.ADB || !errors.Is(err, syscall.ECONNREFUSED) {
		return false
	}
	u, perr := url.Parse(c.cfg.URL)
	return perr == nil && config.IsLoopback(u.Hostname())
}

func (c *Client) port() int {
	u, err := url.Parse(c.cfg.URL)
	if err != nil {
		return config.DefaultPort
	}
	if p, err := strconv.Atoi(u.Port()); err == nil {
		return p
	}
	if u.Scheme == "https" {
		return 443
	}
	return 80
}

func (c *Client) once(ctx context.Context, r Request, body []byte, limit time.Duration) (json.RawMessage, error) {
	ctx, cancel := context.WithTimeout(ctx, limit)
	defer cancel()
	target := c.cfg.URL + r.Path
	if len(r.Query) > 0 {
		target += "?" + r.Query.Encode()
	}
	var reader io.Reader
	if body != nil {
		reader = bytes.NewReader(body)
	}
	req, err := http.NewRequestWithContext(ctx, r.Method, target, reader)
	if err != nil {
		return nil, err
	}
	req.Header.Set("Accept", "application/json")
	req.Header.Set("User-Agent", "concord-cli")
	if body != nil {
		req.Header.Set("Content-Type", "application/json")
	}
	if c.cfg.Token != "" {
		req.Header.Set("Authorization", "Bearer "+c.cfg.Token)
	}
	resp, err := c.http.Do(req)
	if err != nil {
		return nil, err
	}
	defer resp.Body.Close()
	raw, err := io.ReadAll(io.LimitReader(resp.Body, maxResponse+1))
	if err != nil {
		return nil, err
	}
	if len(raw) > maxResponse {
		return nil, fmt.Errorf("response exceeds %d MiB; narrow the request", maxResponse>>20)
	}
	return decode(resp.StatusCode, raw)
}

func decode(status int, raw []byte) (json.RawMessage, error) {
	var env struct {
		OK    *bool           `json:"ok"`
		Data  json.RawMessage `json:"data"`
		Error *Error          `json:"error"`
	}
	if err := json.Unmarshal(raw, &env); err != nil || env.OK == nil {
		preview := strings.ToValidUTF8(string(raw[:min(len(raw), 200)]), "")
		return nil, &Error{Status: status, Code: "unexpected_response",
			Message: fmt.Sprintf("not a Concord Surge controller reply; is the URL right? body: %q", preview)}
	}
	if *env.OK && status < 300 {
		if len(env.Data) == 0 {
			return json.RawMessage("null"), nil
		}
		return env.Data, nil
	}
	if env.Error == nil {
		env.Error = &Error{Code: "unknown_error", Message: "the controller reported a failure without details"}
	}
	env.Error.Status = status
	return nil, env.Error
}

func (c *Client) explain(err error, limit time.Duration) error {
	var api *Error
	var ne net.Error
	switch {
	case errors.As(err, &api):
		return api
	case errors.Is(err, context.Canceled):
		return err
	case errors.As(err, &ne) && ne.Timeout():
		return fmt.Errorf("%s did not answer within %s; for a write, read the state again before retrying", c.cfg.URL, limit)
	}
	msg := "check that the controller is enabled in Concord Surge settings and the address is reachable"
	if !c.cfg.ADB && errors.Is(err, syscall.ECONNREFUSED) {
		msg += "; for a USB device run `concord-cli adb-forward` or pass --adb"
	}
	return fmt.Errorf("cannot reach the Concord Surge controller: %w\nhint: %s", err, msg)
}

func ADBForward(ctx context.Context, port int, serial string) error {
	spec := "tcp:" + strconv.Itoa(port)
	args := []string{"forward", spec, spec}
	if serial != "" {
		args = append([]string{"-s", serial}, args...)
	}
	cmd := exec.CommandContext(ctx, "adb", args...)
	// A freshly started adb server inherits the output pipe and would keep it open.
	cmd.WaitDelay = 2 * time.Second
	out, err := cmd.CombinedOutput()
	if err == nil || errors.Is(err, exec.ErrWaitDelay) {
		return nil
	}
	if text := strings.TrimSpace(string(out)); text != "" {
		return fmt.Errorf("adb %s: %s", strings.Join(args, " "), text)
	}
	return fmt.Errorf("adb %s: %w", strings.Join(args, " "), err)
}
