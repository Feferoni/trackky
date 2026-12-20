package ui

import (
	"bytes"
	"errors"
	"strings"
	"testing"
	"time"
)

func TestStep(t *testing.T) {
	var out bytes.Buffer
	now := time.Unix(0, 0)
	u := &UI{Out: &out, Now: func() time.Time { return now }}
	if err := u.Step("build", func() error { now = now.Add(1500 * time.Millisecond); return nil }); err != nil {
		t.Fatal(err)
	}
	boom := errors.New("boom")
	if err := u.Step("ship", func() error { now = now.Add(2 * time.Second); return boom }); !errors.Is(err, boom) {
		t.Fatalf("err = %v", err)
	}
	u.Infof("detail %d", 1)
	u.Warnf("careful")
	want := "▶ build\n✓ build (1.5s)\n▶ ship\n✗ ship (2s): boom\n  detail 1\n! careful\n"
	if out.String() != want {
		t.Errorf("got\n%s\nwant\n%s", out.String(), want)
	}
	if strings.Contains(New(&out).Out.(*bytes.Buffer).String(), "x") {
		t.Error("New")
	}
}
