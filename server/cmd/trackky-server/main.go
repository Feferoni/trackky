// Command trackky-server is the sync server for the trackky Android app.
package main

import (
	"context"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"os"
	"os/signal"
	"strings"
	"syscall"
	"time"

	"github.com/feferoni/trackky/server/internal/api"
	"github.com/feferoni/trackky/server/internal/clock"
	"github.com/feferoni/trackky/server/internal/config"
	"github.com/feferoni/trackky/server/internal/logging"
	"github.com/feferoni/trackky/server/internal/store"
)

// Injected at build time: -ldflags "-X main.version=1.0.0 -X main.commit=$(git rev-parse --short HEAD)".
var (
	version = "dev"
	commit  = "unknown"
)

func main() {
	if len(os.Args) > 1 && os.Args[1] == "-healthcheck" {
		os.Exit(healthcheck(os.LookupEnv, os.Stderr, &http.Client{Timeout: 3 * time.Second}))
	}
	if len(os.Args) > 1 && os.Args[1] == "-backup" {
		if len(os.Args) != 3 {
			fmt.Fprintln(os.Stderr, "usage: trackky-server -backup <path>")
			os.Exit(2)
		}
		os.Exit(backup(context.Background(), os.LookupEnv, os.Args[2], os.Stdout, os.Stderr))
	}
	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()
	os.Exit(run(ctx, os.LookupEnv, os.Stdout, os.Stderr, nil))
}

// run starts the server and blocks until ctx is cancelled or the server fails. It returns the
// process exit code. If ready is non-nil it receives the bound address once listening.
func run(ctx context.Context, lookup func(string) (string, bool), stdout, stderr io.Writer, ready chan<- string) int {
	cfg, err := config.Load(lookup)
	if err != nil {
		fmt.Fprintf(stderr, "trackky-server: invalid configuration:\n%v\n", err)
		return 2
	}
	log, err := logging.New(stdout, cfg.LogLevel)
	if err != nil {
		fmt.Fprintf(stderr, "trackky-server: %v\n", err)
		return 2
	}
	clk := clock.System{}
	st, err := store.Open(ctx, cfg.DBPath, clk)
	if err != nil {
		log.Error("cannot open database", "db_path", cfg.DBPath, "error", err.Error())
		fmt.Fprintf(stderr, "trackky-server: cannot open database %q: %v\n", cfg.DBPath, err)
		return 1
	}
	defer func() { _ = st.Close() }()

	log.Info("starting",
		"version", version, "commit", commit,
		"config", cfg,
		"db_path", cfg.DBPath,
		"schema_version", store.LatestVersion(),
		"migrations_applied", st.Applied(),
	)

	cleanupCtx, stopCleanup := context.WithCancel(ctx)
	defer stopCleanup()
	cleanupDone := make(chan struct{})
	ticker := time.NewTicker(24 * time.Hour)
	defer ticker.Stop()
	go func() {
		defer close(cleanupDone)
		st.RunCleanup(cleanupCtx, log, time.Duration(cfg.TombstoneRetentionDays)*24*time.Hour, ticker.C)
	}()
	defer func() { stopCleanup(); <-cleanupDone }()

	handler := api.New(api.Options{
		Token: cfg.APIToken, Version: version, Commit: commit, TrustProxy: cfg.TrustProxy,
	}, st, log, clk)
	srv := &http.Server{
		Addr:              cfg.ListenAddr,
		Handler:           handler,
		ReadHeaderTimeout: 5 * time.Second,
		ReadTimeout:       15 * time.Second,
		WriteTimeout:      30 * time.Second,
		IdleTimeout:       60 * time.Second,
		MaxHeaderBytes:    16 << 10,
	}
	ln, err := net.Listen("tcp", cfg.ListenAddr)
	if err != nil {
		log.Error("cannot listen", "addr", cfg.ListenAddr, "error", err.Error())
		fmt.Fprintf(stderr, "trackky-server: cannot listen on %q: %v\n", cfg.ListenAddr, err)
		return 1
	}
	log.Info("listening", "addr", ln.Addr().String())
	if ready != nil {
		ready <- ln.Addr().String()
	}

	errc := make(chan error, 1)
	go func() { errc <- srv.Serve(ln) }()
	select {
	case err := <-errc:
		log.Error("server stopped", "error", err.Error())
		return 1
	case <-ctx.Done():
	}
	log.Info("shutting down")
	shutdownCtx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	if err := srv.Shutdown(shutdownCtx); err != nil && !errors.Is(err, http.ErrServerClosed) {
		log.Error("shutdown failed", "error", err.Error())
		return 1
	}
	log.Info("stopped")
	return 0
}

// healthcheck probes GET /api/health on the local listener (port from LISTEN_ADDR) and
// returns 0 only for HTTP 200. It exists because the distroless image has no curl.
func healthcheck(lookup func(string) (string, bool), stderr io.Writer, client *http.Client) int {
	addr := ":8080"
	if v, ok := lookup("LISTEN_ADDR"); ok && strings.TrimSpace(v) != "" {
		addr = strings.TrimSpace(v)
	}
	_, port, err := net.SplitHostPort(addr)
	if err != nil {
		fmt.Fprintf(stderr, "healthcheck: bad LISTEN_ADDR %q: %v\n", addr, err)
		return 2
	}
	resp, err := client.Get("http://" + net.JoinHostPort("127.0.0.1", port) + "/api/health")
	if err != nil {
		fmt.Fprintf(stderr, "healthcheck: %v\n", err)
		return 1
	}
	defer func() { _ = resp.Body.Close() }()
	if resp.StatusCode != http.StatusOK {
		fmt.Fprintf(stderr, "healthcheck: status %d\n", resp.StatusCode)
		return 1
	}
	return 0
}

// backup writes a consistent copy of the database (DB_PATH, default /data/trackky.db) to path
// with VACUUM INTO. Safe while the server runs. Fails if path already exists.
func backup(ctx context.Context, lookup func(string) (string, bool), path string, stdout, stderr io.Writer) int {
	dbPath := "/data/trackky.db"
	if v, ok := lookup("DB_PATH"); ok && strings.TrimSpace(v) != "" {
		dbPath = strings.TrimSpace(v)
	}
	if _, err := os.Stat(dbPath); err != nil {
		fmt.Fprintf(stderr, "backup: database %q: %v\n", dbPath, err)
		return 1
	}
	st, err := store.Open(ctx, dbPath, clock.System{})
	if err != nil {
		fmt.Fprintf(stderr, "backup: %v\n", err)
		return 1
	}
	defer func() { _ = st.Close() }()
	if err := st.Backup(ctx, path); err != nil {
		fmt.Fprintf(stderr, "backup: %v\n", err)
		return 1
	}
	fi, err := os.Stat(path)
	if err != nil {
		fmt.Fprintf(stderr, "backup: %v\n", err)
		return 1
	}
	fmt.Fprintf(stdout, "backup ok: %s (%d bytes)\n", path, fi.Size())
	return 0
}
