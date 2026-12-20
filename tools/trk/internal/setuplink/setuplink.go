// Package setuplink builds the trackky://setup link that carries the server address, the API
// token and the root CA fingerprint to the phone (see backlog/docs/pi-setup.md for the format).
package setuplink

import (
	"errors"
	"fmt"
	"net/url"
	"regexp"
	"strconv"
	"strings"

	"trackky/tools/trk/internal/envfile"
)

// Version is the link format version (`v=1`).
const Version = "1"

var hexRe = regexp.MustCompile(`^[0-9a-fA-F]{64}$`)

// Params are the values a link carries.
type Params struct {
	Host string
	Port int // 0 or 443: omitted from the URL
	// Remote is the optional second address (Tailscale IP or MagicDNS name). It uses the same Port.
	Remote string
	Token  string // 64 hex characters
	CA     string // SHA-256 of the root CA: 64 hex characters, colons allowed
}

// Link is the setup link. It contains the token: callers must not print or log it unasked.
func (p Params) Link() (string, error) {
	if !envfile.ValidHost(p.Host) {
		return "", errors.New("TRACKKY_HOST is missing or has unexpected characters")
	}
	if p.Port < 0 || p.Port > 65535 {
		return "", fmt.Errorf("HTTPS_PORT %d is out of range", p.Port)
	}
	if !hexRe.MatchString(p.Token) {
		return "", errors.New("API_TOKEN must be 64 hex characters (as `trk env gen` writes it)")
	}
	ca := strings.ReplaceAll(p.CA, ":", "")
	if !hexRe.MatchString(ca) {
		return "", errors.New("the root CA fingerprint is not 64 hex characters")
	}
	host := p.Host
	if strings.Contains(host, ":") {
		host = "[" + host + "]"
	}
	server := "https://" + host
	if p.Port != 0 && p.Port != 443 {
		server += ":" + strconv.Itoa(p.Port)
	}
	q := "v=" + Version +
		"&url=" + url.QueryEscape(server) +
		"&token=" + strings.ToLower(p.Token) +
		"&ca=" + strings.ToLower(ca)
	if p.Remote != "" {
		if !envfile.ValidHost(p.Remote) {
			return "", errors.New("TRACKKY_REMOTE_HOST has unexpected characters")
		}
		remote := p.Remote
		if strings.Contains(remote, ":") {
			remote = "[" + remote + "]"
		}
		if p.Port != 0 && p.Port != 443 {
			remote += ":" + strconv.Itoa(p.Port)
		}
		q += "&remote=" + url.QueryEscape(remote)
	}
	return "trackky://setup?" + q, nil
}
