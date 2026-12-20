package model

import (
	"encoding/json"
	"errors"
	"os"
	"strings"
	"testing"
)

type costCase struct {
	Name       string  `json:"name"`
	Fields     []Field `json:"fields"`
	Formula    Group   `json:"formula"`
	ShapeValid bool    `json:"shape_valid"`
	CostMicros *int64  `json:"cost_micros"`
	Error      string  `json:"error"`
}

type costCases struct {
	Decimals struct {
		Valid   []string `json:"valid"`
		Invalid []string `json:"invalid"`
	} `json:"decimals"`
	Cases []costCase `json:"cases"`
}

func loadCostCases(t *testing.T) costCases {
	t.Helper()
	b, err := os.ReadFile("../../../contract/cost_cases.json")
	if err != nil {
		t.Fatal(err)
	}
	var c costCases
	if err := json.Unmarshal(b, &c); err != nil {
		t.Fatal(err)
	}
	if len(c.Cases) < 30 {
		t.Fatalf("only %d cases", len(c.Cases))
	}
	return c
}

// The contract fixture pins the results the Kotlin evaluator must produce too.
func TestComputeCostContractCases(t *testing.T) {
	for _, tc := range loadCostCases(t).Cases {
		t.Run(tc.Name, func(t *testing.T) {
			got, err := ComputeCost(&tc.Formula, tc.Fields)
			if tc.Error != "" {
				var ce *CostError
				if !errors.As(err, &ce) || ce.Code != tc.Error {
					t.Fatalf("err = %v, want code %q", err, tc.Error)
				}
			} else if err != nil || got != *tc.CostMicros {
				t.Fatalf("got %d err %v, want %d", got, err, *tc.CostMicros)
			}
			shape := len(ValidateFormula(&tc.Formula, tc.Fields)) == 0
			if shape != tc.ShapeValid {
				t.Fatalf("shape valid = %v, want %v (%v)", shape, tc.ShapeValid, ValidateFormula(&tc.Formula, tc.Fields))
			}
		})
	}
}

func TestComputeCostNilFormula(t *testing.T) {
	if _, err := ComputeCost(nil, nil); err == nil {
		t.Fatal("nil formula computed")
	}
}

func TestValidDecimalContractCases(t *testing.T) {
	c := loadCostCases(t)
	for _, s := range c.Decimals.Valid {
		if !ValidDecimal(s) {
			t.Errorf("%q rejected", s)
		}
	}
	for _, s := range c.Decimals.Invalid {
		if ValidDecimal(s) {
			t.Errorf("%q accepted", s)
		}
	}
	if ValidDecimal(strings.Repeat("0", 41)) {
		t.Error("41 characters accepted")
	}
}

func TestValidCurrency(t *testing.T) {
	for s, want := range map[string]bool{"SEK": true, "JPY": true, "sek": false, "SE": false, "SEKK": false, "S3K": false, "": false, "ÅÄÖ": false} {
		if ValidCurrency(s) != want {
			t.Errorf("%q = %v", s, !want)
		}
	}
}

const (
	u1 = "f0000001-0000-4000-8000-000000000001"
	u2 = "f0000001-0000-4000-8000-000000000002"
	u3 = "f0000001-0000-4000-8000-000000000003"
)

func TestValidateFields(t *testing.T) {
	ok := []Field{{u1, "Price", KindMoney, "46"}, {u2, "Pouches", KindNumber, "20"}, {u3, "Note", KindText, "hi"}}
	many := func(n int) []Field {
		var fs []Field
		for i := 0; i < n; i++ {
			fs = append(fs, Field{ID: u1[:len(u1)-2] + string(rune('a'+i/10)) + string(rune('0'+i%10)), Name: "n" + string(rune('a'+i)), Kind: KindNumber, Value: "1"})
		}
		return fs
	}
	tests := []struct {
		name   string
		fields []Field
		want   string // path of the first problem, "" = valid
	}{
		{"valid", ok, ""},
		{"none", nil, ""},
		{"ten fields", many(10), ""},
		{"eleven fields", many(11), ""},
		{"bad id", []Field{{"nope", "Price", KindMoney, "1"}}, "[0].id"},
		{"duplicate id", []Field{{u1, "A", KindNumber, "1"}, {u1, "B", KindNumber, "1"}}, "[1].id"},
		{"empty name", []Field{{u1, "", KindNumber, "1"}}, "[0].name"},
		{"blank name", []Field{{u1, "   ", KindNumber, "1"}}, "[0].name"},
		{"41 runes", []Field{{u1, strings.Repeat("å", 41), KindNumber, "1"}}, "[0].name"},
		{"40 runes", []Field{{u1, strings.Repeat("å", 40), KindNumber, "1"}}, ""},
		{"control in name", []Field{{u1, "a\nb", KindNumber, "1"}}, "[0].name"},
		{"invalid utf8 name", []Field{{u1, "a\xffb", KindNumber, "1"}}, "[0].name"},
		{"duplicate name by key", []Field{{u1, "Price", KindNumber, "1"}, {u2, " price ", KindNumber, "1"}}, "[1].name"},
		{"two money", []Field{{u1, "A", KindMoney, "1"}, {u2, "B", KindMoney, "1"}}, "[1].kind"},
		{"unknown kind", []Field{{u1, "A", "bool", "1"}}, "[0].kind"},
		{"empty number is unset", []Field{{u1, "A", KindNumber, ""}}, ""},
		{"negative number", []Field{{u1, "A", KindNumber, "-1"}}, "[0].value"},
		{"19 digits", []Field{{u1, "A", KindMoney, "1234567890123456789"}}, "[0].value"},
		{"comma decimal", []Field{{u1, "A", KindMoney, "2,30"}}, "[0].value"},
		{"text 200", []Field{{u1, "A", KindText, strings.Repeat("x", 200)}}, ""},
		{"text 201", []Field{{u1, "A", KindText, strings.Repeat("x", 201)}}, "[0].value"},
		{"text control", []Field{{u1, "A", KindText, "a\tb"}}, "[0].value"},
	}
	for _, tc := range tests {
		t.Run(tc.name, func(t *testing.T) {
			ps := ValidateFields(tc.fields)
			want := tc.want
			if tc.name == "eleven fields" {
				want = "" // path is the whole list
				if len(ps) != 1 {
					t.Fatalf("problems = %v", ps)
				}
				return
			}
			switch {
			case want == "" && len(ps) != 0:
				t.Fatalf("unexpected problems %v", ps)
			case want != "" && (len(ps) == 0 || ps[0].Path != want):
				t.Fatalf("problems = %v, want first at %q", ps, want)
			}
		})
	}
}

