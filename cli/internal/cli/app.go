// Package cli is the command-line front end over the operation table.
package cli

import (
	"context"
	"encoding/json"
	"errors"
	"flag"
	"fmt"
	"io"
	"os"
	"slices"
	"strconv"
	"strings"

	"concord-surge/cli/internal/client"
	"concord-surge/cli/internal/config"
	"concord-surge/cli/internal/mcp"
	"concord-surge/cli/internal/ops"
)

const (
	exitOK = iota
	exitFailure
	exitUsage
)

type App struct {
	In     io.Reader
	Out    io.Writer
	Err    io.Writer
	Getenv func(string) string
	// ConfigPath and Forward are replaced by tests.
	ConfigPath func() (string, error)
	Forward    func(ctx context.Context, port int, serial string) error

	flags config.File
	json  bool
}

func New(in io.Reader, out, errOut io.Writer) *App {
	return &App{In: in, Out: out, Err: errOut, Getenv: os.Getenv, ConfigPath: config.Path, Forward: client.ADBForward}
}

type usageError struct{ msg string }

func (e *usageError) Error() string { return e.msg }

func usagef(format string, a ...any) error { return &usageError{fmt.Sprintf(format, a...)} }

// errReported means the output already shows the failure.
var errReported = errors.New("reported")

func (a *App) Run(ctx context.Context, args []string) int {
	err := a.run(ctx, args)
	if err == nil {
		return exitOK
	}
	if errors.Is(err, errReported) {
		return exitFailure
	}
	a.printError(err)
	var usage *usageError
	var arg *ops.ArgError
	if errors.As(err, &usage) || errors.As(err, &arg) {
		return exitUsage
	}
	return exitFailure
}

func (a *App) printError(err error) {
	if !a.json {
		fmt.Fprintln(a.Err, "error:", cleanText(err.Error()))
		return
	}
	var api *client.Error
	if !errors.As(err, &api) {
		api = &client.Error{Code: "client_error", Message: err.Error()}
	}
	enc := json.NewEncoder(a.Err)
	enc.SetEscapeHTML(false)
	_ = enc.Encode(map[string]any{"ok": false, "error": api})
}

func (a *App) run(ctx context.Context, args []string) error {
	fs := a.flagSet()
	a.globals(fs)
	if err := fs.Parse(args); errors.Is(err, flag.ErrHelp) {
		a.help(a.Out, "")
		return nil
	} else if err != nil {
		return usagef("%v", err)
	}
	args = fs.Args()
	if len(args) == 0 {
		a.help(a.Err, "")
		return usagef("no command given")
	}
	if args[0] == "help" {
		a.help(a.Out, strings.Join(args[1:], " "))
		return nil
	}
	cmd, rest := findCommand(args)
	if cmd == nil {
		group := args[0]
		if !isGroup(group) {
			return usagef("unknown command %q; run `concord-cli help`", group)
		}
		if len(rest) > 0 && (rest[0] == "-h" || rest[0] == "--help" || rest[0] == "-help") {
			a.help(a.Out, group)
			return nil
		}
		a.help(a.Err, group)
		return usagef("%q needs one of the subcommands above", group)
	}
	return a.exec(ctx, cmd, rest)
}

func (a *App) exec(ctx context.Context, cmd *command, args []string) error {
	fs := a.flagSet()
	b := &binder{fs: fs, app: a, args: ops.Args{}}
	for k, v := range cmd.fixed {
		b.args[k] = v
	}
	if cmd.flags != nil {
		cmd.flags(b)
	}
	a.globals(fs)
	pos, err := parseInterleaved(fs, args)
	if errors.Is(err, flag.ErrHelp) {
		a.help(a.Out, cmd.name)
		return nil
	}
	if err != nil {
		return usagef("%v\nusage: concord-cli %s", err, cmd.usage())
	}
	if err := cmd.bindPositionals(b, pos); err != nil {
		return err
	}
	if cmd.check != nil {
		if err := cmd.check(b); err != nil {
			return err
		}
	}
	if cmd.local != nil {
		return cmd.local(ctx, b)
	}
	op := ops.Find(cmd.op)
	if _, err := op.Request(b.args); err != nil {
		return usagef("%v\nusage: concord-cli %s", err, cmd.usage())
	}
	c, err := a.client()
	if err != nil {
		return err
	}
	data, err := op.Call(ctx, c, b.args)
	if err != nil {
		return err
	}
	return a.print(cmd, data)
}

