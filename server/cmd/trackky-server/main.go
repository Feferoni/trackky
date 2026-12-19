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
