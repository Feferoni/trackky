package adminweb

import (
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"io/fs"
	"os"
	"path/filepath"
	"regexp"

	"trackky/tools/trk/internal/agent"
)

var uuidRe = regexp.MustCompile(`^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$`)

// spool is the page's only way to act: it writes request files and reads results and the setup link.
type spool struct{ dir string }

func (s spool) requests() string { return filepath.Join(s.dir, "requests") }
func (s spool) results() string  { return filepath.Join(s.dir, "results") }
func (s spool) linkFile() string { return filepath.Join(s.dir, "link", "setup-link.json") }

func newUUID(r io.Reader) (string, error) {
	var b [16]byte
	if _, err := io.ReadFull(r, b[:]); err != nil {
		return "", err
	}
	b[6] = b[6]&0x0f | 0x40
	b[8] = b[8]&0x3f | 0x80
	return fmt.Sprintf("%x-%x-%x-%x-%x", b[0:4], b[4:6], b[6:8], b[8:10], b[10:]), nil
}

// submit writes <id>.json.tmp, then renames it to <id>.json (the helper ignores *.tmp).
func (s spool) submit(id, action string, args any) error {
	req := agent.Request{ID: id, Action: action}
	if args != nil {
		raw, err := json.Marshal(args)
		if err != nil {
			return err
		}
		req.Args = raw
	}
	body, err := json.Marshal(req)
	if err != nil {
		return err
	}
	if len(body) > agent.MaxRequestBytes {
		return errors.New("request too large")
	}
	final := filepath.Join(s.requests(), id+".json")
	tmp := final + ".tmp"
	f, err := os.OpenFile(tmp, os.O_WRONLY|os.O_CREATE|os.O_EXCL, 0o600)
	if err != nil {
		return err
	}
	_, werr := f.Write(body)
	cerr := f.Close()
	if werr != nil || cerr != nil {
		_ = os.Remove(tmp)
		return errors.Join(werr, cerr)
	}
	if err := os.Rename(tmp, final); err != nil {
		_ = os.Remove(tmp)
		return err
	}
	return nil
}

// result reads the helper's answer; (nil, nil) means there is none yet.
func (s spool) result(id string) (*agent.Result, error) {
	if !uuidRe.MatchString(id) {
		return nil, errors.New("bad id")
	}
	b, err := os.ReadFile(filepath.Join(s.results(), id+".json"))
	if errors.Is(err, fs.ErrNotExist) {
		return nil, nil
	}
	if err != nil {
		return nil, err
	}
	var r agent.Result
	if err := json.Unmarshal(b, &r); err != nil {
		return nil, fmt.Errorf("unreadable result: %w", err)
	}
	return &r, nil
}

// link reads the setup-link data; (nil, nil) means the helper has not published it.
func (s spool) link() (*agent.LinkFile, error) {
	b, err := os.ReadFile(s.linkFile())
	if errors.Is(err, fs.ErrNotExist) {
		return nil, nil
	}
	if err != nil {
		return nil, err
	}
	var l agent.LinkFile
	if err := json.Unmarshal(b, &l); err != nil {
		return nil, fmt.Errorf("unreadable setup link file: %w", err)
	}
	return &l, nil
}
