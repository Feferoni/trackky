package agent

import (
	"bytes"
	"encoding/json"
	"errors"
	"fmt"
	"net"
	"regexp"
	"strings"
)

// MaxRequestBytes is the largest request file the helper reads.
const MaxRequestBytes = 16 * 1024

// Actions are the only things the helper does.
const (
	ActStatus      = "status"
	ActRestart     = "restart"
	ActRegenToken  = "regen_token"
	ActGrafanaPass = "set_grafana_password"
	ActAdminPass   = "set_admin_password"
	ActSetPorts    = "set_ports"
	ActConfirm     = "confirm"
	ActPublishLink = "publish_setup_link"
)

// Request is the JSON in <spool>/requests/<id>.json. Args depends on Action (see the structs below).
type Request struct {
	ID     string          `json:"id"`
	Action string          `json:"action"`
	Args   json.RawMessage `json:"args,omitempty"`
}

// RestartArgs: Service is one of Services, or empty for every service.
type RestartArgs struct {
	Service string `json:"service"`
}

// PasswordArgs is used by set_grafana_password and set_admin_password.
type PasswordArgs struct {
	Password string `json:"password"`
}

// PortsArgs of set_ports: every field is optional, at least one must be given. RemoteHost may be
// an empty string to clear the remote address.
type PortsArgs struct {
	HTTPSPort  *int    `json:"https_port,omitempty"`
	HTTPPort   *int    `json:"http_port,omitempty"`
	BindAddr   *string `json:"bind_addr,omitempty"`
	Host       *string `json:"host,omitempty"`
	RemoteHost *string `json:"remote_host,omitempty"`
}

// Services the restart action accepts (the compose service names).
var Services = []string{"caddy", "trackky-server", "grafana", "trackky-admin"}

var (
	uuidRe     = regexp.MustCompile(`^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$`)
	requestRe  = regexp.MustCompile(`^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\.json$`)
	hostnameRe = regexp.MustCompile(`^[A-Za-z0-9]([A-Za-z0-9-]{0,61}[A-Za-z0-9])?(\.[A-Za-z0-9]([A-Za-z0-9-]{0,61}[A-Za-z0-9])?)*$`)
)

// ParseRequest decodes one request strictly: no unknown fields, no trailing data, a UUID id and
// a known action.
func ParseRequest(b []byte) (Request, error) {
	var r Request
	if err := decodeStrict(b, &r); err != nil {
		return Request{}, fmt.Errorf("malformed request: %w", err)
	}
	if !uuidRe.MatchString(r.ID) {
		return Request{}, errors.New("id must be a lowercase UUID")
	}
	switch r.Action {
	case ActStatus, ActRestart, ActRegenToken, ActGrafanaPass, ActAdminPass, ActSetPorts, ActConfirm, ActPublishLink:
	default:
		return r, errUnknownAction
	}
	return r, nil
}

var errUnknownAction = errors.New("unknown action")

func decodeStrict(b []byte, v any) error {
	dec := json.NewDecoder(bytes.NewReader(b))
	dec.DisallowUnknownFields()
	if err := dec.Decode(v); err != nil {
		return err
	}
	if dec.More() {
		return errors.New("trailing data")
	}
	return nil
}

// decodeArgs decodes args into v; absent args decode as an empty object.
func decodeArgs(raw json.RawMessage, v any) error {
	if len(bytes.TrimSpace(raw)) == 0 || string(bytes.TrimSpace(raw)) == "null" {
		raw = []byte("{}")
	}
	if err := decodeStrict(raw, v); err != nil {
		return fmt.Errorf("bad args: %w", err)
	}
	return nil
}

func validPort(p int) bool { return p >= 1 && p <= 65535 }

// validAddr reports whether s is a hostname or an IP address (no port, no scheme).
func validAddr(s string) bool {
	if s == "" || len(s) > 253 {
		return false
	}
	if net.ParseIP(s) != nil {
		return true
	}
	return hostnameRe.MatchString(s) && !strings.HasPrefix(s, "-")
}
