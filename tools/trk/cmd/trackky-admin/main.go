// Command trackky-admin is the Pi admin page's server (the trackky-admin image). It reads its
// settings from the environment: ADMIN_PASSWORD_HASH, ADMIN_SPOOL (default /spool), LISTEN_ADDR
// (default :8080) and LOG_LEVEL. With -healthcheck it asks the running server and exits.
package main

import (
	"context"
	"errors"
	"flag"
	"fmt"
	"log/slog"
	"net/http"
	"os"
	"os/signal"
	"syscall"
	"time"

	"trackky/tools/trk/internal/adminweb"
)

type sysClock struct{}

func (sysClock) Now() time.Time { return time.Now() }

func main() {
	healthcheck := flag.Bool("healthcheck", false, "check the running server and exit")
	flag.Parse()
	addr := getenv("LISTEN_ADDR", ":8080")
	if *healthcheck {
		os.Exit(check(addr))
	}
	var level slog.Level
	if err := level.UnmarshalText([]byte(getenv("LOG_LEVEL", "info"))); err != nil {
		fmt.Fprintln(os.Stderr, "bad LOG_LEVEL")
		os.Exit(2)
	}
	log := slog.New(slog.NewJSONHandler(os.Stderr, &slog.HandlerOptions{Level: level}))
	hash := os.Getenv("ADMIN_PASSWORD_HASH")
	spool := getenv("ADMIN_SPOOL", "/spool")
	srv, err := adminweb.New(adminweb.Config{SpoolDir: spool, PasswordHash: hash, Clock: sysClock{}, Log: log})
	if err != nil {
		fmt.Fprintln(os.Stderr, "trackky-admin:", err)
		os.Exit(2)
	}
	hs := &http.Server{
		Addr: addr, Handler: srv,
		ReadHeaderTimeout: 10 * time.Second, ReadTimeout: 15 * time.Second,
		WriteTimeout: 30 * time.Second, IdleTimeout: 60 * time.Second, MaxHeaderBytes: 16 << 10,
	}
	log.Info("trackky-admin starting", "listen", addr, "spool", spool, "admin_password_set", hash != "")
	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()
	go func() {
		<-ctx.Done()
		sctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
		defer cancel()
		_ = hs.Shutdown(sctx)
	}()
	if err := hs.ListenAndServe(); err != nil && !errors.Is(err, http.ErrServerClosed) {
		log.Error("server stopped", "error", err.Error())
		os.Exit(1)
	}
}

func getenv(k, def string) string {
	if v := os.Getenv(k); v != "" {
		return v
	}
	return def
}

func check(addr string) int {
	if len(addr) > 0 && addr[0] == ':' {
		addr = "127.0.0.1" + addr
	}
	c := &http.Client{Timeout: 4 * time.Second}
	resp, err := c.Get("http://" + addr + adminweb.Base + "/healthz")
	if err != nil {
		return 1
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		return 1
	}
	return 0
}
