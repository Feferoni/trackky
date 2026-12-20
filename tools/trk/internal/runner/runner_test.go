package runner

import (
	"bytes"
	"context"
	"errors"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func TestExecRun(t *testing.T) {
	ctx := context.Background()
	t.Run("captures output", func(t *testing.T) {
		res, err := Exec{}.Run(ctx, Cmd{Name: "sh", Args: []string{"-c", "echo out; echo err >&2"}})
		if err != nil || res.Stdout != "out\n" || res.Stderr != "err\n" {
			t.Errorf("%+v %v", res, err)
		}
	})
	t.Run("exit code", func(t *testing.T) {
		res, err := Exec{}.Run(ctx, Cmd{Name: "sh", Args: []string{"-c", "echo bad >&2; exit 3"}})
		var ee *ExitError
		if !errors.As(err, &ee) || ee.Code != 3 || res.ExitCode != 3 || !strings.Contains(err.Error(), "bad") {
			t.Errorf("%+v %v", res, err)
		}
	})
	t.Run("missing program", func(t *testing.T) {
		if _, err := (Exec{}).Run(ctx, Cmd{Name: "definitely-not-a-program"}); err == nil {
			t.Error("no error")
		}
	})
	t.Run("stdin dir env", func(t *testing.T) {
		dir := t.TempDir()
		res, err := Exec{}.Run(ctx, Cmd{Name: "sh", Args: []string{"-c", "cat; pwd; echo $TRK_X"}, Stdin: strings.NewReader("in\n"), Dir: dir, Env: []string{"TRK_X=v"}})
		real, _ := filepath.EvalSymlinks(dir)
		if err != nil || !strings.HasPrefix(res.Stdout, "in\n") || !strings.Contains(res.Stdout, real) || !strings.HasSuffix(res.Stdout, "v\n") {
			t.Errorf("%q %v", res.Stdout, err)
		}
	})
	t.Run("streams to writer", func(t *testing.T) {
		var b bytes.Buffer
		res, err := Exec{}.Run(ctx, Cmd{Name: "echo", Args: []string{"hi"}, Stdout: &b})
		if err != nil || b.String() != "hi\n" || res.Stdout != "" {
			t.Errorf("%q %+v %v", b.String(), res, err)
		}
	})
	t.Run("timeout", func(t *testing.T) {
		start := time.Now()
		_, err := Exec{}.Run(ctx, Cmd{Name: "sleep", Args: []string{"30"}, Timeout: 100 * time.Millisecond})
		var ee *ExitError
		if !errors.As(err, &ee) || !ee.TimedOut || time.Since(start) > 10*time.Second {
			t.Errorf("err = %v after %s", err, time.Since(start))
		}
	})
}

func TestExecPipeline(t *testing.T) {
	ctx := context.Background()
	var out bytes.Buffer
	err := Exec{}.Pipeline(ctx, []Cmd{
		{Name: "printf", Args: []string{"b\\na\\n"}},
		{Name: "sort"},
		{Name: "tr", Args: []string{"a-z", "A-Z"}, Stdout: &out},
	})
	if err != nil || out.String() != "A\nB\n" {
		t.Errorf("%q %v", out.String(), err)
	}
	err = Exec{}.Pipeline(ctx, []Cmd{{Name: "echo", Args: []string{"x"}}, {Name: "sh", Args: []string{"-c", "cat >/dev/null; echo broke >&2; exit 4"}}})
	var ee *ExitError
	if !errors.As(err, &ee) || ee.Code != 4 || !strings.Contains(err.Error(), "broke") {
		t.Errorf("err = %v", err)
	}
	if err := (Exec{}).Pipeline(ctx, []Cmd{{Name: "echo"}, {Name: "no-such-program"}}); err == nil {
		t.Error("start failure not reported")
	}
	if err := (Exec{}).Pipeline(ctx, nil); err == nil {
		t.Error("empty pipeline accepted")
	}
}

func TestExecStartDetached(t *testing.T) {
	f := filepath.Join(t.TempDir(), "log")
	w, err := os.Create(f)
	if err != nil {
		t.Fatal(err)
	}
	defer w.Close()
	if err := (Exec{}).Start(context.Background(), Cmd{Name: "sh", Args: []string{"-c", "echo started"}, Stdout: w}); err != nil {
		t.Fatal(err)
	}
	deadline := time.Now().Add(5 * time.Second)
	for time.Now().Before(deadline) {
		if b, _ := os.ReadFile(f); string(b) == "started\n" {
			return
		}
		time.Sleep(20 * time.Millisecond)
	}
	t.Error("the started process did not write its output")
}

func TestLogging(t *testing.T) {
	var log bytes.Buffer
	f := &Fake{}
	l := Logging{Inner: f, W: &log}
	_, _ = l.Run(context.Background(), Cmd{Name: "ssh", Args: []string{"host", "uptime"}})
	_ = l.Pipeline(context.Background(), []Cmd{{Name: "a"}, {Name: "b", Args: []string{"x"}}})
	_ = l.Start(context.Background(), Cmd{Name: "d"})
	want := "    $ ssh host uptime\n    $ a | b x\n    $ d &\n"
	if log.String() != want {
		t.Errorf("log = %q", log.String())
	}
	if len(f.Calls) != 3 {
		t.Error("inner runner not called")
	}
}

func TestFakeRules(t *testing.T) {
	f := &Fake{}
	f.Fail("boom", 2, "bad").Times = 1
	f.On("ok", Result{Stdout: "fine"})
	if _, err := f.Run(context.Background(), Cmd{Name: "x", Args: []string{"boom"}}); err == nil {
		t.Error("rule not applied")
	}
	if _, err := f.Run(context.Background(), Cmd{Name: "x", Args: []string{"boom"}}); err != nil {
		t.Error("Times=1 rule applied twice")
	}
	res, _ := f.Run(context.Background(), Cmd{Name: "ok", Stdin: strings.NewReader("data")})
	if res.Stdout != "fine" || f.Calls[2].Stdin != "data" {
		t.Errorf("%+v %+v", res, f.Calls[2])
	}
	if f.Index("ok") != 2 || f.Count("x boom") != 2 || f.Has("nope") {
		t.Error("lookup helpers")
	}
}

func TestExitErrorMessage(t *testing.T) {
	e := &ExitError{Cmd: "ssh host", Code: 255, Stderr: "a\nb\nc\nd\n"}
	if got := e.Error(); got != "ssh host: exit status 255: b | c | d" {
		t.Errorf("%q", got)
	}
}

func TestSecretsAreMasked(t *testing.T) {
	c := Cmd{Name: "adb", Args: []string{"shell", "am", "-d", "'trackky://setup?token=s3cret'"}, Secrets: []string{"s3cret"}}
	if strings.Contains(c.String(), "s3cret") || !strings.Contains(c.String(), "token=***") {
		t.Errorf("String() = %q", c.String())
	}
	var log bytes.Buffer
	_, _ = Logging{Inner: &Fake{}, W: &log}.Run(context.Background(), c)
	if strings.Contains(log.String(), "s3cret") {
		t.Errorf("verbose log leaks the secret: %q", log.String())
	}
	res, err := Exec{}.Run(context.Background(), Cmd{Name: "sh", Args: []string{"-c", "echo s3cret >&2; exit 3"}, Secrets: []string{"s3cret"}})
	_ = res
	if err == nil || strings.Contains(err.Error(), "s3cret") {
		t.Errorf("error leaks the secret: %v", err)
	}
}
