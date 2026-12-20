package model

import (
	"encoding/json"
	"fmt"
	"math/big"
	"strings"
	"unicode"
	"unicode/utf8"
)

// Limits for tracker fields, cost formulas and stamped costs (task 043; see backlog/docs/api.md).
const (
	MaxFields         = 10
	MaxFieldNameRunes = 40
	MaxTextRunes      = 200
	MaxDecimalChars   = 40
	MaxSigDigits      = 18
	MaxOperands       = 20
	MaxDepth          = 4
	// MaxCostMicros is the cost cap (one million currency units) in micros.
	MaxCostMicros = 1_000_000_000_000
	// MicrosPerUnit is how many micros make one currency unit.
	MicrosPerUnit = 1_000_000
)

// Field kinds.
const (
	KindMoney  = "money"
	KindNumber = "number"
	KindText   = "text"
)

// Formula operators.
const (
	OpAdd = "add"
	OpSub = "sub"
	OpMul = "mul"
	OpDiv = "div"
)

// Field is one user-defined field of a tracker. Money and number values are decimal strings
// (never floats); an empty value means "not set". Text values are free text.
type Field struct {
	ID    string `json:"id"`
	Name  string `json:"name"`
	Kind  string `json:"kind"`
	Value string `json:"value"`
}

// Item is one element of a Group: exactly one of its members is set.
type Item struct {
	Field *string `json:"field,omitempty"`
	Const *string `json:"const,omitempty"`
	Group *Group  `json:"group,omitempty"`
	Op    *string `json:"op,omitempty"`
}

// Group is a bracketed list of operand, op, operand, ... (odd length).
type Group struct {
	Items []Item `json:"items"`
}

// Problem is one validation problem with a path relative to the validated value.
type Problem struct {
	Path    string
	Message string
}

// NameKey is what two field names are compared by: trimmed and lower-cased.
func NameKey(s string) string { return strings.ToLower(strings.TrimSpace(s)) }

// ValidDecimal reports whether s is a non-negative decimal string (digits, optionally "." and more
// digits) of at most MaxDecimalChars characters and MaxSigDigits significant digits.
// Significant digits are the digits left after removing the point and leading zeros.
func ValidDecimal(s string) bool {
	if s == "" || len(s) > MaxDecimalChars {
		return false
	}
	dot := strings.IndexByte(s, '.')
	if dot == 0 || dot == len(s)-1 {
		return false
	}
	for i := 0; i < len(s); i++ {
		c := s[i]
		if c == '.' && i == dot {
			continue
		}
		if c < '0' || c > '9' {
			return false
		}
	}
	digits := strings.TrimLeft(strings.Replace(s, ".", "", 1), "0")
	return len(digits) <= MaxSigDigits
}

func parseDecimal(s string) (*big.Rat, bool) {
	if !ValidDecimal(s) {
		return nil, false
	}
	r, ok := new(big.Rat).SetString(s)
	return r, ok
}

func validText(s string, max int) bool {
	return utf8.ValidString(s) && utf8.RuneCountInString(s) <= max && strings.IndexFunc(s, unicode.IsControl) < 0
}

