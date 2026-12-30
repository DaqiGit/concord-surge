// Package ops is the single table of controller operations behind both the CLI
// commands and the MCP tools.
package ops

import (
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"net/http"
	"net/url"
	"slices"
	"strconv"
	"strings"
	"time"

	"concord-surge/cli/internal/client"
)

type Type string

const (
	String  Type = "string"
	Integer Type = "integer"
	Boolean Type = "boolean"
	Object  Type = "object"
	// StringMap is an object whose values are strings.
	StringMap Type = "string_map"
	// StringList is an array of strings.
	StringList Type = "string_list"
	// IntList is an array of integers (for port lists).
	IntList Type = "int_list"
	// NumericID is a 64-bit id kept as a string in MCP, where JavaScript hosts would round it.
	NumericID Type = "numeric_id"
	// OpaqueID is an id the REST API takes as a string.
	OpaqueID Type = "opaque_id"
)

type Param struct {
	Name     string
	Field    string
	Type     Type
	Desc     string
	Enum     []string
	Required bool
	Min, Max int64
	Default  any
	// AllowEmpty accepts "" where a required or given string normally must say something.
	AllowEmpty bool
}

type Args map[string]any

type Op struct {
	Name        string
	Description string
	Method      string
	Path        string
	Params      []Param
	ReadOnly    bool
	Destructive bool
	MinTimeout  time.Duration
	BudgetParam string
	Check       func(Args) error
}

// ArgError marks a request rejected locally, before anything was sent.
type ArgError struct{ msg string }

func (e *ArgError) Error() string { return e.msg }

func argErrorf(format string, a ...any) error {
	return &ArgError{fmt.Sprintf(format, a...)}
}

func Find(name string) *Op {
	for i := range All {
		if All[i].Name == name {
			return &All[i]
		}
	}
	return nil
}

func (o *Op) Param(name string) *Param {
	for i := range o.Params {
		if o.Params[i].Name == name {
			return &o.Params[i]
		}
	}
	return nil
}

func (o *Op) Schema() map[string]any {
	props := map[string]any{}
	required := []string{}
	for _, p := range o.Params {
		props[p.Name] = p.schema()
		if p.Required {
			required = append(required, p.Name)
		}
	}
	return map[string]any{
		"type":                 "object",
		"properties":           props,
		"required":             required,
		"additionalProperties": false,
	}
}

func (p *Param) schema() map[string]any {
	s := map[string]any{"description": p.Desc}
	switch p.Type {
	case StringMap:
		s["type"] = "object"
		s["additionalProperties"] = map[string]any{"type": "string"}
	case Object:
		s["type"] = "object"
		s["additionalProperties"] = true
	case StringList:
		s["type"] = "array"
		s["items"] = map[string]any{"type": "string"}
	case IntList:
		s["type"] = "array"
		s["items"] = map[string]any{"type": "integer"}
	case NumericID, OpaqueID:
		s["type"] = "string"
	default:
		s["type"] = string(p.Type)
	}
	if len(p.Enum) > 0 {
		s["enum"] = p.Enum
	}
	if p.Type == Integer {
		s["minimum"] = p.Min
		if p.Max > 0 {
			s["maximum"] = p.Max
		}
	}
	if p.Default != nil {
		s["default"] = p.Default
	}
	return s
}

// Request validates args and maps them onto the REST endpoint.
func (o *Op) Request(args Args) (client.Request, error) {
	req := client.Request{Method: o.Method, Path: o.Path, MinTimeout: o.MinTimeout}
	clean := Args{}
	for name, v := range args {
		p := o.Param(name)
		if p == nil {
			return req, argErrorf("unknown argument %q; %s accepts: %s", name, o.Name, o.paramNames())
		}
		if v == nil {
			continue
		}
		value, err := p.convert(v)
		if err != nil {
			return req, err
		}
		if value == "" && !p.AllowEmpty {
			continue
		}
		clean[name] = value
	}
	for _, p := range o.Params {
		if _, ok := clean[p.Name]; p.Required && !ok {
			return req, argErrorf("missing required argument %q: %s", p.Name, p.Desc)
		}
	}
	if o.Check != nil {
		if err := o.Check(clean); err != nil {
			return req, err
		}
	}
	if p := o.Param(o.BudgetParam); p != nil {
		ms, ok := clean[p.Name].(int64)
		if !ok {
			ms = int64(p.Default.(int))
		}
		req.Budget = time.Duration(ms) * time.Millisecond
	}
	if o.Method == http.MethodGet {
		req.Query = url.Values{}
		for name, v := range clean {
			req.Query.Set(o.Param(name).Field, fmt.Sprint(v))
		}
		return req, nil
	}
	body := map[string]any{}
	for name, v := range clean {
		body[o.Param(name).Field] = v
	}
	req.Body = body
	return req, nil
}

