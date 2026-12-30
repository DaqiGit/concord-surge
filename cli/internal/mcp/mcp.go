// Package mcp serves the operation table as MCP tools over stdio and Streamable HTTP.
package mcp

import (
	"bufio"
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"slices"

	"concord-surge/cli/internal/client"
	"concord-surge/cli/internal/ops"
)

const (
	ServerName    = "concord-surge-cli"
	ServerVersion = "1.0.0"

	defaultProtocol = "2025-03-26"

	codeParse          = -32700
	codeInvalidRequest = -32600
	codeMethodNotFound = -32601
	codeInvalidParams  = -32602
)

var protocols = []string{"2024-11-05", "2025-03-26", "2025-06-18"}

type Server struct {
	client *client.Client
}

func New(c *client.Client) *Server { return &Server{client: c} }

type message struct {
	JSONRPC string          `json:"jsonrpc"`
	ID      json.RawMessage `json:"id"`
	Method  *string         `json:"method"`
	Params  json.RawMessage `json:"params"`
	Result  json.RawMessage `json:"result"`
	Error   json.RawMessage `json:"error"`
}

type response struct {
	JSONRPC string          `json:"jsonrpc"`
	ID      json.RawMessage `json:"id"`
	Result  any             `json:"result,omitempty"`
	Error   *rpcError       `json:"error,omitempty"`
}

type rpcError struct {
	Code    int    `json:"code"`
	Message string `json:"message"`
}

type content struct {
	Type string `json:"type"`
	Text string `json:"text"`
}

type toolResult struct {
	Content []content `json:"content"`
	IsError bool      `json:"isError"`
}

func failure(id json.RawMessage, code int, format string, a ...any) *response {
	if len(id) == 0 {
		id = json.RawMessage("null")
	}
	return &response{JSONRPC: "2.0", ID: id, Error: &rpcError{code, fmt.Sprintf(format, a...)}}
}

// Handle answers one JSON-RPC message or batch; nil means there is nothing to send.
func (s *Server) Handle(ctx context.Context, raw []byte) []byte {
	raw = bytes.TrimSpace(raw)
	if len(raw) == 0 || raw[0] != '[' {
		if r := s.one(ctx, raw); r != nil {
			return encode(r)
		}
		return nil
	}
	var batch []json.RawMessage
	if err := json.Unmarshal(raw, &batch); err != nil {
		return encode(failure(nil, codeParse, "parse error: %v", err))
	}
	if len(batch) == 0 {
		return encode(failure(nil, codeInvalidRequest, "empty batch"))
	}
	var replies []*response
	for _, item := range batch {
		if r := s.one(ctx, item); r != nil {
			replies = append(replies, r)
		}
	}
	if len(replies) == 0 {
		return nil
	}
	return encode(replies)
}

func (s *Server) one(ctx context.Context, raw []byte) *response {
	if !json.Valid(raw) {
		return failure(nil, codeParse, "parse error: invalid JSON")
	}
	var m message
	if err := json.Unmarshal(raw, &m); err != nil {
		return failure(nil, codeInvalidRequest, "invalid request: %v", err)
	}
	if m.Method == nil {
		if m.ID != nil && (m.Result != nil || m.Error != nil) {
			return nil
		}
		return failure(nil, codeInvalidRequest, "invalid request: no method")
	}
	if m.JSONRPC != "2.0" {
		return failure(m.ID, codeInvalidRequest, `invalid request: jsonrpc must be "2.0"`)
	}
	if m.ID == nil {
		return nil
	}
	if c := m.ID[0]; c != '"' && c != '-' && (c < '0' || c > '9') {
		return failure(nil, codeInvalidRequest, "invalid request: id must be a string or number")
	}
	result, rerr := s.dispatch(ctx, *m.Method, m.Params)
	if rerr != nil {
		return failure(m.ID, rerr.Code, "%s", rerr.Message)
	}
	return &response{JSONRPC: "2.0", ID: m.ID, Result: result}
}