// ValidateFields checks a tracker's fields. Paths look like "[2].name".
func ValidateFields(fields []Field) []Problem {
	var ps []Problem
	add := func(p, m string) { ps = append(ps, Problem{p, m}) }
	if len(fields) > MaxFields {
		add("", fmt.Sprintf("at most %d fields", MaxFields))
		return ps
	}
	ids := map[string]bool{}
	names := map[string]bool{}
	money := 0
	for i, f := range fields {
		p := fmt.Sprintf("[%d].", i)
		switch {
		case !IsUUID(f.ID):
			add(p+"id", "must be a lowercase UUID")
		case ids[f.ID]:
			add(p+"id", "must be unique within the tracker")
		}
		ids[f.ID] = true
		n := utf8.RuneCountInString(f.Name)
		switch {
		case !utf8.ValidString(f.Name):
			add(p+"name", "must be valid UTF-8")
		case n < 1 || n > MaxFieldNameRunes:
			add(p+"name", fmt.Sprintf("must be 1-%d characters", MaxFieldNameRunes))
		case strings.IndexFunc(f.Name, unicode.IsControl) >= 0:
			add(p+"name", "must not contain control characters")
		case strings.TrimSpace(f.Name) == "":
			add(p+"name", "must not be blank")
		case names[NameKey(f.Name)]:
			add(p+"name", "must be unique within the tracker")
		}
		names[NameKey(f.Name)] = true
		switch f.Kind {
		case KindMoney, KindNumber:
			if f.Kind == KindMoney {
				money++
				if money == 2 {
					add(p+"kind", "at most one money field")
				}
			}
			if f.Value != "" && !ValidDecimal(f.Value) {
				add(p+"value", fmt.Sprintf("must be a non-negative decimal of at most %d significant digits, or empty", MaxSigDigits))
			}
		case KindText:
			if !validText(f.Value, MaxTextRunes) {
				add(p+"value", fmt.Sprintf("must be at most %d characters without control characters", MaxTextRunes))
			}
		default:
			add(p+"kind", "must be one of money, number, text")
		}
	}
	return ps
}

// ValidateFormula checks the shape of a cost formula against the tracker's fields. It does not
// require the formula to be computable: a value may be cleared on another device (see ComputeCost).
func ValidateFormula(g *Group, fields []Field) []Problem {
	var ps []Problem
	numeric := map[string]bool{}
	for _, f := range fields {
		if f.Kind == KindMoney || f.Kind == KindNumber {
			numeric[f.ID] = true
		}
	}
	operands := 0
	var walk func(g *Group, path string, depth int)
	walk = func(g *Group, path string, depth int) {
		add := func(p, m string) { ps = append(ps, Problem{p, m}) }
		if depth > MaxDepth {
			add(strings.TrimSuffix(path, "."), fmt.Sprintf("brackets nested deeper than %d", MaxDepth))
			return
		}
		n := len(g.Items)
		if n == 0 {
			add(path+"items", "must not be empty")
			return
		}
		if n%2 == 0 {
			add(path+"items", "must alternate operand, op, operand (odd length)")
			return
		}
		for i, it := range g.Items {
			p := fmt.Sprintf("%sitems[%d]", path, i)
			set := 0
			for _, b := range []bool{it.Field != nil, it.Const != nil, it.Group != nil, it.Op != nil} {
				if b {
					set++
				}
			}
			if set != 1 {
				add(p, "must have exactly one of field, const, group, op")
				continue
			}
			if (i%2 == 1) != (it.Op != nil) {
				add(p, "operands and ops must alternate, starting and ending with an operand")
				continue
			}
			switch {
			case it.Op != nil:
				switch *it.Op {
				case OpAdd, OpSub, OpMul, OpDiv:
				default:
					add(p+".op", "must be one of add, sub, mul, div")
				}
			case it.Field != nil:
				operands++
				if !numeric[*it.Field] {
					add(p+".field", "must be the id of a money or number field of this tracker")
				}
			case it.Const != nil:
				operands++
				if !ValidDecimal(*it.Const) {
					add(p+".const", fmt.Sprintf("must be a non-negative decimal of at most %d significant digits", MaxSigDigits))
				}
			case it.Group != nil:
				walk(it.Group, p+".group.", depth+1)
			}
		}
	}
	walk(g, "", 0)
	if operands > MaxOperands {
		ps = append(ps, Problem{"items", fmt.Sprintf("at most %d operands in total", MaxOperands)})
	}
	return ps
}

// Why a formula could not be computed.
const (
	CostMissingField = "missing_field"
	CostEmptyValue   = "empty_value"
	CostDivZero      = "division_by_zero"
	CostNegative     = "negative"
	CostOverCap      = "over_cap"
	CostInvalid      = "invalid"
)

// CostError says why ComputeCost failed; Code is one of the Cost* constants.
type CostError struct{ Code string }

func (e *CostError) Error() string { return "cost not computable: " + e.Code }

