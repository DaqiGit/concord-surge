package cli

import (
	"errors"
	"flag"
	"fmt"
	"io"
	"os"
	"strconv"
	"strings"

	"concord-surge/cli/internal/ops"
)

// binder collects only what the user gave, so defaults stay with the controller.
type binder struct {
	fs   *flag.FlagSet
	app  *App
	args ops.Args
}

func (b *binder) str(name, param string) {
	b.fs.Func(name, "", func(s string) error {
		b.args[param] = s
		return nil
	})
}

func (b *binder) integer(name, param string) {
	b.fs.Func(name, "", func(s string) error {
		n, err := strconv.ParseInt(s, 10, 64)
		if err != nil {
			return errors.New("not an integer")
		}
		b.args[param] = n
		return nil
	})
}

func (b *binder) boolean(name, param string, meaning bool) {
	b.fs.BoolFunc(name, "", func(s string) error {
		on, err := strconv.ParseBool(s)
		b.args[param] = on == meaning
		return err
	})
}

func (b *binder) intList(name, param string) {
	b.fs.Func(name, "", func(s string) error {
		trimmed := strings.TrimSpace(s)
		if trimmed == "" {
			b.args[param] = []int64{}
			return nil
		}
		parts := strings.Split(trimmed, ",")
		out := make([]int64, 0, len(parts))
		for _, part := range parts {
			part = strings.TrimSpace(part)
			if part == "" {
				continue
			}
			n, err := strconv.ParseInt(part, 10, 64)
			if err != nil {
				return fmt.Errorf("invalid port %q", part)
			}
			out = append(out, n)
		}
		b.args[param] = out
		return nil
	})
}

func (b *binder) header(name, param string) {
	b.fs.Func(name, "", func(s string) error {
		k, v, ok := strings.Cut(s, ":")
		if k = strings.TrimSpace(k); !ok || k == "" {
			return errors.New("want Name:Value")
		}
		headers, _ := b.args[param].(map[string]any)
		if headers == nil {
			headers = map[string]any{}
			b.args[param] = headers
		}
		headers[k] = strings.TrimSpace(v)
		return nil
	})
}

// text binds --file and an inline flag to one parameter and refuses both at once.
func (b *binder) text(inline, param string) {
	set := func(s string) error {
		if _, dup := b.args[param]; dup {
			return fmt.Errorf("--file and --%s: give only one, once", inline)
		}
		if strings.TrimSpace(s) == "" {
			return errors.New("content is empty")
		}
		b.args[param] = s
		return nil
	}
	b.fs.Func(inline, "", set)
	b.fs.Func("file", "", func(path string) error {
		var raw []byte
		var err error
		if path == "-" {
			raw, err = io.ReadAll(b.app.In)
		} else {
			raw, err = os.ReadFile(path)
		}
		if err != nil {
			return err
		}
		return set(string(raw))
	})
}
