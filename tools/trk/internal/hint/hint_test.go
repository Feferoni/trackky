package hint

import "testing"

func TestFormat(t *testing.T) {
	tests := []struct {
		name  string
		lines []Line
		want  string
	}{
		{"one PC line", []Line{PC("/r", "mise run pi:setup")}, "On the PC (in /r):  mise run pi:setup"},
		{"commands line up", []Line{PC("/home/u/git/trackky", "mise run pi:setup -- --generate-env"), Pi("192.168.1.250", "$EDITOR /home/u/git/trackky/deploy/.env")},
			"On the PC (in /home/u/git/trackky):  mise run pi:setup -- --generate-env\n" +
				"On the Pi (ssh 192.168.1.250):       $EDITOR /home/u/git/trackky/deploy/.env"},
		{"none", nil, ""},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			if got := Format(tt.lines...); got != tt.want {
				t.Errorf("got:\n%s\nwant:\n%s", got, tt.want)
			}
		})
	}
}
