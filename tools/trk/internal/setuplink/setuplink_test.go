package setuplink

import (
	"net/url"
	"strings"
	"testing"
)

var (
	tok = strings.Repeat("ab", 32)
	ca  = strings.Repeat("0F", 32)
)

func TestLinkFormat(t *testing.T) {
	got, err := Params{Host: "192.168.1.50", Port: 8443, Token: strings.ToUpper(tok), CA: ca}.Link()
	if err != nil {
		t.Fatal(err)
	}
	want := "trackky://setup?v=1&url=https%3A%2F%2F192.168.1.50%3A8443&token=" + tok + "&ca=" + strings.ToLower(ca)
	if got != want {
		t.Errorf("link = %s\nwant   %s", got, want)
	}
	u, err := url.Parse(got)
	if err != nil || u.Scheme != "trackky" || u.Host != "setup" {
		t.Fatalf("not parseable: %v %+v", err, u)
	}
	q := u.Query()
	if q.Get("url") != "https://192.168.1.50:8443" || q.Get("v") != "1" || len(q) != 4 {
		t.Errorf("query = %v", q)
	}
}

func TestDefaultPortOmittedAndColonsAccepted(t *testing.T) {
	colon := strings.TrimSuffix(strings.Repeat("0F:", 32), ":")
	for _, port := range []int{0, 443} {
		got, err := Params{Host: "pi.lan", Port: port, Token: tok, CA: colon}.Link()
		if err != nil {
			t.Fatal(err)
		}
		if !strings.Contains(got, "url=https%3A%2F%2Fpi.lan&") || !strings.HasSuffix(got, "&ca="+strings.ToLower(ca)) {
			t.Errorf("port %d: %s", port, got)
		}
	}
}

func TestIPv6HostIsBracketed(t *testing.T) {
	got, err := Params{Host: "fd00::1", Port: 8443, Token: tok, CA: ca}.Link()
	if err != nil || !strings.Contains(got, url.QueryEscape("https://[fd00::1]:8443")) {
		t.Errorf("%s %v", got, err)
	}
}

func TestInvalidInputs(t *testing.T) {
	good := Params{Host: "pi.lan", Port: 443, Token: tok, CA: ca}
	for name, mod := range map[string]func(*Params){
		"empty host":     func(p *Params) { p.Host = "" },
		"host with &":    func(p *Params) { p.Host = "a&b" },
		"host with path": func(p *Params) { p.Host = "a/b" },
		"negative port":  func(p *Params) { p.Port = -1 },
		"huge port":      func(p *Params) { p.Port = 70000 },
		"short token":    func(p *Params) { p.Token = "abcd" },
		"non-hex token":  func(p *Params) { p.Token = strings.Repeat("zz", 32) },
		"empty token":    func(p *Params) { p.Token = "" },
		"short ca":       func(p *Params) { p.CA = "ab" },
		"empty ca":       func(p *Params) { p.CA = "" },
	} {
		p := good
		mod(&p)
		if _, err := p.Link(); err == nil {
			t.Errorf("%s: accepted", name)
		}
	}
	if _, err := good.Link(); err != nil {
		t.Fatal(err)
	}
}

func TestErrorsDoNotContainTheToken(t *testing.T) {
	_, err := Params{Host: "pi.lan", Token: "secret-not-hex", CA: ca}.Link()
	if err == nil || strings.Contains(err.Error(), "secret-not-hex") {
		t.Errorf("err = %v", err)
	}
}

func TestRemoteParameter(t *testing.T) {
	tests := []struct {
		name    string
		p       Params
		want    string // expected remote= value after unescaping; "" = parameter absent
		wantErr bool
	}{
		{"absent", Params{Host: "pi.lan", Port: 8443}, "", false},
		{"ip with custom port", Params{Host: "pi.lan", Port: 8443, Remote: "100.64.1.2"}, "100.64.1.2:8443", false},
		{"default port omitted", Params{Host: "pi.lan", Port: 443, Remote: "pi.tail1.ts.net"}, "pi.tail1.ts.net", false},
		{"port unset", Params{Host: "pi.lan", Remote: "pi.tail1.ts.net"}, "pi.tail1.ts.net", false},
		{"ipv6 bracketed", Params{Host: "pi.lan", Port: 8443, Remote: "fd7a:115c::1"}, "[fd7a:115c::1]:8443", false},
		{"path", Params{Host: "pi.lan", Remote: "a/b"}, "", true},
		{"userinfo", Params{Host: "pi.lan", Remote: "u@h"}, "", true},
		{"query", Params{Host: "pi.lan", Remote: "h?x=1"}, "", true},
		{"ampersand", Params{Host: "pi.lan", Remote: "a&b"}, "", true},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			tt.p.Token, tt.p.CA = tok, ca
			link, err := tt.p.Link()
			if tt.wantErr {
				if err == nil {
					t.Fatalf("want error, got %s", link)
				}
				return
			}
			if err != nil {
				t.Fatal(err)
			}
			u, _ := url.Parse(link)
			q := u.Query()
			if q.Get("remote") != tt.want {
				t.Errorf("remote = %q, want %q", q.Get("remote"), tt.want)
			}
			if _, has := q["remote"]; has != (tt.want != "") {
				t.Errorf("remote present = %v", has)
			}
		})
	}
}
