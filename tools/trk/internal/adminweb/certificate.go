package adminweb

import (
	"net"
	"net/http"
	"strconv"
	"strings"
)

// caPath is where Caddy serves its root CA (see deploy/Caddyfile). It is public by nature.
const caPath = "/trackky-ca.crt"

// certSection is the install steps for one platform.
type certSection struct {
	ID, Title string
	Steps     []string
	Command   string // an optional trk command, shown after the steps
}

// certView is everything the Certificate page shows. It is built from public data only: the host,
// port and CA fingerprint of the setup link file, never the file's token or link.
type certView struct {
	URL         string // absolute download URL, "" when no host is known
	Fingerprint string // "" when the helper has not published one
	Sections    []certSection
}

var certSections = map[string]certSection{
	"android": {ID: "android", Title: "Android", Steps: []string{
		"Download the certificate with the link above (it lands in Downloads).",
		"Open Settings, Security (or Security and privacy), Encryption and credentials, Install a certificate, CA certificate.",
		"Tap Install anyway, then pick trackky-ca.crt from Downloads.",
		"Android needs a screen lock for this. Chrome uses the system store; Firefox has its own (see Firefox).",
	}},
	"windows": {ID: "windows", Title: "Windows", Steps: []string{
		"Download the certificate with the link above and double-click it.",
		"Choose Install Certificate, Current User, then Place all certificates in the following store, Browse, Trusted Root Certification Authorities.",
		"Finish and confirm the security dialog. Restart the browser.",
		"Or, from WSL in the trackky checkout, run the command below (it checks the fingerprint first and asks Windows once).",
	}, Command: "mise run ca:install:windows"},
	"ios": {ID: "ios", Title: "iPhone and iPad", Steps: []string{
		"Open the download link in Safari and allow the configuration profile to download.",
		"Open Settings, tap Profile Downloaded, then Install.",
		"Then open Settings, General, About, Certificate Trust Settings, and switch on full trust for the trackky certificate.",
	}},
	"firefox": {ID: "firefox", Title: "Firefox", Steps: []string{
		"Firefox keeps its own certificate store and ignores the system one.",
		"Open the download link: Firefox asks what to trust. Tick Trust this CA to identify websites and confirm.",
		"Or open Settings, Privacy and Security, View Certificates, Authorities, Import, and tick the same box.",
	}},
}

// platformOrder puts the visitor's platform first (from the User-Agent, no JavaScript) and the rest after it.
func platformOrder(ua string) []string {
	first := "windows"
	switch {
	case strings.Contains(ua, "Android"):
		first = "android"
	case strings.Contains(ua, "iPhone"), strings.Contains(ua, "iPad"), strings.Contains(ua, "iPod"):
		first = "ios"
	case strings.Contains(ua, "Windows"):
		first = "windows"
	}
	order := []string{first}
	if strings.Contains(ua, "Firefox/") && first != "android" && first != "ios" {
		order = append(order, "firefox")
	}
	for _, id := range []string{"android", "windows", "ios", "firefox"} {
		if !contains(order, id) {
			order = append(order, id)
		}
	}
	return order
}

// caURL is the absolute download URL: the host and port of the setup link file, else the request's own Host.
func caURL(host string, port int, reqHost string) string {
	h := host
	switch {
	case h != "" && port > 0 && port != 443:
		h = net.JoinHostPort(host, strconv.Itoa(port))
	case h != "" && strings.Contains(h, ":"):
		h = "[" + h + "]"
	case h == "":
		h = reqHost
	}
	if h == "" {
		return ""
	}
	return "https://" + h + caPath
}

// certificatePage is public: the CA certificate is not secret.
func (s *Server) certificatePage(w http.ResponseWriter, r *http.Request) {
	var host, fp string
	var port int
	if l, err := s.spool.link(); err != nil {
		s.cfg.Log.Error("setup link unreadable", "request_id", info(r).id)
	} else if l != nil {
		host, port, fp = l.Host, l.Port, l.CA
	}
	cv := &certView{URL: caURL(host, port, r.Host), Fingerprint: fp}
	for _, id := range platformOrder(r.UserAgent()) {
		cv.Sections = append(cv.Sections, certSections[id])
	}
	v := view{Page: "certificate", Title: "Certificate", Cert: cv}
	if cv.URL != "" {
		if svg, err := qrSVG(cv.URL, "QR code for the certificate download link"); err == nil {
			v.QR = svg
		}
	}
	if c, err := r.Cookie(cookieName); err == nil {
		if se := s.sess.get(c.Value, s.now()); se != nil {
			v.CSRF = se.csrf // a signed-in visitor keeps the navigation bar
		}
	}
	s.render(w, r, http.StatusOK, v)
}
