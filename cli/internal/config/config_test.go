package config

import (
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func TestPrecedence(t *testing.T) {
	on, off := true, false
	file := File{URL: "http://file:1", Token: "file", Timeout: "1s", ADB: &on, ADBSerial: "file"}
	env := File{URL: "http://env:2", Token: "env", ADB: &off}
	flags := File{URL: "flag:3"}
	c, err := Resolve(flags, env, file)
	if err != nil {
		t.Fatal(err)
	}
	want := Config{URL: "http://flag:3", Token: "env", Timeout: time.Second, ADB: false, ADBSerial: "file", TimeoutSet: true}
	if c != want {
		t.Errorf("got %+v, want %+v", c, want)
	}
	if c, _ = Resolve(); c.URL != "http://127.0.0.1:19091" || DefaultPort != 19091 || c.Timeout != DefaultTimeout || c.TimeoutSet {
		t.Errorf("defaults: %+v", c)
	}
}

func TestEnvAndPath(t *testing.T) {
	env := map[string]string{
		"CONCORD_URL":        "http://127.0.0.1:19091",
		"CONCORD_TOKEN":      "tok",
		"CONCORD_TIMEOUT":    "30s",
		"CONCORD_ADB":        "1",
		"CONCORD_ADB_SERIAL": "S1",
	}
	f, err := FromEnv(func(k string) string { return env[k] })
	if err != nil {
		t.Fatal(err)
	}
	if f.URL != env["CONCORD_URL"] || f.Token != "tok" || f.Timeout != "30s" || f.ADB == nil || !*f.ADB || f.ADBSerial != "S1" {
		t.Errorf("env: %+v", f)
	}
	p, err := Path()
	if err != nil || !strings.HasSuffix(filepath.ToSlash(p), "/.config/concord-cli/config.json") {
		t.Errorf("path %q, err %v", p, err)
	}
}

func TestSaveTightensPermissions(t *testing.T) {
	path := filepath.Join(t.TempDir(), "sub", "config.json")
	if err := os.MkdirAll(filepath.Dir(path), 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(path, []byte("{}"), 0o644); err != nil {
		t.Fatal(err)
	}
	if err := Save(path, File{Token: "secret"}); err != nil {
		t.Fatal(err)
	}
	info, err := os.Stat(path)
	if err != nil || info.Mode().Perm() != 0o600 {
		t.Fatalf("mode %v, err %v", info.Mode(), err)
	}
	if f, err := Load(path); err != nil || f.Token != "secret" {
		t.Errorf("reloaded %+v, %v", f, err)
	}
}

func TestInvalidValues(t *testing.T) {
	for _, u := range []string{"ftp://x", "http://", "http://h?x=1"} {
		if _, err := NormalizeURL(u); err == nil {
			t.Errorf("%q accepted", u)
		}
	}
	for _, d := range []string{"0", "-1s", "soon"} {
		if _, err := ParseTimeout(d); err == nil {
			t.Errorf("timeout %q accepted", d)
		}
	}
	if _, err := FromEnv(func(k string) string { return map[string]string{"CONCORD_ADB": "maybe"}[k] }); err == nil {
		t.Error("bad CONCORD_ADB accepted")
	}
}

func TestRedact(t *testing.T) {
	for in, want := range map[string]string{"": "", "short": "*****", "0123456789abcdef": "0123********cdef"} {
		if got := Redact(in); got != want {
			t.Errorf("Redact(%q) = %q", in, got)
		}
	}
}
