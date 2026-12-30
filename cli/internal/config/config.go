// Package config resolves connection settings from flags, environment and file.
package config

import (
	"encoding/json"
	"errors"
	"fmt"
	"io/fs"
	"net"
	"net/url"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"time"
)

const (
	DefaultURL     = "http://127.0.0.1:19091"
	DefaultPort    = 19091
	DefaultTimeout = 15 * time.Second
)

// File is the on-disk form; a nil or empty field means "not set".
type File struct {
	URL       string `json:"url,omitempty"`
	Token     string `json:"token,omitempty"`
	Timeout   string `json:"timeout,omitempty"`
	ADB       *bool  `json:"adb,omitempty"`
	ADBSerial string `json:"adbSerial,omitempty"`
}

type Config struct {
	URL       string
	Token     string
	Timeout   time.Duration
	ADB       bool
	ADBSerial string
	// TimeoutSet reports an explicit choice, which slow operations must not widen.
	TimeoutSet bool
}

func Path() (string, error) {
	home, err := os.UserHomeDir()
	if err != nil {
		return "", fmt.Errorf("locate home directory: %w", err)
	}
	return filepath.Join(home, ".config", "concord-cli", "config.json"), nil
}

func Load(path string) (File, error) {
	var f File
	raw, err := os.ReadFile(path)
	if errors.Is(err, fs.ErrNotExist) {
		return f, nil
	}
	if err != nil {
		return f, err
	}
	if err := json.Unmarshal(raw, &f); err != nil {
		return f, fmt.Errorf("parse %s: %w", path, err)
	}
	return f, nil
}

func Save(path string, f File) error {
	raw, err := json.MarshalIndent(f, "", "  ")
	if err != nil {
		return err
	}
	dir := filepath.Dir(path)
	if err := os.MkdirAll(dir, 0o700); err != nil {
		return err
	}
	// CreateTemp opens with 0600, so the token is never readable by others, even briefly.
	tmp, err := os.CreateTemp(dir, ".config-*")
	if err != nil {
		return err
	}
	defer os.Remove(tmp.Name())
	_, err = tmp.Write(append(raw, '\n'))
	if err := errors.Join(err, tmp.Chmod(0o600), tmp.Close()); err != nil {
		return err
	}
	return os.Rename(tmp.Name(), path)
}

func FromEnv(getenv func(string) string) (File, error) {
	f := File{
		URL:       getenv("CONCORD_URL"),
		Token:     getenv("CONCORD_TOKEN"),
		Timeout:   getenv("CONCORD_TIMEOUT"),
		ADBSerial: getenv("CONCORD_ADB_SERIAL"),
	}
	if v := getenv("CONCORD_ADB"); v != "" {
		on, err := strconv.ParseBool(v)
		if err != nil {
			return f, fmt.Errorf("CONCORD_ADB: %q is not a boolean", v)
		}
		f.ADB = &on
	}
	return f, nil
}

// Resolve merges layers, highest precedence first, over the defaults.
func Resolve(layers ...File) (Config, error) {
	var m File
	for _, l := range layers {
		m.URL = first(m.URL, l.URL)
		m.Token = first(m.Token, l.Token)
		m.Timeout = first(m.Timeout, l.Timeout)
		m.ADBSerial = first(m.ADBSerial, l.ADBSerial)
		if m.ADB == nil {
			m.ADB = l.ADB
		}
	}
	c := Config{Token: strings.TrimSpace(m.Token), Timeout: DefaultTimeout, ADBSerial: m.ADBSerial, ADB: m.ADB != nil && *m.ADB}
	var err error
	if c.URL, err = NormalizeURL(first(m.URL, DefaultURL)); err != nil {
		return c, err
	}
	if m.Timeout != "" {
		if c.Timeout, err = ParseTimeout(m.Timeout); err != nil {
			return c, err
		}
		c.TimeoutSet = true
	}
	return c, nil
}

func NormalizeURL(s string) (string, error) {
	s = strings.TrimSpace(s)
	if !strings.Contains(s, "://") {
		s = "http://" + s
	}
	u, err := url.Parse(s)
	if err != nil {
		return "", fmt.Errorf("invalid controller URL: %w", err)
	}
	if (u.Scheme != "http" && u.Scheme != "https") || u.Hostname() == "" || u.RawQuery != "" || u.Fragment != "" {
		return "", fmt.Errorf("invalid controller URL %q: want http://host:port", s)
	}
	return strings.TrimRight(u.String(), "/"), nil
}

// ParseTimeout accepts a Go duration, or a bare number of seconds.
func ParseTimeout(s string) (time.Duration, error) {
	d, err := time.ParseDuration(s)
	if err != nil {
		secs, serr := strconv.Atoi(s)
		if serr != nil {
			return 0, fmt.Errorf("invalid timeout %q: want a duration such as 15s", s)
		}
		d = time.Duration(secs) * time.Second
	}
	if d <= 0 {
		return 0, fmt.Errorf("invalid timeout %q: must be positive", s)
	}
	return d, nil
}

func IsLoopback(host string) bool {
	if strings.EqualFold(host, "localhost") {
		return true
	}
	ip := net.ParseIP(host)
	return ip != nil && ip.IsLoopback()
}

func Redact(token string) string {
	if token == "" {
		return ""
	}
	if len(token) < 12 {
		return strings.Repeat("*", len(token))
	}
	return token[:4] + strings.Repeat("*", len(token)-8) + token[len(token)-4:]
}

func first(a, b string) string {
	if a != "" {
		return a
	}
	return b
}
