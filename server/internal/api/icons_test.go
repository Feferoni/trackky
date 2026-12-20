package api

import (
	"bytes"
	"encoding/binary"
	"hash/crc32"
	"image"
	"image/color"
	"image/png"
	"net/http"
	"strings"
	"testing"

	"github.com/feferoni/trackky/server/internal/model"
)

func testPNG(t *testing.T, w, h int, seed uint8) []byte {
	t.Helper()
	img := image.NewNRGBA(image.Rect(0, 0, w, h))
	for y := 0; y < h; y++ {
		for x := 0; x < w; x++ {
			img.Set(x, y, color.NRGBA{uint8(x) + seed, uint8(y), 99, 255})
		}
	}
	var b bytes.Buffer
	if err := png.Encode(&b, img); err != nil {
		t.Fatal(err)
	}
	return b.Bytes()
}

// withChunk inserts an ancillary chunk right after IHDR.
func withChunk(png []byte, typ string, data []byte) []byte {
	var c bytes.Buffer
	_ = binary.Write(&c, binary.BigEndian, uint32(len(data)))
	body := append([]byte(typ), data...)
	c.Write(body)
	_ = binary.Write(&c, binary.BigEndian, crc32.ChecksumIEEE(body))
	const ihdrEnd = 8 + 8 + 13 + 4
	out := append([]byte{}, png[:ihdrEnd]...)
	out = append(out, c.Bytes()...)
	return append(out, png[ihdrEnd:]...)
}

func (e *env) putIcon(key string, body []byte, token string) *httpResp {
	w := e.do(call{method: http.MethodPut, path: "/api/icons/" + key, token: token, body: body})
	return &httpResp{w.Code, w.Body.Bytes(), w.Header()}
}

type httpResp struct {
	code int
	body []byte
	hdr  http.Header
}

func TestIconKeyRule(t *testing.T) {
	ok := "custom_0123456789abcdef0123456789abcdef"
	for key, want := range map[string]bool{
		ok:                                  true,
		"custom_0123":                       false,
		"custom_" + strings.Repeat("A", 32): false,
		"custom_" + strings.Repeat("g", 32): false,
		"icon_" + strings.Repeat("a", 34):   false,
		ok + "0":                            false,
		"":                                  false,
		"../" + ok[3:]:                      false,
	} {
		if got := ValidIconKey(key); got != want {
			t.Errorf("ValidIconKey(%q) = %v, want %v", key, got, want)
		}
	}
}

func TestIconUploadAndDownload(t *testing.T) {
	e := newEnv(t)
	body := testPNG(t, 192, 192, 0)
	key := IconKeyFor(body)

	r := e.putIcon(key, body, testToken)
	if r.code != http.StatusCreated {
		t.Fatalf("first upload: %d %s", r.code, r.body)
	}
	out := decodeBytes[iconPutBody](t, r.body)
	if out.Key != key || !out.Created || out.RequestID == "" {
		t.Fatalf("response = %+v", out)
	}

	// Uploading the same bytes again is idempotent.
	r = e.putIcon(key, body, testToken)
	if r.code != http.StatusOK || decodeBytes[iconPutBody](t, r.body).Created {
		t.Fatalf("second upload: %d %s", r.code, r.body)
	}

	g := e.do(call{method: http.MethodGet, path: "/api/icons/" + key, token: testToken})
	if g.Code != 200 || g.Header().Get("Content-Type") != "image/png" {
		t.Fatalf("get: %d %v", g.Code, g.Header())
	}
	cfg, err := png.DecodeConfig(bytes.NewReader(g.Body.Bytes()))
	if err != nil || cfg.Width != 192 || cfg.Height != 192 {
		t.Fatalf("stored PNG: %v %+v", err, cfg)
	}
	if g.Header().Get("Content-Length") == "" {
		t.Fatal("no Content-Length")
	}

	h := e.do(call{method: http.MethodHead, path: "/api/icons/" + key, token: testToken})
	if h.Code != 200 || h.Body.Len() != 0 {
		t.Fatalf("head: %d body=%d", h.Code, h.Body.Len())
	}
}