func (o *Op) Call(ctx context.Context, c *client.Client, args Args) (json.RawMessage, error) {
	req, err := o.Request(args)
	if err != nil {
		return nil, err
	}
	return c.Do(ctx, req)
}

func (o *Op) paramNames() string {
	if len(o.Params) == 0 {
		return "no arguments"
	}
	names := make([]string, len(o.Params))
	for i, p := range o.Params {
		names[i] = p.Name
	}
	return strings.Join(names, ", ")
}

func (p *Param) convert(v any) (any, error) {
	bad := func(want string) error {
		return argErrorf("argument %q must be %s, got %s", p.Name, want, compact(v))
	}
	switch p.Type {
	case Boolean:
		if b, ok := v.(bool); ok {
			return b, nil
		}
		return nil, bad("a boolean")
	case Integer:
		n, ok := toInt(v)
		if !ok {
			return nil, bad("an integer")
		}
		if n < p.Min || (p.Max > 0 && n > p.Max) {
			if p.Max > 0 {
				return nil, bad(fmt.Sprintf("between %d and %d", p.Min, p.Max))
			}
			return nil, bad(fmt.Sprintf("at least %d", p.Min))
		}
		return n, nil
	case NumericID, OpaqueID:
		s, ok := v.(string)
		if n, isInt := toInt(v); isInt {
			s, ok = strconv.FormatInt(n, 10), true
		}
		if s = strings.TrimSpace(s); !ok || s == "" {
			return nil, bad("a non-empty id")
		}
		if p.Type == NumericID {
			if n, err := strconv.ParseInt(s, 10, 64); err == nil {
				return n, nil
			}
			return nil, bad("a numeric id")
		}
		return s, nil
	case StringList:
		items, ok := v.([]any)
		if given, isStrings := v.([]string); isStrings {
			items, ok = make([]any, len(given)), true
			for i, s := range given {
				items[i] = s
			}
		}
		if !ok {
			return nil, bad("an array of strings")
		}
		list := make([]string, len(items))
		for i, item := range items {
			if list[i], ok = item.(string); !ok || strings.TrimSpace(list[i]) == "" {
				return nil, bad("an array of non-empty strings")
			}
		}
		return list, nil
	case IntList:
		if given, isInts := v.([]int64); isInts {
			out := make([]int64, len(given))
			copy(out, given)
			return out, nil
		}
		if given, isInts := v.([]int); isInts {
			out := make([]int64, len(given))
			for i, n := range given {
				out[i] = int64(n)
			}
			return out, nil
		}
		items, ok := v.([]any)
		if !ok {
			return nil, bad("an array of integers")
		}
		out := make([]int64, len(items))
		for i, item := range items {
			n, isInt := toInt(item)
			if !isInt {
				return nil, bad("an array of integers")
			}
			out[i] = n
		}
		return out, nil
	case Object, StringMap:
		m, ok := v.(map[string]any)
		if !ok {
			return nil, bad("an object")
		}
		for _, item := range m {
			if _, isString := item.(string); p.Type == StringMap && !isString {
				return nil, bad("an object with string values")
			}
		}
		return m, nil
	}
	s, ok := v.(string)
	if !ok {
		return nil, bad("a string")
	}
	if len(p.Enum) > 0 && !slices.Contains(p.Enum, s) {
		return nil, bad("one of " + strings.Join(p.Enum, ", "))
	}
	if strings.TrimSpace(s) == "" && !p.AllowEmpty {
		if p.Required {
			return nil, bad("non-empty")
		}
		return "", nil
	}
	return s, nil
}

func toInt(v any) (int64, bool) {
	switch n := v.(type) {
	case int:
		return int64(n), true
	case int64:
		return n, true
	case json.Number:
		i, err := n.Int64()
		return i, err == nil
	}
	return 0, false
}

func compact(v any) string {
	raw, err := json.Marshal(v)
	if err != nil {
		return fmt.Sprint(v)
	}
	if r := []rune(string(raw)); len(r) > 80 {
		return string(r[:80]) + "..."
	}
	return string(raw)
}

// DecodeArgs keeps numbers exact, which float64 would not for 64-bit ids.
func DecodeArgs(raw json.RawMessage) (Args, error) {
	if raw = bytes.TrimSpace(raw); len(raw) == 0 || string(raw) == "null" {
		return Args{}, nil
	}
	dec := json.NewDecoder(bytes.NewReader(raw))
	dec.UseNumber()
	var args Args
	if err := dec.Decode(&args); err != nil {
		return nil, argErrorf("arguments must be a JSON object: %v", err)
	}
	return args, nil
}
