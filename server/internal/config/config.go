// Package config loads and validates the server configuration from the environment.
package config

import (
	"errors"
	"fmt"
	"log/slog"
	"strconv"
	"strings"

	"github.com/feferoni/trackky/server/internal/logging"
)

// MinTokenLen is the minimum API_TOKEN length (32 random bytes hex-encoded is 64 chars).
const MinTokenLen = 32

// Config is the validated server configuration.
type Config struct {
	ListenAddr string
	DBPath     string
	APIToken   string
	LogLevel   string
	// TrustProxy makes the server use the last X-Forwarded-For entry as the client IP
	// (for rate limiting). Enable only when the server sits behind a proxy such as Caddy.
	TrustProxy bool
}

// Load reads the configuration through lookup (os.LookupEnv in production). All problems
// are reported together in one error.
func Load(lookup func(string) (string, bool)) (Config, error) {
	get := func(key, def string) string {
		if v, ok := lookup(key); ok && strings.TrimSpace(v) != "" {
			return strings.TrimSpace(v)
		}
		return def
	}
	c := Config{
		ListenAddr: get("LISTEN_ADDR", ":8080"),
		DBPath:     get("DB_PATH", "trackky.db"),
		APIToken:   get("API_TOKEN", ""),
		LogLevel:   get("LOG_LEVEL", "info"),
	}
	var errs []error
	if c.APIToken == "" {
		errs = append(errs, errors.New("API_TOKEN is required (at least 32 characters, e.g. `openssl rand -hex 32`)"))
	} else if len(c.APIToken) < MinTokenLen {
		errs = append(errs, fmt.Errorf("API_TOKEN is too short: %d characters, need at least %d", len(c.APIToken), MinTokenLen))
	}
	if _, err := logging.ParseLevel(c.LogLevel); err != nil {
		errs = append(errs, fmt.Errorf("LOG_LEVEL: %w", err))
	}
	if v := get("TRUST_PROXY", ""); v != "" {
		b, err := strconv.ParseBool(v)
		if err != nil {
			errs = append(errs, fmt.Errorf("TRUST_PROXY: %q is not a boolean", v))
		}
		c.TrustProxy = b
	}
	if err := errors.Join(errs...); err != nil {
		return Config{}, err
	}
	return c, nil
}

// Masked returns the token with everything hidden except its length.
func (c Config) masked() string {
	if c.APIToken == "" {
		return "<unset>"
	}
	return fmt.Sprintf("****(%d chars)", len(c.APIToken))
}

// LogValue implements slog.LogValuer so the token is never logged in clear text.
func (c Config) LogValue() slog.Value {
	return slog.GroupValue(
		slog.String("listen_addr", c.ListenAddr),
		slog.String("db_path", c.DBPath),
		slog.String("api_token", c.masked()),
		slog.String("log_level", c.LogLevel),
		slog.Bool("trust_proxy", c.TrustProxy),
	)
}

// String implements fmt.Stringer with the token masked.
func (c Config) String() string {
	return fmt.Sprintf("listen_addr=%s db_path=%s api_token=%s log_level=%s trust_proxy=%t",
		c.ListenAddr, c.DBPath, c.masked(), c.LogLevel, c.TrustProxy)
}

// GoString implements fmt.GoStringer so %#v and %+v-style dumps cannot leak the token.
func (c Config) GoString() string { return "config.Config{" + c.String() + "}" }