func TestIconUploadIsReEncoded(t *testing.T) {
	e := newEnv(t)
	body := withChunk(testPNG(t, 192, 192, 1), "tEXt", []byte("Comment\x00secret-metadata"))
	key := IconKeyFor(body)
	if r := e.putIcon(key, body, testToken); r.code != http.StatusCreated {
		t.Fatalf("upload: %d %s", r.code, r.body)
	}
	g := e.do(call{method: http.MethodGet, path: "/api/icons/" + key, token: testToken})
	if bytes.Contains(g.Body.Bytes(), []byte("tEXt")) || bytes.Contains(g.Body.Bytes(), []byte("secret-metadata")) {
		t.Fatal("ancillary chunk survived re-encoding")
	}
}

func TestIconUploadValidation(t *testing.T) {
	good := testPNG(t, 192, 192, 2)
	var big bytes.Buffer
	big.Write(good)
	big.Write(bytes.Repeat([]byte{0}, MaxIconBytes))
	notPNG := []byte("GIF89a not a png at all")
	truncated := good[:len(good)/2]
	tests := []struct {
		name   string
		key    func([]byte) string
		body   []byte
		status int
		field  string
	}{
		{"wrong size", IconKeyFor, testPNG(t, 64, 64, 0), 422, "body"},
		{"not square", IconKeyFor, testPNG(t, 192, 100, 0), 422, "body"},
		{"not a png", IconKeyFor, notPNG, 422, "body"},
		{"empty body", IconKeyFor, nil, 422, "body"},
		{"truncated png", IconKeyFor, truncated, 422, "body"},
		{"too large", IconKeyFor, big.Bytes(), 413, ""},
		{"hash mismatch", func([]byte) string { return "custom_" + strings.Repeat("0", 32) }, good, 422, "key"},
		{"bad key", func([]byte) string { return "custom_xyz" }, good, 422, "key"},
		{"uppercase key", func(b []byte) string { return strings.ToUpper(IconKeyFor(b)) }, good, 422, "key"},
	}
	for _, tc := range tests {
		t.Run(tc.name, func(t *testing.T) {
			e := newEnv(t)
			key := tc.key(tc.body)
			r := e.putIcon(key, tc.body, testToken)
			if r.code != tc.status {
				t.Fatalf("status %d, want %d: %s", r.code, tc.status, r.body)
			}
			eb := decodeBytes[model.ErrorBody](t, r.body)
			if eb.RequestID == "" || eb.Code == "" {
				t.Fatalf("error body = %+v", eb)
			}
			if tc.field != "" && (len(eb.Details) != 1 || eb.Details[0].Field != tc.field) {
				t.Fatalf("details = %+v, want field %s", eb.Details, tc.field)
			}
			if g := e.do(call{method: http.MethodGet, path: "/api/icons/" + IconKeyFor(tc.body), token: testToken}); g.Code != 404 {
				t.Fatalf("rejected icon was stored: %d", g.Code)
			}
		})
	}
}

func TestIconUploadChunkedBodyOverCap(t *testing.T) {
	e := newEnv(t)
	body := bytes.Repeat([]byte{1}, MaxIconBytes+10)
	w := e.do(call{method: http.MethodPut, path: "/api/icons/" + IconKeyFor(body), token: testToken, body: body, chunk: true})
	if w.Code != http.StatusRequestEntityTooLarge {
		t.Fatalf("status %d: %s", w.Code, w.Body)
	}
}

