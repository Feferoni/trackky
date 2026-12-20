// Package qrterm renders a QR code in a terminal with half-block characters. The code is drawn
// black on white whatever the terminal theme is, so phone cameras read it on dark terminals too.
package qrterm

import (
	"strings"

	"rsc.io/qr"
)

const quiet = 3 // quiet-zone width in modules

// Matrix encodes text and returns the modules (true = dark), without a quiet zone.
func Matrix(text string) ([][]bool, error) {
	code, err := qr.Encode(text, qr.M)
	if err != nil {
		return nil, err
	}
	m := make([][]bool, code.Size)
	for y := range m {
		m[y] = make([]bool, code.Size)
		for x := range m[y] {
			m[y][x] = code.Black(x, y)
		}
	}
	return m, nil
}

// Render returns the terminal text of a QR code for text: two module rows per text line.
func Render(text string) (string, error) {
	m, err := Matrix(text)
	if err != nil {
		return "", err
	}
	return draw(m), nil
}

func draw(m [][]bool) string {
	n := len(m) + 2*quiet
	dark := func(x, y int) bool {
		x, y = x-quiet, y-quiet
		return x >= 0 && y >= 0 && y < len(m) && x < len(m) && m[y][x]
	}
	var b strings.Builder
	for y := 0; y < n; y += 2 {
		b.WriteString("\x1b[30;47m") // black on white
		for x := 0; x < n; x++ {
			switch top, bottom := dark(x, y), dark(x, y+1); {
			case top && bottom:
				b.WriteString("█")
			case top:
				b.WriteString("▀")
			case bottom:
				b.WriteString("▄")
			default:
				b.WriteByte(' ')
			}
		}
		b.WriteString("\x1b[0m\n")
	}
	return b.String()
}
