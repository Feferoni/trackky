//go:build e2e

package e2e

import (
	"bytes"
	"crypto/sha256"
	"crypto/tls"
	"crypto/x509"
	"encoding/hex"
	"encoding/json"
	"encoding/pem"
	"fmt"
	"strconv"
	"strings"
	"testing"
	"time"
)

const (
	firstRequestID = "9b2e5c1a-3f4d-4a6b-8c7d-1e2f3a4b5c6d"
	secondEventID  = "e0000002-0000-4000-8000-000000000001"
	// A fixed local timestamp, UTC+2: the event's local hour is 12.
	secondEventTS = "2026-12-15T10:30:00.000Z"
)

// TestStack is the smoke test of the whole stack (Caddy, server, Grafana) on a throwaway project.
// The checks share one running stack, in order; the rate-limit check is last because it blocks
// this client's IP for a minute.
func TestStack(t *testing.T) {
	s := newStack(t, "stack")
	s.up()
	t.Logf("project=%s https=%d http=%d", s.project, s.httpsPort, s.httpPort)

	step := func(name string, fn func(t *testing.T)) {
		if !t.Run(name, fn) {
			s.dumpLogs("caddy", "trackky-server", "grafana")
			t.FailNow()
		}
	}

	step("server container healthy", func(t *testing.T) {
		err := eventually(90*time.Second, func() error {
			in, err := s.inspect("trackky-server")
			if err != nil {
				return err
			}
			if in.State.Health.Status != "healthy" {
				return fmt.Errorf("health status %q", in.State.Health.Status)
			}
			return nil
		})
		if err != nil {
			t.Fatal(err)
		}
	})

	step("health over HTTPS through Caddy", func(t *testing.T) {
		if err := s.waitStatus("/api/health", 200, 90*time.Second); err != nil {
			t.Fatal(err)
		}
	})

	step("second up on existing volumes (caddy-init regression)", func(t *testing.T) {
		s.mustDC(5*time.Minute, "up", "-d")
		if err := s.waitStatus("/api/health", 200, 90*time.Second); err != nil {
			t.Fatalf("Caddy does not serve after the second up: %v\n%s", err, s.logs("caddy", "caddy-init"))
		}
	})

	step("wrong token gets 401 with request ID echoed", func(t *testing.T) {
		const rid = "0f8e7d6c-5b4a-4392-8170-6a5b4c3d2e1f"
		r, err := s.sync(readContract(t, "sync_request.json"), tokenWrong, rid)
		if err != nil {
			t.Fatal(err)
		}
		if r.Code != 401 {
			t.Fatalf("want 401, got %s", r)
		}
		assertError(t, r, "unauthorized", rid)
	})

	step("sync of the contract fixture", func(t *testing.T) {
		r, err := s.sync(readContract(t, "sync_request.json"), "", firstRequestID)
		if err != nil {
			t.Fatal(err)
		}
		if r.Code != 200 {
			t.Fatalf("want 200, got %s", r)
		}
		if got := r.Header.Get("X-Request-ID"); got != firstRequestID {
			t.Errorf("X-Request-ID echoed as %q, want %q", got, firstRequestID)
		}
		h, err := s.health()
		if err != nil {
			t.Fatal(err)
		}
		if h.Counts.Events == 0 {
			t.Errorf("synced data not visible in /api/health counts: %+v", h.Counts)
		}
	})

	step("port 80 only redirects to HTTPS", func(t *testing.T) {
		r, err := doReq("GET", "http://127.0.0.1:"+strconv.Itoa(s.httpPort)+"/", nil, nil, "", "")
		if err != nil {
			t.Fatal(err)
		}
		loc := r.Header.Get("Location")
		if (r.Code != 301 && r.Code != 308) || !strings.HasPrefix(loc, "https://127.0.0.1:") {
			t.Fatalf("want 301/308 to https://127.0.0.1:..., got %d %q", r.Code, loc)
		}
	})

	step("Grafana reachable through Caddy", func(t *testing.T) {
		if err := s.waitStatus("/login", 200, 90*time.Second); err != nil {
			t.Fatal(err)
		}
	})

	step("Grafana provisioning", func(t *testing.T) {
		err := eventually(60*time.Second, func() error {
			r, err := s.gGet("/api/datasources")
			if err != nil || r.Code != 200 {
				return fmt.Errorf("datasources: %v %s", err, r)
			}
			var ds []struct{ UID, Type string }
			if err := json.Unmarshal(r.Body, &ds); err != nil {
				return err
			}
			for _, d := range ds {
				if d.UID == dsUID && d.Type == "frser-sqlite-datasource" {
					return nil
				}
			}
			return fmt.Errorf("datasource %s of type frser-sqlite-datasource not listed: %s", dsUID, r)
		})
		if err != nil {
			t.Fatal(err)
		}
		err = eventually(60*time.Second, func() error {
			r, err := s.gGet("/api/dashboards/uid/trackky")
			if err != nil || r.Code != 200 || !strings.Contains(string(r.Body), `"title":"trackky"`) {
				return fmt.Errorf("dashboard: %v %s", err, r)
			}
			return nil
		})
		if err != nil {
			t.Fatal(err)
		}
		r, err := s.gGet("/api/frontend/settings")
		if err != nil || !strings.Contains(string(r.Body), `"frser-sqlite-datasource"`) {
			t.Errorf("SQLite plugin not installed in Grafana: %v %s", err, r)
		}
		anon, err := doReq("GET", s.base+"/api/datasources", nil, nil, "", "")
		if err != nil || anon.Code != 401 {
			t.Errorf("Grafana API must require login, got %v %s", err, anon)
		}
	})

	step("datasource sees the synced data", func(t *testing.T) {
		// The fixture holds 2 non-deleted events.
		n, err := s.gNumber("select count(*) from events_local")
		if err != nil || n != 2 {
			t.Fatalf("events_local count = %v (%v), want 2", n, err)
		}
		if n, err = s.gNumber("select count(*) from daily_counts"); err != nil || n < 1 {
			t.Fatalf("daily_counts count = %v (%v), want >= 1", n, err)
		}
	})

	step("every dashboard panel query runs against the current schema", func(t *testing.T) {
		names, targets, err := s.dashboardTargets()
		if err != nil {
			t.Fatal(err)
		}
		if len(targets) < 8 {
			t.Fatalf("found only %d panel queries in the dashboard, expected at least 8", len(targets))
		}
		// The dashboard variable's own query too.
		r, err := s.gGet("/api/dashboards/uid/trackky")
		if err != nil {
			t.Fatal(err)
		}
		var d struct {
			Dashboard struct {
				Templating struct {
					List []struct{ Name, Query string } `json:"list"`
				} `json:"templating"`
			} `json:"dashboard"`
		}
		if err := json.Unmarshal(r.Body, &d); err != nil {
			t.Fatal(err)
		}
		for _, v := range d.Dashboard.Templating.List {
			if q := v.Query; q != "" {
				names = append(names, "variable "+v.Name)
				targets = append(targets, map[string]any{"queryText": q, "rawQueryText": q, "queryType": "table"})
			}
		}
		for i, tg := range targets {
			res, raw, err := s.gQuery(tg)
			if err != nil {
				t.Errorf("%s: %v", names[i], err)
				continue
			}
			a, ok := res.Results["A"]
			switch {
			case raw.Code != 200 || !ok:
				t.Errorf("%s: %s", names[i], raw)
			case a.Error != "":
				t.Errorf("%s: query error: %s\n%v", names[i], a.Error, tg["queryText"])
			case len(a.Frames) == 0:
				t.Errorf("%s: no data frame returned", names[i])
			}
		}
		t.Logf("%d dashboard queries ran", len(targets))
	})

	step("new event visible in Grafana right away", func(t *testing.T) {
		body := fmt.Sprintf(`{"device_id":%q,"trackers":[],"events":[{"id":%q,"tracker_id":"a1f3c2d4-6b57-4e89-9c01-3d5e7f9a1b23","timestamp_utc":%q,"utc_offset_minutes":120,"source":"app","deleted":false,"created_at":%q,"updated_at":%q}]}`,
			deviceA, secondEventID, secondEventTS, secondEventTS, secondEventTS)
		r, err := s.sync([]byte(body), "", "")
		if err != nil || r.Code != 200 {
			t.Fatalf("second sync: %v %s", err, r)
		}
		// WAL database held open by the server, read-only mount in Grafana, no restart.
		if n, err := s.gNumber("select count(*) from events_local"); err != nil || n != 3 {
			t.Fatalf("events_local count = %v (%v), want 3", n, err)
		}
		if h, err := s.gNumber("select hour from events_local where id = '" + secondEventID + "'"); err != nil || h != 12 {
			t.Fatalf("hour of the UTC+2 event = %v (%v), want 12", h, err)
		}
	})

	step("Grafana cannot write to the database", func(t *testing.T) {
		_, raw, err := s.gSQL("delete from events")
		if err != nil {
			t.Fatal(err)
		}
		low := strings.ToLower(string(raw.Body))
		if !strings.Contains(low, "readonly") && !strings.Contains(low, "read-only") && !strings.Contains(low, "read only") {
			t.Errorf("delete through Grafana was not refused as read-only: %s", raw)
		}
		h, err := s.health()
		if err != nil || h.Counts.Events != 3 {
			t.Errorf("server events after the attempted delete = %+v (%v), want 3", h.Counts, err)
		}
	})

	step("icon upload and download through Caddy", func(t *testing.T) {
		png := readContract(t, "icon_192.png")
		sum := sha256.Sum256(png)
		key := "custom_" + hex.EncodeToString(sum[:16])
		url := s.base + "/api/icons/" + key
		auth := map[string]string{"Authorization": "Bearer " + s.token, "Content-Type": "image/png"}

		if r, err := doReq("PUT", url, png, map[string]string{"Content-Type": "image/png"}, "", ""); err != nil || r.Code != 401 {
			t.Fatalf("upload without a token: %v %s", err, r)
		}
		r, err := doReq("PUT", url, png, auth, "", "")
		if err != nil || r.Code != 201 {
			t.Fatalf("upload: %v %s", err, r)
		}
		if r, err = doReq("PUT", url, png, auth, "", ""); err != nil || r.Code != 200 {
			t.Fatalf("second upload (idempotent): %v %s", err, r)
		}
		r, err = doReq("GET", url, nil, auth, "", "")
		if err != nil || r.Code != 200 || r.Header.Get("Content-Type") != "image/png" || !bytes.HasPrefix(r.Body, []byte("\x89PNG")) {
			t.Fatalf("download: %v %s", err, r)
		}
		if r, err = doReq("GET", url, nil, map[string]string{}, "", ""); err != nil || r.Code != 401 {
			t.Fatalf("download without a token: %v %s", err, r)
		}
		missing := s.base + "/api/icons/custom_" + strings.Repeat("0", 32)
		if r, err = doReq("GET", missing, nil, auth, "", ""); err != nil || r.Code != 404 {
			t.Fatalf("missing icon: %v %s", err, r)
		}
		// A body whose hash is not the key is refused, nothing is stored.
		if r, err = doReq("PUT", missing, png, auth, "", ""); err != nil || r.Code != 422 {
			t.Fatalf("hash mismatch: %v %s", err, r)
		}
	})

	step("hardening of the running containers", func(t *testing.T) {
		for _, svc := range []string{"caddy", "trackky-server", "grafana", "trackky-admin"} {
			in, err := s.inspect(svc)
			if err != nil {
				t.Errorf("%s: %v", svc, err)
				continue
			}
			hc := in.HostConfig
			if !hc.ReadonlyRootfs {
				t.Errorf("%s: rootfs is not read-only", svc)
			}
			if !contains(hc.SecurityOpt, "no-new-privileges:true") && !contains(hc.SecurityOpt, "no-new-privileges") {
				t.Errorf("%s: no-new-privileges missing (%v)", svc, hc.SecurityOpt)
			}
			if !contains(hc.CapDrop, "ALL") {
				t.Errorf("%s: cap_drop ALL missing (%v)", svc, hc.CapDrop)
			}
			if svc == "caddy" {
				if len(hc.CapAdd) != 0 {
					t.Errorf("caddy: has cap_add %v", hc.CapAdd)
				}
				if len(hc.PortBindings) == 0 {
					t.Errorf("caddy: publishes no ports")
				}
			} else if len(hc.PortBindings) != 0 {
				t.Errorf("%s: publishes ports %v", svc, hc.PortBindings)
			}
			// Data volume: read-write for the server, read-only for Grafana.
			for _, m := range in.Mounts {
				if m.Destination == "/data" && svc == "trackky-server" && !m.RW {
					t.Errorf("trackky-server: /data is read-only")
				}
				if m.Destination == "/data" && svc == "grafana" && m.RW {
					t.Errorf("grafana: /data is read-write")
				}
			}
		}
		// Non-root: every process in every long-running container has a non-zero uid.
		for _, svc := range []string{"caddy", "trackky-server", "grafana", "trackky-admin"} {
			out, err := runCmdTimeout(time.Minute, cmdSpec{Name: "docker", Args: []string{"top", s.cid(svc), "-eo", "pid,uid"}})
			if err != nil {
				t.Errorf("%s: docker top: %v\n%s", svc, err, out)
				continue
			}
			lines := strings.Split(strings.TrimSpace(out), "\n")
			if len(lines) < 2 {
				t.Errorf("%s: no processes listed", svc)
			}
			for _, l := range lines[1:] {
				f := strings.Fields(l)
				if len(f) != 2 || f[1] == "0" {
					t.Errorf("%s: process runs as root or is unparsable: %q", svc, l)
				}
			}
		}
	})

	step("root CA endpoint serves the root and nothing else", func(t *testing.T) {
		r, err := s.get("/trackky-ca.crt")
		if err != nil || r.Code != 200 {
			t.Fatalf("GET /trackky-ca.crt: %v %s", err, r)
		}
		if ct := r.Header.Get("Content-Type"); ct != "application/x-pem-file" {
			t.Errorf("Content-Type = %q, want application/x-pem-file", ct)
		}
		if len(r.Body) > 16<<10 {
			t.Errorf("root is %d bytes, the app accepts at most 16 KB", len(r.Body))
		}
		if strings.Contains(string(r.Body), "PRIVATE KEY") {
			t.Fatal("the endpoint serves a private key")
		}
		// Same certificate as the one the Pi script reads from the container.
		served, err := certFingerprint(string(r.Body))
		if err != nil {
			t.Fatal(err)
		}
		onDisk, err := certFingerprint(s.mustDC(time.Minute, "exec", "-T", "caddy", "cat", "/data/caddy/pki/authorities/local/root.crt"))
		if err != nil || served != onDisk {
			t.Fatalf("served root %s, on disk %s (%v)", served, onDisk, err)
		}
		// It verifies the chain the server presents in the TLS handshake (leaf -> intermediate).
		block, _ := pem.Decode(r.Body)
		root, err := x509.ParseCertificate(block.Bytes)
		if err != nil {
			t.Fatal(err)
		}
		roots := x509.NewCertPool()
		roots.AddCert(root)
		conn, err := tls.Dial("tcp", "127.0.0.1:"+strconv.Itoa(s.httpsPort), &tls.Config{InsecureSkipVerify: true}) //nolint:gosec // own throwaway stack; the chain is verified below
		if err != nil {
			t.Fatal(err)
		}
		defer conn.Close()
		peers := conn.ConnectionState().PeerCertificates
		inter := x509.NewCertPool()
		for _, c := range peers[1:] {
			inter.AddCert(c)
		}
		if len(peers) < 2 {
			t.Fatalf("server sent %d certificates, expected leaf and intermediate", len(peers))
		}
		if _, err := peers[0].Verify(x509.VerifyOptions{Roots: roots, Intermediates: inter, DNSName: "127.0.0.1"}); err != nil {
			t.Errorf("the served root does not verify the served chain: %v", err)
		}
		// Nothing else of Caddy's data is reachable: no traversal, no other file names.
		for _, path := range []string{
			"/trackky-ca.crt/", "/trackky-ca.crt/root.crt", "/trackky-ca.crt/root.key",
		} {
			rr, err := rawGet(s.httpsPort, path)
			if err != nil {
				t.Errorf("%s: %v", path, err)
				continue
			}
			if rr.Code != 404 {
				t.Errorf("%s: want 404, got %s", path, rr)
			}
		}
		// Caddy normalizes ".." before matching, so these are ordinary paths for Grafana, which sends
		// an anonymous client to its login page. What matters: no file of Caddy's data comes out.
		for _, path := range []string{
			"/trackky-ca.crt/../root.key", "/trackky-ca.crt/..%2froot.key",
			"/trackky-ca.crt/%2e%2e/%2e%2e/intermediate.key", "/trackky-ca.crt/../../../../etc/passwd",
			"/root.crt", "/root.key", "/intermediate.key", "/caddy/pki/authorities/local/root.key",
			"/ca/caddy/pki/authorities/local/root.key", "/data/caddy/pki/authorities/local/root.key",
		} {
			rr, err := rawGet(s.httpsPort, path)
			if err != nil {
				t.Errorf("%s: %v", path, err)
				continue
			}
			if rr.Code == 200 && (strings.Contains(string(rr.Body), "-----BEGIN") || strings.Contains(string(rr.Body), "PRIVATE KEY")) {
				t.Errorf("%s serves key or certificate material: %s", path, rr)
			}
			if rr.Code == 200 && !strings.Contains(strings.ToLower(rr.Header.Get("Content-Type")), "html") {
				t.Errorf("%s: unexpected 200 %q from outside the Grafana UI", path, rr.Header.Get("Content-Type"))
			}
			if rr.Code != 404 && rr.Code != 302 && rr.Code != 200 {
				t.Errorf("%s: unexpected %s", path, rr)
			}
		}
	})

	step("auth failures are rate limited (429)", func(t *testing.T) {
		// 5 auth failures per IP per minute are allowed; earlier checks already used some.
		body := readContract(t, "sync_request.json")
		first429 := -1
		for i := 0; i < 10; i++ {
			r, err := s.sync(body, tokenWrong, "")
			if err != nil {
				t.Fatal(err)
			}
			if r.Code == 429 {
				first429 = i
				if r.Header.Get("Retry-After") == "" {
					t.Error("429 without Retry-After")
				}
				assertError(t, r, "rate_limited", "")
				break
			}
			if r.Code != 401 {
				t.Fatalf("attempt %d: want 401 or 429, got %s", i, r)
			}
		}
		if first429 < 0 {
			t.Fatal("no 429 after 10 wrong-token attempts")
		}
		// Blocked for the rest of the minute, even with the right token.
		r, err := s.sync(body, "", "")
		if err != nil || r.Code != 429 {
			t.Errorf("right token while blocked: %v %s, want 429", err, r)
		}
	})
}

func contains(list []string, want string) bool {
	for _, v := range list {
		if v == want {
			return true
		}
	}
	return false
}

// assertError checks the JSON error body {error, code, request_id}; wantRID "" only requires one.
func assertError(t *testing.T, r httpResp, code, wantRID string) {
	t.Helper()
	var e struct{ Error, Code, RequestID string }
	var raw map[string]string
	if err := json.Unmarshal(r.Body, &raw); err != nil {
		t.Errorf("error body is not JSON: %s", r)
		return
	}
	e.Error, e.Code, e.RequestID = raw["error"], raw["code"], raw["request_id"]
	if e.Error == "" || e.Code != code {
		t.Errorf("error body %s: want code %q and a message", r, code)
	}
	if wantRID != "" && e.RequestID != wantRID {
		t.Errorf("error body request_id = %q, want %q", e.RequestID, wantRID)
	}
	if wantRID == "" && e.RequestID == "" {
		t.Errorf("error body has no request_id: %s", r)
	}
}