func TestIconAuthAndRoutes(t *testing.T) {
	e := newEnv(t)
	body := testPNG(t, 192, 192, 3)
	key := IconKeyFor(body)
	if r := e.putIcon(key, body, testToken); r.code != 201 {
		t.Fatal(r.code)
	}
	tests := []struct {
		name   string
		c      call
		status int
	}{
		{"get without token", call{method: "GET", path: "/api/icons/" + key}, 401},
		{"get wrong token", call{method: "GET", path: "/api/icons/" + key, token: "nope"}, 401},
		{"put without token", call{method: "PUT", path: "/api/icons/" + key, body: body}, 401},
		{"head without token", call{method: "HEAD", path: "/api/icons/" + key}, 401},
		{"missing icon", call{method: "GET", path: "/api/icons/custom_" + strings.Repeat("a", 32), token: testToken}, 404},
		{"malformed key", call{method: "GET", path: "/api/icons/..%2Fx", token: testToken}, 404},
		{"no key", call{method: "GET", path: "/api/icons/", token: testToken}, 404},
		{"post not allowed", call{method: "POST", path: "/api/icons/" + key, token: testToken}, 405},
		{"delete not allowed", call{method: "DELETE", path: "/api/icons/" + key, token: testToken}, 405},
	}
	for _, tc := range tests {
		t.Run(tc.name, func(t *testing.T) {
			e2 := e
			if tc.status == 401 {
				e2 = e // limiter is per IP; stay under 5 failures
			}
			w := e2.do(tc.c)
			if w.Code != tc.status {
				t.Fatalf("status %d, want %d: %s", w.Code, tc.status, w.Body)
			}
		})
	}
}

func TestIconFailedAuthCountsTowardsRateLimit(t *testing.T) {
	e := newEnv(t)
	for i := 0; i < 5; i++ {
		e.do(call{method: "GET", path: "/api/icons/custom_" + strings.Repeat("a", 32), token: "bad"})
	}
	w := e.do(call{method: "GET", path: "/api/icons/custom_" + strings.Repeat("a", 32), token: testToken})
	if w.Code != http.StatusTooManyRequests {
		t.Fatalf("status %d", w.Code)
	}
}

func TestIconLogsNeverContainBodyOrToken(t *testing.T) {
	e := newEnv(t)
	body := withChunk(testPNG(t, 192, 192, 4), "tEXt", []byte("Comment\x00BODY-MARKER"))
	e.putIcon(IconKeyFor(body), body, testToken)
	e.putIcon(IconKeyFor(body), body, "wrong-token-XYZ")
	logs := e.logs.String()
	for _, bad := range []string{testToken, "wrong-token-XYZ", "BODY-MARKER", "PNG"} {
		if strings.Contains(logs, bad) {
			t.Fatalf("log contains %q:\n%s", bad, logs)
		}
	}
	var saw bool
	for _, rec := range e.logRecords() {
		if rec["path"] != nil && strings.HasPrefix(rec["path"].(string), "/api/icons/") && rec["request_id"] != "" && rec["status"] != nil {
			saw = true
		}
	}
	if !saw {
		t.Fatal("no access log line for the icon request")
	}
}

func TestIconContractFixtures(t *testing.T) {
	e := newEnv(t)
	body := readFixture(t, "icon_192.png")
	key := IconKeyFor(body)
	hdr := map[string]string{"X-Request-ID": reqID}
	w := e.do(call{method: http.MethodPut, path: "/api/icons/" + key, token: testToken, body: body, hdr: hdr})
	if w.Code != http.StatusCreated {
		t.Fatalf("status %d: %s", w.Code, w.Body)
	}
	sameJSON(t, w.Body.Bytes(), readFixture(t, "icon_put_response.json"))
	var fx iconPutBody
	strictDecode(t, readFixture(t, "icon_put_response.json"), &fx)
	if fx.Key != key {
		t.Fatalf("fixture key %s != hash of icon_192.png %s", fx.Key, key)
	}
}

func TestIconUnavailableDatabaseIs500(t *testing.T) {
	e := newEnv(t)
	body := testPNG(t, 192, 192, 5)
	_ = e.st.Close()
	if r := e.putIcon(IconKeyFor(body), body, testToken); r.code != 500 {
		t.Fatalf("put: %d", r.code)
	}
	if g := e.do(call{method: "GET", path: "/api/icons/" + IconKeyFor(body), token: testToken}); g.Code != 500 {
		t.Fatalf("get: %d", g.Code)
	}
}
