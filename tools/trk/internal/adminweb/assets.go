package adminweb

import (
	"embed"
	"encoding/json"
	"net/http"
)

//go:embed static/icon.svg static/icon-32.png static/apple-touch-icon.png static/icon-192.png static/icon-512.png
var staticFS embed.FS

// asset is one public file: the icons and the web app manifest. They are not secret and the login
// page needs them, so they are served without a session.
type asset struct {
	name, file, ctype string
}

var assets = []asset{
	{"icon.svg", "static/icon.svg", "image/svg+xml"},
	{"icon-32.png", "static/icon-32.png", "image/png"},
	{"apple-touch-icon.png", "static/apple-touch-icon.png", "image/png"},
	{"icon-192.png", "static/icon-192.png", "image/png"},
	{"icon-512.png", "static/icon-512.png", "image/png"},
}

// assetCache lets browsers keep the icons for a day; they only change with a new release.
const assetCache = "public, max-age=86400"

func serveBytes(ctype string, body []byte) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		h := w.Header()
		h.Set("Content-Type", ctype)
		h.Set("Cache-Control", assetCache)
		if r.Method == http.MethodHead {
			return
		}
		_, _ = w.Write(body)
	}
}

func manifestJSON() []byte {
	type icon struct {
		Src     string `json:"src"`
		Sizes   string `json:"sizes"`
		Type    string `json:"type"`
		Purpose string `json:"purpose"`
	}
	b, err := json.Marshal(map[string]any{
		"name": "trackky admin", "short_name": "trackky admin",
		"start_url": Base + "/", "scope": Base + "/", "display": "standalone",
		"background_color": "#ffffff", "theme_color": "#ffffff",
		"icons": []icon{
			{Base + "/icon-192.png", "192x192", "image/png", "any"},
			{Base + "/icon-512.png", "512x512", "image/png", "any"},
		},
	})
	if err != nil {
		panic(err)
	}
	return b
}

// registerAssets adds the public routes (GET and HEAD only; other methods get 405 from the mux).
func (s *Server) registerAssets(m *http.ServeMux) {
	for _, a := range assets {
		b, err := staticFS.ReadFile(a.file)
		if err != nil {
			panic(err)
		}
		m.HandleFunc("GET "+Base+"/"+a.name, serveBytes(a.ctype, b))
	}
	m.HandleFunc("GET "+Base+"/manifest.webmanifest", serveBytes("application/manifest+json", manifestJSON()))
}
