package cli

import (
	"bytes"
	"encoding/json"
	"fmt"
	"io"
	"slices"
	"strings"
	"time"
	"unicode"
)

// value reads loosely shaped JSON; a missing key yields an empty value.
type value struct{ v any }

func decode(raw json.RawMessage) (value, error) {
	dec := json.NewDecoder(bytes.NewReader(raw))
	dec.UseNumber()
	var v any
	err := dec.Decode(&v)
	return value{v}, err
}

func (v value) get(keys ...string) value {
	m, _ := v.v.(map[string]any)
	for _, k := range keys {
		if x, ok := m[k]; ok && x != nil {
			return value{x}
		}
	}
	return value{}
}

// has reports a key even when its value is null.
func (v value) has(key string) bool {
	m, _ := v.v.(map[string]any)
	_, ok := m[key]
	return ok
}

func (v value) list() []value {
	items, _ := v.v.([]any)
	out := make([]value, len(items))
	for i, item := range items {
		out[i] = value{item}
	}
	return out
}

func (v value) str() string {
	switch x := v.v.(type) {
	case nil:
		return ""
	case string:
		return x
	case json.Number:
		return x.String()
	case bool:
		if x {
			return "yes"
		}
		return "no"
	case []any:
		parts := make([]string, len(x))
		for i, item := range x {
			parts[i] = value{item}.str()
		}
		return strings.Join(parts, ", ")
	}
	raw, _ := json.Marshal(v.v)
	return string(raw)
}

func (v value) num() int64 {
	n, _ := v.v.(json.Number)
	i, err := n.Int64()
	if err != nil {
		f, _ := n.Float64()
		return int64(f)
	}
	return i
}

func (v value) float() float64 {
	n, _ := v.v.(json.Number)
	f, _ := n.Float64()
	return f
}

func (v value) yes() bool  { b, _ := v.v.(bool); return b }
func (v value) none() bool { return v.v == nil }

type printer struct{ out, err io.Writer }

func (p *printer) line(format string, a ...any) {
	fmt.Fprintln(p.out, strings.TrimRight(cleanText(fmt.Sprintf(format, a...)), " "))
}

// fields prints label and value pairs, skipping empty values.
func (p *printer) fields(pairs ...string) {
	wide := 0
	for i := 0; i < len(pairs); i += 2 {
		if pairs[i+1] != "" {
			wide = max(wide, width(pairs[i]))
		}
	}
	for i := 0; i < len(pairs); i += 2 {
		if pairs[i+1] != "" {
			p.line("%s  %s", pad(pairs[i]+":", wide+1), clean(pairs[i+1]))
		}
	}
}

func (p *printer) table(header []string, rows [][]string) {
	if len(rows) == 0 {
		p.line("(none)")
		return
	}
	rows = append([][]string{header}, rows...)
	widths := make([]int, len(header))
	for _, row := range rows {
		for i := range row {
			row[i] = clean(row[i])
			widths[i] = max(widths[i], width(row[i]))
		}
	}
	for _, row := range rows {
		cells := make([]string, len(row))
		for i, cell := range row {
			cells[i] = pad(cell, widths[i])
		}
		p.line("%s", strings.Join(cells, "  "))
	}
}

func (p *printer) generic(v value) { p.nested(v, "") }

func (p *printer) nested(v value, indent string) {
	switch x := v.v.(type) {
	case map[string]any:
		keys := make([]string, 0, len(x))
		for k := range x {
			keys = append(keys, k)
		}
		slices.Sort(keys)
		for _, k := range keys {
			child := value{x[k]}
			text, isText := x[k].(string)
			switch {
			case child.none(), isText && text == "":
			case isText && strings.Contains(text, "\n"):
				p.line("%s%s:", indent, k)
				for l := range strings.SplitSeq(strings.TrimRight(text, "\n"), "\n") {
					p.line("%s  %s", indent, l)
				}
			case scalar(x[k]):
				p.line("%s%s: %s", indent, k, child.str())
			default:
				p.line("%s%s:", indent, k)
				p.nested(child, indent+"  ")
			}
		}
	case []any:
		if len(x) == 0 {
			p.line("%s(none)", indent)
		}
		for _, item := range x {
			if scalar(item) {
				p.line("%s- %s", indent, value{item}.str())
				continue
			}
			p.line("%s-", indent)
			p.nested(value{item}, indent+"  ")
		}
	case nil:
		p.line("%sOK", indent)
	default:
		p.line("%s%s", indent, v.str())
	}
}

func scalar(v any) bool {
	switch v.(type) {
	case map[string]any, []any:
		return false
	}
	return true
}

// Device text can carry terminal escapes and bidi overrides, so neither reaches the terminal.
func cleanText(s string) string {
	return strings.Map(func(r rune) rune {
		if r == '\n' || r == '\t' {
			return r
		}
		if unicode.IsControl(r) || unicode.Is(unicode.Bidi_Control, r) {
			return -1
		}
		return r
	}, s)
}

func clean(s string) string {
	return cleanText(strings.NewReplacer("\r\n", " ", "\n", " ", "\t", " ").Replace(s))
}

func width(s string) int {
	n := 0
	for _, r := range s {
		switch {
		case r == 0x200d || unicode.In(r, unicode.Mn, unicode.Me, unicode.Variation_Selector):
		case r >= 0x1f1e6 && r <= 0x1f1ff:
			n++
		case wide(r):
			n += 2
		default:
			n++
		}
	}
	return n
}

func wide(r rune) bool {
	return r >= 0x1100 && r <= 0x115f || r >= 0x2e80 && r <= 0xa4cf || r >= 0xac00 && r <= 0xd7a3 ||
		r >= 0xf900 && r <= 0xfaff || r >= 0xfe30 && r <= 0xfe6f || r >= 0xff00 && r <= 0xff60 ||
		r >= 0xffe0 && r <= 0xffe6 || r >= 0x1f300 && r <= 0x1faff || r >= 0x20000 && r <= 0x3fffd
}

func pad(s string, n int) string { return s + strings.Repeat(" ", max(0, n-width(s))) }

func orElse(s, fallback string) string {
	if s == "" {
		return fallback
	}
	return s
}

func onOff(v value, on, off string) string {
	if v.none() {
		return "unknown"
	}
	if v.yes() {
		return on
	}
	return off
}

func size(v value) string {
	if v.none() {
		return ""
	}
	n, unit := float64(v.num()), 0
	for n >= 1024 && unit < 4 {
		n /= 1024
		unit++
	}
	if unit == 0 {
		return fmt.Sprintf("%.0f B", n)
	}
	return fmt.Sprintf("%.1f %ciB", n, "KMGT"[unit-1])
}

func millis(v value) string {
	switch {
	case v.none():
		return ""
	case v.num() < 0:
		return "timeout"
	}
	return v.str() + " ms"
}

// when formats epoch seconds or milliseconds, and passes other text through.
func when(v value, layout string) string {
	if _, ok := v.v.(json.Number); !ok {
		return v.str()
	}
	n := v.num()
	if n <= 0 {
		return ""
	}
	if n < 1e11 {
		n *= 1000
	}
	return time.UnixMilli(n).Local().Format(layout)
}
