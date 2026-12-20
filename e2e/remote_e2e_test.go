//go:build e2e

package e2e

import (
	"bytes"
	"context"
	"crypto/tls"
	"crypto/x509"
	"fmt"
	"net"
	"net/http"
	"strconv"
	"testing"
	"time"
)

const remoteHost = "trackky-remote.test"

// TestRemoteAddress runs a stack with TRACKKY_REMOTE_HOST set: Caddy answers under both host names
// (the LAN one is 127.0.0.1, the remote one is a name that only resolves through the dialer below,
// like curl --resolve), and both leaf certificates chain to the root that /trackky-ca.crt serves.
// The stack without the key is TestStack: the Caddyfile default keeps it valid.
func TestRemoteAddress(t *testing.T) {
	s := newStackEnv(t, "remote", map[string]string{"TRACKKY_REMOTE_HOST": remoteHost})
	s.up()
	addr := "127.0.0.1:" + strconv.Itoa(s.httpsPort)

	if err := s.waitStatus("/api/health", 200, 120*time.Second); err != nil {
		s.dumpLogs("caddy", "trackky-server")
		t.Fatal(err)
	}

	// The root, as the app would pin it: fetched once, then used as the only trust anchor.
	r, err := s.get("/trackky-ca.crt")
	if err != nil || r.Code != 200 {
		t.Fatalf("GET /trackky-ca.crt: %v %s", err, r)
	}
	pool := x509.NewCertPool()
	if !pool.AppendCertsFromPEM(r.Body) {
		t.Fatal("the served root is not a PEM certificate")
	}

	// A client that connects to the stack whatever the URL's host is (curl --resolve), and
	// verifies the certificate against the root and the URL's host name.
	client := func(roots *x509.CertPool) *http.Client {
		return &http.Client{
			Timeout: 15 * time.Second,
			Transport: &http.Transport{
				DialContext: func(ctx context.Context, network, _ string) (net.Conn, error) {
					return (&net.Dialer{}).DialContext(ctx, network, addr)
				},
				TLSClientConfig: &tls.Config{RootCAs: roots, MinVersion: tls.VersionTLS12},
			},
			CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse },
		}
	}

	for _, host := range []string{"127.0.0.1", remoteHost} {
		base := "https://" + host + ":" + strconv.Itoa(s.httpsPort)
		t.Run("health and sync via "+host, func(t *testing.T) {
			c := client(pool)
			resp, err := c.Get(base + "/api/health")
			if err != nil {
				s.dumpLogs("caddy")
				t.Fatalf("health: %v", err) // includes certificate errors: the leaf must chain to the root
			}
			_ = resp.Body.Close()
			if resp.StatusCode != 200 {
				t.Fatalf("health: HTTP %d", resp.StatusCode)
			}
			cs := resp.TLS
			if cs == nil || len(cs.PeerCertificates) == 0 {
				t.Fatal("no TLS peer certificate")
			}
			if err := cs.PeerCertificates[0].VerifyHostname(host); err != nil {
				t.Errorf("leaf not valid for %s: %v", host, err)
			}

			req, _ := http.NewRequest("POST", base+"/api/sync", bytes.NewReader(readContract(t, "sync_request.json")))
			req.Header.Set("Content-Type", "application/json")
			req.Header.Set("Authorization", "Bearer "+s.token) // the same token for both addresses
			req.Header.Set("X-Client-Version", "e2e")
			sr, err := c.Do(req)
			if err != nil {
				t.Fatal(err)
			}
			_ = sr.Body.Close()
			if sr.StatusCode != 200 {
				t.Fatalf("sync via %s: HTTP %d", host, sr.StatusCode)
			}

			// Grafana works under this host name and does not redirect to the other one.
			var code int
			var location string
			err = eventually(90*time.Second, func() error {
				gr, err := c.Get(base + "/login")
				if err != nil {
					return err
				}
				_ = gr.Body.Close()
				code, location = gr.StatusCode, gr.Header.Get("Location")
				if code != 200 {
					return fmt.Errorf("HTTP %d (Location %q)", code, location)
				}
				return nil
			})
			if err != nil {
				t.Errorf("Grafana /login via %s: %v", host, err)
			}
		})
	}

	t.Run("a foreign root is rejected for the remote name", func(t *testing.T) {
		// An empty pool trusts nothing: the handshake must fail rather than fall back to something weaker.
		_, err := client(x509.NewCertPool()).Get("https://" + remoteHost + ":" + strconv.Itoa(s.httpsPort) + "/api/health")
		if err == nil {
			t.Fatal("handshake succeeded without trusting the root")
		}
	})

	t.Run("a name Caddy has no site for gets no certificate for it", func(t *testing.T) {
		_, err := client(pool).Get("https://other-" + remoteHost + ":" + strconv.Itoa(s.httpsPort) + "/api/health")
		if err == nil {
			t.Fatal("expected a hostname error for a name that is not served")
		}
	})

}
