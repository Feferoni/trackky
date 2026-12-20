package agent

import (
	"bytes"
	"strings"
	"testing"
)

func TestHashRoundTrip(t *testing.T) {
	h, err := HashPassword("a-long-enough-password", bytes.NewReader(bytes.Repeat([]byte{7}, 16)))
	if err != nil {
		t.Fatal(err)
	}
	if strings.ContainsAny(h, "$ \"'#") || !strings.HasPrefix(h, "pbkdf2-sha256:600000:") {
		t.Errorf("hash = %q", h)
	}
	for pw, want := range map[string]bool{"a-long-enough-password": true, "a-long-enough-passwor": false, "": false} {
		got, err := VerifyPassword(h, pw)
		if err != nil || got != want {
			t.Errorf("Verify(%q) = %v, %v", pw, got, err)
		}
	}
}

func TestHashUsesFreshSalts(t *testing.T) {
	a, _ := hashWith("same-password-here", nil, 10)
	b, _ := hashWith("same-password-here", nil, 10)
	if a == b {
		t.Error("two hashes of one password are equal")
	}
}

func TestHashRandomFailure(t *testing.T) {
	if _, err := HashPassword("a-long-enough-password", bytes.NewReader([]byte{1})); err == nil {
		t.Error("short random source accepted")
	}
}

func TestVerifyRejectsMalformedHashes(t *testing.T) {
	tests := []string{
		"", "plain", "bcrypt:10:AA:AA", "pbkdf2-sha256:10:AA", "pbkdf2-sha256:x:AA:AA", "pbkdf2-sha256:0:AA:AA",
		"pbkdf2-sha256:99999999:AA:AA", "pbkdf2-sha256:10::AA", "pbkdf2-sha256:10:AA:", "pbkdf2-sha256:10:!!:AA", "pbkdf2-sha256:10:AA:!!",
	}
	for _, h := range tests {
		if ok, err := VerifyPassword(h, "pw"); ok || err == nil {
			t.Errorf("Verify(%q) = %v, %v", h, ok, err)
		}
	}
}

func TestValidPassword(t *testing.T) {
	tests := []struct {
		pw string
		ok bool
	}{
		{"0123456789abcdef", true},
		{"0123456789abcde", false},
		{strings.Repeat("a", 128), true},
		{strings.Repeat("a", 129), false},
		{"0123456789abcdef$", false},
		{"0123456789abcdef\"", false},
		{"0123456789abcdef'", false},
		{"0123456789abcdef\\", false},
		{"0123456789abcdef#", false},
		{"0123456789abcdef`", false},
		{"0123456789 abcdef", false},
		{"0123456789abcdef\n", false},
		{"0123456789abcdéf", false},
		{"Pa55-w0rd_with.punct!@%^&*()=+[]{};:,<>/?~|", true},
	}
	for _, tt := range tests {
		if err := ValidPassword(tt.pw); (err == nil) != tt.ok {
			t.Errorf("ValidPassword(%q) = %v, want ok=%v", tt.pw, err, tt.ok)
		}
	}
}
