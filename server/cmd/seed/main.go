// Command seed fills a trackky database with about 90 days of realistic sample events for two
// trackers (plus a sync_log), for trying out the Grafana dashboard. Same -seed, same data.
//
//	go run ./cmd/seed -db /tmp/trackky-demo.db -seed 1
package main

import (
	"context"
	"flag"
	"fmt"
	"io"
	"os"
	"time"

	"github.com/feferoni/trackky/server/cmd/seed/gen"
	"github.com/feferoni/trackky/server/internal/clock"
	"github.com/feferoni/trackky/server/internal/store"
)

func main() { os.Exit(run(os.Args[1:], os.Stdout, os.Stderr, clock.System{})) }

func run(args []string, stdout, stderr io.Writer, clk clock.Clock) int {
	fs := flag.NewFlagSet("seed", flag.ContinueOnError)
	fs.SetOutput(stderr)
	dbPath := fs.String("db", "", "database file to fill (required; created if missing)")
	seed := fs.Uint64("seed", 1, "random seed; the same seed gives the same data")
	days := fs.Int("days", 90, "number of local days of events, ending today")
	if err := fs.Parse(args); err != nil {
		return 2
	}
	if *dbPath == "" || *days < 1 || *days > 3650 {
		fmt.Fprintln(stderr, "seed: -db is required and -days must be 1..3650")
		return 2
	}
	ctx := context.Background()
	st, err := store.Open(ctx, *dbPath, clk)
	if err != nil {
		fmt.Fprintf(stderr, "seed: %v\n", err)
		return 1
	}
	defer func() { _ = st.Close() }()
	d := gen.Generate(*seed, clk.Now().Truncate(time.Second), *days)
	if err := gen.Load(ctx, st, d); err != nil {
		fmt.Fprintf(stderr, "seed: %v\n", err)
		return 1
	}
	fmt.Fprintf(stdout, "seeded %s: %d trackers, %d events, %d sync_log rows (seed %d)\n",
		*dbPath, len(d.Trackers), len(d.Events), len(d.SyncLog), *seed)
	return 0
}
