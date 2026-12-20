package cli

import (
	"context"
	"crypto/tls"
	"encoding/json"
	"errors"
	"strings"
	"testing"

	"trackky/tools/trk/internal/runner"
	"trackky/tools/trk/internal/security"
)

// downNet is a network where nothing answers, like a Pi that is switched off.
type downNet struct{}

func (downNet) Dial(context.Context, string, *tls.Config) (tls.ConnectionState, error) {
	return tls.ConnectionState{}, errors.New("down")
}

func (downNet) Do(context.Context, security.HTTPRequest) (security.HTTPResponse, error) {
	return security.HTTPResponse{}, errors.New("down")
}

func TestSecurityCheckUsage(t *testing.T) {
	for _, args := range [][]string{{"security"}, {"security", "bogus"}, {"security", "check", "--only", "moon"}, {"security", "check", "extra"}} {
		c := newCLI(t)
		if got := c.run(args...); got != ExitUsage {
			t.Errorf("trk %v = exit %d, want 2", args, got)
		}
	}
}

func TestSecurityCheckPCExitCodes(t *testing.T) {
	c := newCLI(t)
	c.fake.On("ls-files", runner.Result{Stdout: "README.md\n"})
	c.fake.On("check-ignore", runner.Result{Stdout: ".env\nandroid/release.jks\nrelease.properties\ndeploy/release.env\ndeploy/trk\n"})
	// no verification-metadata.xml in the temp checkout: a FAIL, so exit 1
	if got := c.run("security", "check", "--only", "pc"); got != ExitFailure {
		t.Fatalf("exit %d, want 1\n%s", got, c.out)
	}
	for _, want := range []string{"FAIL  pc.gradle.verification", "WARN  pc.keystore", "PASS  pc.git.secrets", "3 passed, 1 warnings, 1 failed"} {
		if !strings.Contains(c.out.String(), want) {
			t.Errorf("output lacks %q:\n%s", want, c.out)
		}
	}
	if strings.Contains(c.errb.String(), "trk:") {
		t.Errorf("a failed check must not print an extra error: %s", c.errb)
	}
}

func TestSecurityCheckJSON(t *testing.T) {
	c := newCLI(t)
	c.fake.On("ls-files", runner.Result{Stdout: "README.md\n"})
	c.run("security", "check", "--only", "pc", "--json")
	var got struct {
		Results []struct{ ID, Level string }
		Failed  int
	}
	if err := json.Unmarshal(c.out.Bytes(), &got); err != nil {
		t.Fatalf("%v\n%s", err, c.out)
	}
	if len(got.Results) != 5 || got.Failed == 0 {
		t.Errorf("%+v", got)
	}
}

func TestFullDeployPrintsSecurityReportButKeepsExitCode(t *testing.T) {
	c := newCLI(t)
	home := fullFixture(t, c)
	writeSigning(t, home, 0o600)
	// The report finds FAILs here (no Pi answers, no checkout files), and the deploy still exits 0.
	if got := c.run("full", "deploy", "--variant", "debug", "--skip-tests"); got != ExitOK {
		t.Fatalf("exit %d\n%s\n%s", got, c.out, c.errb)
	}
	out := c.out.String()
	if !strings.Contains(out, "Security check (report only") || !strings.Contains(out, "pc.git.secrets") {
		t.Errorf("no security report at the end:\n%s", out)
	}
	if !strings.Contains(out, "failed") {
		t.Errorf("no summary line:\n%s", out)
	}
}
