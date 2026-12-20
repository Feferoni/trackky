// Package api implements the HTTP layer: routing, middleware, request decoding and validation.
package api

import (
	"encoding/base64"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"strconv"
	"strings"
	"time"
	"unicode"
	"unicode/utf8"

	"github.com/feferoni/trackky/server/internal/model"
)

// Validation limits (see backlog/docs/api.md).
const (
	MaxEventsPerRequest   = 5000
	MaxTrackersPerRequest = 500
	MaxNameRunes          = 64
	MaxIconLen            = 64
	MaxOffsetMinutes      = 14 * 60
	maxFieldErrors        = 50
)

// MinTimestamp is the earliest accepted timestamp; the latest is now + 24h.
var MinTimestamp = time.Date(2020, 1, 1, 0, 0, 0, 0, time.UTC)

var (
	errMalformed = errors.New("request body is not valid JSON for this endpoint")
	errTooLarge  = errors.New("request body too large")
)

// DecodeSync decodes exactly one JSON sync request from r. Unknown fields are ignored.
// It returns errTooLarge when r is a http.MaxBytesReader that hit its limit.
func DecodeSync(r io.Reader) (model.SyncRequest, error) {
	var req model.SyncRequest
	dec := json.NewDecoder(r)
	if err := dec.Decode(&req); err != nil {
		var mbe *http.MaxBytesError
		if errors.As(err, &mbe) {
			return req, errTooLarge
		}
		return req, fmt.Errorf("%w: %s", errMalformed, jsonErrorDetail(err))
	}
	// Reject trailing data after the JSON value (also surfaces a too-large body).
	if _, err := dec.Token(); err != io.EOF {
		var mbe *http.MaxBytesError
		if errors.As(err, &mbe) {
			return req, errTooLarge
		}
		return req, fmt.Errorf("%w: unexpected data after the JSON value", errMalformed)
	}
	return req, nil
}

// jsonErrorDetail describes a decode error without echoing request content.
func jsonErrorDetail(err error) string {
	var ute *json.UnmarshalTypeError
	var se *json.SyntaxError
	switch {
	case errors.As(err, &ute):
		if ute.Field != "" {
			return fmt.Sprintf("field %q has the wrong type (expected %s)", ute.Field, ute.Type)
		}
		return fmt.Sprintf("wrong type (expected %s)", ute.Type)
	case errors.As(err, &se):
		return fmt.Sprintf("syntax error at byte %d", se.Offset)
	case errors.Is(err, io.EOF), errors.Is(err, io.ErrUnexpectedEOF):
		return "empty or truncated body"
	}
	return "decode error"
}

// EncodeCursor turns a server sequence number into an opaque cursor string.
func EncodeCursor(seq int64) string {
	return base64.RawURLEncoding.EncodeToString([]byte("v1:" + strconv.FormatInt(seq, 10)))
}

// ParseCursor decodes a cursor produced by EncodeCursor; "" means the beginning.
func ParseCursor(c string) (int64, error) {
	if c == "" {
		return 0, nil
	}
	b, err := base64.RawURLEncoding.DecodeString(c)
	if err != nil {
		return 0, errors.New("not a valid cursor")
	}
	rest, ok := strings.CutPrefix(string(b), "v1:")
	if !ok {
		return 0, errors.New("not a valid cursor")
	}
	n, err := strconv.ParseInt(rest, 10, 64)
	if err != nil || n < 0 || strconv.FormatInt(n, 10) != rest {
		return 0, errors.New("not a valid cursor")
	}
	return n, nil
}

type fieldErrors struct{ list []model.FieldError }

func (f *fieldErrors) add(field, msg string) {
	if len(f.list) < maxFieldErrors {
		f.list = append(f.list, model.FieldError{Field: field, Message: msg})
	}
}

