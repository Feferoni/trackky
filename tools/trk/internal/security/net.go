package security

import (
	"bytes"
	"context"
	"crypto/tls"
	"crypto/x509"
	"io"
	"net"
	"net/http"
	"time"
)

// netTimeout bounds every network check, so a down Pi gives a FAIL and not a hang.
const netTimeout = 8 * time.Second

// HTTPRequest is one request of the network checks. Roots, when set, are the only trusted CAs;
// Insecure skips verification (used only where the answer is compared with the root afterwards).
type HTTPRequest struct {
	Method   string
	URL      string
	Body     []byte
	Roots    *x509.CertPool
	Insecure bool
}

// HTTPResponse is what the checks look at. Redirects are never followed.
type HTTPResponse struct {
	Status   int
	Location string
	Body     []byte
}

// Net is the network the Pi checks use, replaceable in tests.
type Net interface {
	// Dial does a TLS handshake with addr and returns the connection state. It is the caller's job to
	// verify the certificates.
	Dial(ctx context.Context, addr string, cfg *tls.Config) (tls.ConnectionState, error)
	Do(ctx context.Context, r HTTPRequest) (HTTPResponse, error)
}

// RealNet uses the real network, with timeouts.
type RealNet struct{}

// Dial implements Net.
func (RealNet) Dial(ctx context.Context, addr string, cfg *tls.Config) (tls.ConnectionState, error) {
	ctx, cancel := context.WithTimeout(ctx, netTimeout)
	defer cancel()
	d := tls.Dialer{NetDialer: &net.Dialer{Timeout: netTimeout}, Config: cfg}
	conn, err := d.DialContext(ctx, "tcp", addr)
	if err != nil {
		return tls.ConnectionState{}, err
	}
	defer conn.Close()
	return conn.(*tls.Conn).ConnectionState(), nil
}

// Do implements Net.
func (RealNet) Do(ctx context.Context, r HTTPRequest) (HTTPResponse, error) {
	ctx, cancel := context.WithTimeout(ctx, netTimeout)
	defer cancel()
	client := &http.Client{
		Timeout: netTimeout,
		Transport: &http.Transport{
			TLSClientConfig:   &tls.Config{RootCAs: r.Roots, InsecureSkipVerify: r.Insecure, MinVersion: tls.VersionTLS12}, //nolint:gosec // see HTTPRequest.Insecure
			DisableKeepAlives: true,
		},
		CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse },
	}
	var body io.Reader
	if r.Body != nil {
		body = bytes.NewReader(r.Body)
	}
	req, err := http.NewRequestWithContext(ctx, r.Method, r.URL, body)
	if err != nil {
		return HTTPResponse{}, err
	}
	if r.Body != nil {
		req.Header.Set("Content-Type", "application/json")
	}
	resp, err := client.Do(req)
	if err != nil {
		return HTTPResponse{}, err
	}
	defer resp.Body.Close()
	b, _ := io.ReadAll(io.LimitReader(resp.Body, 64<<10))
	return HTTPResponse{Status: resp.StatusCode, Location: resp.Header.Get("Location"), Body: b}, nil
}