func (s *Server) dispatch(ctx context.Context, method string, params json.RawMessage) (any, *rpcError) {
	switch method {
	case "initialize":
		var p struct {
			ProtocolVersion string `json:"protocolVersion"`
		}
		if len(params) > 0 {
			if err := json.Unmarshal(params, &p); err != nil {
				return nil, &rpcError{codeInvalidParams, "invalid initialize params: " + err.Error()}
			}
		}
		version := defaultProtocol
		if slices.Contains(protocols, p.ProtocolVersion) {
			version = p.ProtocolVersion
		}
		return map[string]any{
			"protocolVersion": version,
			"capabilities":    map[string]any{"tools": map[string]any{}},
			"serverInfo":      map[string]any{"name": ServerName, "version": ServerVersion},
			"instructions":    ops.Instructions,
		}, nil
	case "ping":
		return map[string]any{}, nil
	case "tools/list":
		return map[string]any{"tools": tools()}, nil
	case "tools/call":
		return s.call(ctx, params)
	}
	return nil, &rpcError{codeMethodNotFound, "method not found: " + method}
}

func tools() []map[string]any {
	list := make([]map[string]any, len(ops.All))
	for i := range ops.All {
		o := &ops.All[i]
		annotations := map[string]any{"readOnlyHint": o.ReadOnly}
		if !o.ReadOnly {
			annotations["destructiveHint"] = o.Destructive
		}
		list[i] = map[string]any{
			"name":        o.Name,
			"description": o.Description,
			"inputSchema": o.Schema(),
			"annotations": annotations,
		}
	}
	return list
}

func (s *Server) call(ctx context.Context, params json.RawMessage) (any, *rpcError) {
	var p struct {
		Name      string          `json:"name"`
		Arguments json.RawMessage `json:"arguments"`
	}
	if err := json.Unmarshal(params, &p); err != nil {
		return nil, &rpcError{codeInvalidParams, "invalid tools/call params"}
	}
	op := ops.Find(p.Name)
	if op == nil {
		return nil, &rpcError{codeInvalidParams, "unknown tool: " + p.Name}
	}
	args, err := ops.DecodeArgs(p.Arguments)
	if err != nil {
		return text(err.Error(), true), nil
	}
	data, err := op.Call(ctx, s.client, args)
	if err != nil {
		return text(err.Error(), true), nil
	}
	var out bytes.Buffer
	if err := json.Compact(&out, data); err != nil {
		return text(err.Error(), true), nil
	}
	return text(out.String(), false), nil
}

func text(s string, isError bool) toolResult {
	return toolResult{Content: []content{{Type: "text", Text: s}}, IsError: isError}
}

func encode(v any) []byte {
	var b bytes.Buffer
	enc := json.NewEncoder(&b)
	enc.SetEscapeHTML(false)
	if err := enc.Encode(v); err != nil {
		return encode(failure(nil, -32603, "encode response: %v", err))
	}
	return bytes.TrimRight(b.Bytes(), "\n")
}

// ServeStdio handles newline-delimited messages in order until EOF or cancellation.
func (s *Server) ServeStdio(ctx context.Context, in io.Reader, out io.Writer) error {
	type line struct {
		data []byte
		err  error
	}
	lines := make(chan line)
	go func() {
		r := bufio.NewReaderSize(in, 1<<20)
		for {
			data, err := r.ReadBytes('\n')
			select {
			case lines <- line{data, err}:
			case <-ctx.Done():
				return
			}
			if err != nil {
				return
			}
		}
	}()
	for {
		select {
		case <-ctx.Done():
			return nil
		case l := <-lines:
			if len(bytes.TrimSpace(l.data)) > 0 {
				if reply := s.Handle(ctx, l.data); reply != nil {
					if _, err := out.Write(append(reply, '\n')); err != nil {
						return err
					}
				}
			}
			if errors.Is(l.err, io.EOF) {
				return nil
			}
			if l.err != nil {
				return l.err
			}
		}
	}
}