func TestValidateFormulaItemShapes(t *testing.T) {
	s := func(v string) *string { return &v }
	fields := []Field{{u1, "Price", KindMoney, "1"}, {u3, "Note", KindText, "x"}}
	tests := []struct {
		name string
		g    Group
		ok   bool
	}{
		{"field", Group{[]Item{{Field: s(u1)}}}, true},
		{"item with two members", Group{[]Item{{Field: s(u1), Const: s("1")}}}, false},
		{"empty item", Group{[]Item{{}}}, false},
		{"op in operand place", Group{[]Item{{Op: s("add")}}}, false},
		{"operand in op place", Group{[]Item{{Const: s("1")}, {Const: s("1")}, {Const: s("1")}}}, false},
		{"text field", Group{[]Item{{Field: s(u3)}}}, false},
		{"unknown field", Group{[]Item{{Field: s(u2)}}}, false},
		{"no items", Group{}, false},
		{"bad const", Group{[]Item{{Const: s("1e3")}}}, false},
		{"empty const", Group{[]Item{{Const: s("")}}}, false},
		{"unknown op", Group{[]Item{{Const: s("1")}, {Op: s("mod")}, {Const: s("1")}}}, false},
	}
	for _, tc := range tests {
		t.Run(tc.name, func(t *testing.T) {
			if got := len(ValidateFormula(&tc.g, fields)) == 0; got != tc.ok {
				t.Fatalf("valid = %v, want %v: %v", got, tc.ok, ValidateFormula(&tc.g, fields))
			}
		})
	}
}

func TestTrackerJSONPresence(t *testing.T) {
	tests := []struct {
		name, body          string
		fields, formula     bool
		wantFields, wantNil bool
	}{
		{"old client", `{"id":"x"}`, false, false, false, true},
		{"fields only", `{"fields":[]}`, true, false, true, true},
		{"explicit null formula", `{"fields":[],"cost_formula":null}`, true, true, true, true},
		{"null fields", `{"fields":null}`, true, false, false, true},
	}
	for _, tc := range tests {
		var tr Tracker
		if err := json.Unmarshal([]byte(tc.body), &tr); err != nil {
			t.Fatal(tc.name, err)
		}
		if tr.FieldsPresent != tc.fields || tr.FormulaPresent != tc.formula || (tr.Fields != nil) != tc.wantFields || (tr.CostFormula == nil) != tc.wantNil {
			t.Errorf("%s: %+v", tc.name, tr)
		}
	}
	out, err := json.Marshal(Tracker{ID: "x"})
	if err != nil || !strings.Contains(string(out), `"fields":[]`) || !strings.Contains(string(out), `"cost_formula":null`) {
		t.Fatalf("marshal = %s err %v", out, err)
	}
	var ev Event
	if err := json.Unmarshal([]byte(`{"utc_offset_minutes":0}`), &ev); err != nil || ev.CostPresent {
		t.Fatalf("event without cost keys: %+v %v", ev, err)
	}
	if err := json.Unmarshal([]byte(`{"utc_offset_minutes":0,"cost_micros":5,"currency":"SEK"}`), &ev); err != nil || !ev.CostPresent || *ev.CostMicros != 5 {
		t.Fatalf("event with cost: %+v %v", ev, err)
	}
	if err := json.Unmarshal([]byte(`{"utc_offset_minutes":0,"cost_micros":2.5}`), &ev); err == nil {
		t.Fatal("fractional micros decoded")
	}
}