// ComputeCost evaluates g with exact fractions (usual precedence, left to right within a level)
// and rounds the result HALF_EVEN to micros once, at the end. Money never touches a float.
func ComputeCost(g *Group, fields []Field) (int64, error) {
	if g == nil {
		return 0, &CostError{CostInvalid}
	}
	byID := map[string]Field{}
	for _, f := range fields {
		byID[f.ID] = f
	}
	operands := 0
	r, err := evalGroup(g, byID, 0, &operands)
	if err != nil {
		return 0, err
	}
	if operands > MaxOperands {
		return 0, &CostError{CostInvalid}
	}
	if r.Sign() < 0 {
		return 0, &CostError{CostNegative}
	}
	num := new(big.Int).Mul(r.Num(), big.NewInt(MicrosPerUnit))
	q, rem := new(big.Int).QuoRem(num, r.Denom(), new(big.Int))
	twice := rem.Lsh(rem, 1)
	switch c := twice.Cmp(r.Denom()); {
	case c > 0, c == 0 && q.Bit(0) == 1:
		q.Add(q, big.NewInt(1))
	}
	if !q.IsInt64() || q.Int64() > MaxCostMicros {
		return 0, &CostError{CostOverCap}
	}
	return q.Int64(), nil
}

func evalGroup(g *Group, byID map[string]Field, depth int, operands *int) (*big.Rat, error) {
	if depth > MaxDepth || len(g.Items) == 0 || len(g.Items)%2 == 0 {
		return nil, &CostError{CostInvalid}
	}
	var vals []*big.Rat
	var ops []string
	for i, it := range g.Items {
		if i%2 == 1 {
			if it.Op == nil {
				return nil, &CostError{CostInvalid}
			}
			ops = append(ops, *it.Op)
			continue
		}
		v, err := evalOperand(it, byID, depth, operands)
		if err != nil {
			return nil, err
		}
		vals = append(vals, v)
	}
	terms := []*big.Rat{vals[0]}
	var termOps []string
	for i, op := range ops {
		switch op {
		case OpMul:
			last := terms[len(terms)-1]
			terms[len(terms)-1] = new(big.Rat).Mul(last, vals[i+1])
		case OpDiv:
			if vals[i+1].Sign() == 0 {
				return nil, &CostError{CostDivZero}
			}
			last := terms[len(terms)-1]
			terms[len(terms)-1] = new(big.Rat).Quo(last, vals[i+1])
		case OpAdd, OpSub:
			termOps = append(termOps, op)
			terms = append(terms, vals[i+1])
		default:
			return nil, &CostError{CostInvalid}
		}
	}
	acc := terms[0]
	for i, op := range termOps {
		if op == OpAdd {
			acc = new(big.Rat).Add(acc, terms[i+1])
		} else {
			acc = new(big.Rat).Sub(acc, terms[i+1])
		}
	}
	return acc, nil
}

func evalOperand(it Item, byID map[string]Field, depth int, operands *int) (*big.Rat, error) {
	if it.Group == nil {
		*operands++
	}
	switch {
	case it.Field != nil:
		f, ok := byID[*it.Field]
		if !ok || f.Kind == KindText {
			return nil, &CostError{CostMissingField}
		}
		if f.Value == "" {
			return nil, &CostError{CostEmptyValue}
		}
		r, ok := parseDecimal(f.Value)
		if !ok {
			return nil, &CostError{CostInvalid}
		}
		return r, nil
	case it.Const != nil:
		r, ok := parseDecimal(*it.Const)
		if !ok {
			return nil, &CostError{CostInvalid}
		}
		return r, nil
	case it.Group != nil:
		return evalGroup(it.Group, byID, depth+1, operands)
	}
	return nil, &CostError{CostInvalid}
}

// ValidCurrency reports whether s is three upper-case ASCII letters.
func ValidCurrency(s string) bool {
	if len(s) != 3 {
		return false
	}
	for i := 0; i < 3; i++ {
		if s[i] < 'A' || s[i] > 'Z' {
			return false
		}
	}
	return true
}

// MarshalJSON writes fields as [] (never null).
func (t Tracker) MarshalJSON() ([]byte, error) {
	type plain Tracker // no methods: avoids recursion
	if t.Fields == nil {
		t.Fields = []Field{}
	}
	return json.Marshal(plain(t))
}
