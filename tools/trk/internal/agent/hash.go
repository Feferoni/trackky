package agent

import (
	"crypto/pbkdf2"
	"crypto/rand"
	"crypto/sha256"
	"crypto/subtle"
	"encoding/base64"
	"errors"
	"fmt"
	"io"
	"strconv"
	"strings"
)

// Admin password hashes look like `pbkdf2-sha256:<iterations>:<salt>:<hash>` (salt and hash are
// unpadded base64url). The format has no `$`, because docker compose interpolates `$` in .env
// values. The admin web page uses VerifyPassword to check a login.
const (
	hashScheme     = "pbkdf2-sha256"
	hashIterations = 600_000
	maxIterations  = 5_000_000
	hashKeyLen     = 32
	saltLen        = 16
)

var b64 = base64.RawURLEncoding

// HashPassword hashes a password with a fresh random salt (from r; crypto/rand when nil).
func HashPassword(password string, r io.Reader) (string, error) {
	return hashWith(password, r, hashIterations)
}

func hashWith(password string, r io.Reader, iter int) (string, error) {
	if r == nil {
		r = rand.Reader
	}
	salt := make([]byte, saltLen)
	if _, err := io.ReadFull(r, salt); err != nil {
		return "", fmt.Errorf("random: %w", err)
	}
	key, err := pbkdf2.Key(sha256.New, password, salt, iter, hashKeyLen)
	if err != nil {
		return "", err
	}
	return strings.Join([]string{hashScheme, strconv.Itoa(iter), b64.EncodeToString(salt), b64.EncodeToString(key)}, ":"), nil
}

// VerifyPassword checks a password against a hash from HashPassword in constant time. A malformed
// hash never matches (and is reported as an error).
func VerifyPassword(hash, password string) (bool, error) {
	parts := strings.Split(hash, ":")
	if len(parts) != 4 || parts[0] != hashScheme {
		return false, errors.New("unsupported password hash")
	}
	iter, err := strconv.Atoi(parts[1])
	if err != nil || iter < 1 || iter > maxIterations {
		return false, errors.New("bad iteration count in password hash")
	}
	salt, err := b64.DecodeString(parts[2])
	if err != nil || len(salt) == 0 {
		return false, errors.New("bad salt in password hash")
	}
	want, err := b64.DecodeString(parts[3])
	if err != nil || len(want) == 0 {
		return false, errors.New("bad hash in password hash")
	}
	got, err := pbkdf2.Key(sha256.New, password, salt, iter, len(want))
	if err != nil {
		return false, err
	}
	return subtle.ConstantTimeCompare(got, want) == 1, nil
}

// ValidPassword checks a new password: 16 to 128 visible ASCII characters, none of which compose
// or the .env syntax would treat specially ($ " ' \ # `) and no spaces.
func ValidPassword(p string) error {
	if len(p) < 16 {
		return errors.New("the password must be at least 16 characters")
	}
	if len(p) > 128 {
		return errors.New("the password must be at most 128 characters")
	}
	for i := 0; i < len(p); i++ {
		c := p[i]
		if c < 0x21 || c > 0x7e || strings.IndexByte("$\"'\\#`", c) >= 0 {
			return errors.New("the password may only use visible ASCII characters without spaces and without $ \" ' \\ # `")
		}
	}
	return nil
}
