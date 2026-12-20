package qrterm

import (
	"image"
	"image/color"
	"regexp"
	"strings"
	"testing"

	"github.com/makiuchi-d/gozxing"
	"github.com/makiuchi-d/gozxing/qrcode"
)

const sample = "trackky://setup?v=1&url=https%3A%2F%2F192.168.1.50%3A8443&token=" +
	"0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef&ca=" +
	"fedcba9876543210fedcba9876543210fedcba9876543210fedcba9876543210"

var ansi = regexp.MustCompile("\x1b\\[[0-9;]*m")

// parseRendered turns Render's output back into modules (quiet zone removed).
func parseRendered(t *testing.T, out string) [][]bool {
	t.Helper()
	lines := strings.Split(strings.TrimRight(out, "\n"), "\n")
	var rows [][]bool
	for _, l := range lines {
		runes := []rune(ansi.ReplaceAllString(l, ""))
		top, bottom := make([]bool, len(runes)), make([]bool, len(runes))
		for x, r := range runes {
			switch r {
			case '█':
				top[x], bottom[x] = true, true
			case '▀':
				top[x] = true
			case '▄':
				bottom[x] = true
			case ' ':
			default:
				t.Fatalf("unexpected rune %q", r)
			}
		}
		rows = append(rows, top, bottom)
	}
	return rows
}

func decode(t *testing.T, rows [][]bool) string {
	t.Helper()
	const scale = 4
	h, w := len(rows), len(rows[0])
	img := image.NewGray(image.Rect(0, 0, w*scale, h*scale))
	for y := 0; y < h*scale; y++ {
		for x := 0; x < w*scale; x++ {
			c := color.Gray{Y: 255}
			if rows[y/scale][x/scale] {
				c = color.Gray{Y: 0}
			}
			img.SetGray(x, y, c)
		}
	}
	bmp, err := gozxing.NewBinaryBitmapFromImage(img)
	if err != nil {
		t.Fatal(err)
	}
	res, err := qrcode.NewQRCodeReader().Decode(bmp, nil)
	if err != nil {
		t.Fatalf("decode: %v", err)
	}
	return res.GetText()
}

func TestRoundTrip(t *testing.T) {
	for _, text := range []string{sample, "short", strings.Repeat("x", 300)} {
		out, err := Render(text)
		if err != nil {
			t.Fatal(err)
		}
		if got := decode(t, parseRendered(t, out)); got != text {
			t.Errorf("decoded %q, want %q", got, text)
		}
	}
}

func TestRenderShape(t *testing.T) {
	m, err := Matrix(sample)
	if err != nil {
		t.Fatal(err)
	}
	out := draw(m)
	lines := strings.Split(strings.TrimRight(out, "\n"), "\n")
	if want := (len(m) + 2*quiet + 1) / 2; len(lines) != want {
		t.Errorf("%d lines, want %d", len(lines), want)
	}
	if !strings.HasPrefix(lines[0], "\x1b[30;47m") || !strings.HasSuffix(lines[0], "\x1b[0m") {
		t.Errorf("colors are not set and reset per line: %q", lines[0])
	}
	// the three finder patterns: top-left corner module is dark
	if !m[0][0] || !m[0][len(m)-1] || !m[len(m)-1][0] {
		t.Error("finder pattern corners are not dark")
	}
}

func TestTooLongText(t *testing.T) {
	if _, err := Render(strings.Repeat("x", 10000)); err == nil {
		t.Error("expected an error for text that does not fit")
	}
}