func (a *App) print(cmd *command, data json.RawMessage) error {
	v, err := decode(data)
	if err != nil {
		return err
	}
	if a.json {
		if err := a.printJSON(data); err != nil {
			return err
		}
	} else if cmd.render != nil {
		cmd.render(&printer{out: a.Out, err: a.Err}, v)
	} else {
		(&printer{out: a.Out, err: a.Err}).generic(v)
	}
	if valid, ok := v.get("valid").v.(bool); cmd.op == "validate_config" && (!ok || !valid) {
		return errReported
	}
	return nil
}

func (a *App) printJSON(v any) error {
	enc := json.NewEncoder(a.Out)
	enc.SetEscapeHTML(false)
	enc.SetIndent("", "  ")
	return enc.Encode(v)
}

func (a *App) flagSet() *flag.FlagSet {
	fs := flag.NewFlagSet("concord-cli", flag.ContinueOnError)
	fs.SetOutput(io.Discard)
	fs.Usage = func() {}
	return fs
}

// globals skips names the command already uses, such as probe's --timeout in milliseconds.
func (a *App) globals(fs *flag.FlagSet) {
	define := func(name string, add func()) {
		if fs.Lookup(name) == nil {
			add()
		}
	}
	define("url", func() { fs.StringVar(&a.flags.URL, "url", a.flags.URL, "") })
	define("token", func() { fs.StringVar(&a.flags.Token, "token", a.flags.Token, "") })
	define("timeout", func() { fs.StringVar(&a.flags.Timeout, "timeout", a.flags.Timeout, "") })
	define("adb-serial", func() { fs.StringVar(&a.flags.ADBSerial, "adb-serial", a.flags.ADBSerial, "") })
	define("adb", func() {
		fs.BoolFunc("adb", "", func(s string) error {
			on, err := strconv.ParseBool(s)
			a.flags.ADB = &on
			return err
		})
	})
	define("json", func() { fs.BoolVar(&a.json, "json", a.json, "") })
}

func (a *App) config() (config.Config, error) {
	path, err := a.ConfigPath()
	if err != nil {
		return config.Config{}, err
	}
	file, err := config.Load(path)
	if err != nil {
		return config.Config{}, err
	}
	env, err := config.FromEnv(a.Getenv)
	if err != nil {
		return config.Config{}, err
	}
	return config.Resolve(a.flags, env, file)
}

func (a *App) client() (*client.Client, error) {
	cfg, err := a.config()
	if err != nil {
		return nil, err
	}
	c := client.New(cfg)
	c.Forward = a.Forward
	return c, nil
}

// parseInterleaved lets flags follow positionals; everything after "--" is positional.
func parseInterleaved(fs *flag.FlagSet, args []string) ([]string, error) {
	var tail []string
	if i := slices.Index(args, "--"); i >= 0 {
		args, tail = args[:i], args[i+1:]
	}
	var pos []string
	for {
		if err := fs.Parse(args); err != nil {
			return nil, err
		}
		if fs.NArg() == 0 {
			return append(pos, tail...), nil
		}
		pos = append(pos, fs.Arg(0))
		args = fs.Args()[1:]
	}
}

func serveMCP(ctx context.Context, b *binder) error {
	cfg, err := b.app.config()
	if err != nil {
		return err
	}
	c := client.New(cfg)
	c.Forward = b.app.Forward
	s := mcp.New(c)
	if addr, ok := b.args["http"].(string); ok {
		return s.ServeHTTP(ctx, addr, cfg.Token, b.app.Err)
	}
	return s.ServeStdio(ctx, b.app.In, b.app.Out)
}