// Validate checks a decoded request against the API rules and returns one FieldError per
// problem (at most 50). now is the server time used for the upper timestamp bound.
func Validate(req *model.SyncRequest, now time.Time) []model.FieldError {
	var fe fieldErrors
	if !model.IsUUID(req.DeviceID) {
		fe.add("device_id", "must be a lowercase UUID")
	}
	if req.Since != nil {
		if _, err := ParseCursor(*req.Since); err != nil {
			fe.add("since", err.Error())
		}
	}
	if len(req.Trackers) > MaxTrackersPerRequest {
		fe.add("trackers", fmt.Sprintf("at most %d trackers per request", MaxTrackersPerRequest))
	}
	if len(req.Events) > MaxEventsPerRequest {
		fe.add("events", fmt.Sprintf("at most %d events per request", MaxEventsPerRequest))
	}
	maxTS := now.UTC().Add(24 * time.Hour)
	for i, t := range req.Trackers {
		if i >= MaxTrackersPerRequest {
			break
		}
		p := fmt.Sprintf("trackers[%d].", i)
		if !model.IsUUID(t.ID) {
			fe.add(p+"id", "must be a lowercase UUID")
		}
		validateName(&fe, p+"name", t.Name)
		if !validIcon(t.Icon) {
			fe.add(p+"icon", "must match [a-z0-9_]{1,64}")
		}
		if !validColor(t.Color) {
			fe.add(p+"color", "must be #RRGGBB (uppercase or lowercase hex)")
		}
		if t.SortOrder < 0 || t.SortOrder > 1_000_000 {
			fe.add(p+"sort_order", "must be between 0 and 1000000")
		}
		validateTime(&fe, p+"created_at", t.CreatedAt, maxTS)
		validateTime(&fe, p+"updated_at", t.UpdatedAt, maxTS)
		validateTrackerCost(&fe, p, &t)
	}
	for i, e := range req.Events {
		if i >= MaxEventsPerRequest {
			break
		}
		p := fmt.Sprintf("events[%d].", i)
		if !model.IsUUID(e.ID) {
			fe.add(p+"id", "must be a lowercase UUID")
		}
		if !model.IsUUID(e.TrackerID) {
			fe.add(p+"tracker_id", "must be a lowercase UUID")
		}
		validateTime(&fe, p+"timestamp_utc", e.TimestampUTC, maxTS)
		if e.MissingOffset {
			fe.add(p+"utc_offset_minutes", "is required")
		} else if e.UTCOffsetMinutes < -MaxOffsetMinutes || e.UTCOffsetMinutes > MaxOffsetMinutes {
			fe.add(p+"utc_offset_minutes", fmt.Sprintf("must be between -%d and %d", MaxOffsetMinutes, MaxOffsetMinutes))
		}
		switch e.Source {
		case "app", "widget", "tile", "notification":
		default:
			fe.add(p+"source", "must be one of app, widget, tile, notification")
		}
		validateTime(&fe, p+"created_at", e.CreatedAt, maxTS)
		validateTime(&fe, p+"updated_at", e.UpdatedAt, maxTS)
		validateEventCost(&fe, p, &e)
	}
	return fe.list
}

// validateTrackerCost checks fields and cost_formula (task 043). They are sent together or not at
// all, so a formula can never point at a field the same push removed.
func validateTrackerCost(fe *fieldErrors, p string, t *model.Tracker) {
	if t.FieldsPresent != t.FormulaPresent {
		fe.add(p+"fields", "fields and cost_formula must be sent together")
		return
	}
	if !t.FieldsPresent {
		return
	}
	if t.Fields == nil {
		fe.add(p+"fields", "must be an array")
		return
	}
	for _, pr := range model.ValidateFields(t.Fields) {
		fe.add(p+"fields"+pr.Path, pr.Message)
	}
	if t.CostFormula != nil {
		for _, pr := range model.ValidateFormula(t.CostFormula, t.Fields) {
			fe.add(p+"cost_formula."+pr.Path, pr.Message)
		}
	}
}

func validateEventCost(fe *fieldErrors, p string, e *model.Event) {
	if (e.CostMicros == nil) != (e.Currency == nil) {
		fe.add(p+"cost_micros", "cost_micros and currency must both be set or both be null")
		return
	}
	if e.CostMicros != nil && (*e.CostMicros < 0 || *e.CostMicros > model.MaxCostMicros) {
		fe.add(p+"cost_micros", fmt.Sprintf("must be between 0 and %d", int64(model.MaxCostMicros)))
	}
	if e.Currency != nil && !model.ValidCurrency(*e.Currency) {
		fe.add(p+"currency", "must be 3 upper-case letters (ISO 4217)")
	}
}

func validateName(fe *fieldErrors, field, name string) {
	n := utf8.RuneCountInString(name)
	switch {
	case !utf8.ValidString(name):
		fe.add(field, "must be valid UTF-8")
	case n < 1 || n > MaxNameRunes:
		fe.add(field, fmt.Sprintf("must be 1-%d characters", MaxNameRunes))
	case strings.IndexFunc(name, unicode.IsControl) >= 0:
		fe.add(field, "must not contain control characters")
	case strings.TrimSpace(name) == "":
		fe.add(field, "must not be blank")
	}
}

func validIcon(s string) bool {
	if len(s) < 1 || len(s) > MaxIconLen {
		return false
	}
	for i := 0; i < len(s); i++ {
		c := s[i]
		if !(c >= 'a' && c <= 'z' || c >= '0' && c <= '9' || c == '_') {
			return false
		}
	}
	return true
}

func validColor(s string) bool {
	if len(s) != 7 || s[0] != '#' {
		return false
	}
	for i := 1; i < 7; i++ {
		c := s[i]
		if !(c >= '0' && c <= '9' || c >= 'a' && c <= 'f' || c >= 'A' && c <= 'F') {
			return false
		}
	}
	return true
}

func validateTime(fe *fieldErrors, field, v string, max time.Time) {
	t, err := model.ParseTime(v)
	switch {
	case err != nil:
		fe.add(field, "must be RFC 3339 UTC with milliseconds, e.g. 2026-01-02T03:04:05.678Z")
	case t.Before(MinTimestamp):
		fe.add(field, "must not be before 2020-01-01T00:00:00.000Z")
	case t.After(max):
		fe.add(field, "must not be more than 24 hours in the future")
	}
}
