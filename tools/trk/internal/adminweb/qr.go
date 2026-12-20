package adminweb

import (
	"fmt"
	"html/template"
	"strings"

	"trackky/tools/trk/internal/qrterm"
)

// qrSVG draws text as a QR code: one inline SVG (black on white, with a quiet zone), so the page
// needs no image files and no external sources.
func qrSVG(text, label string) (template.HTML, error) {
	m, err := qrterm.Matrix(text)
	if err != nil {
		return "", err
	}
	const quiet = 4
	n := len(m) + 2*quiet
	var path strings.Builder
	for y, row := range m {
		for x := 0; x < len(row); {
			if !row[x] {
				x++
				continue
			}
			start := x
			for x < len(row) && row[x] {
				x++
			}
			fmt.Fprintf(&path, "M%d %dh%dv1h-%dz", start+quiet, y+quiet, x-start, x-start)
		}
	}
	// Only integers and fixed text go into the markup, so there is nothing to escape.
	return template.HTML(fmt.Sprintf(
		`<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 %[1]d %[1]d" width="320" height="320" role="img" aria-label="%[3]s" shape-rendering="crispEdges"><rect width="%[1]d" height="%[1]d" fill="#fff"/><path d="%[2]s" fill="#000"/></svg>`,
		n, path.String(), template.HTMLEscapeString(label))), nil //nolint:gosec // built from integers only
}
