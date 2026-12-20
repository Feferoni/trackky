// Package model holds the wire types of the sync API (see backlog/docs/api.md) and the small
// format helpers shared by the api and store packages.
package model

import (
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"time"
)

// TimeLayout is the only accepted timestamp format: RFC 3339, UTC, exactly 3 fractional
// digits. Because it is fixed width, string comparison equals time comparison.
const TimeLayout = "2006-01-02T15:04:05.000Z"

// FormatTime formats t in TimeLayout (converted to UTC).
func FormatTime(t time.Time) string { return t.UTC().Format(TimeLayout) }

// ParseTime strictly parses a TimeLayout timestamp.
func ParseTime(s string) (time.Time, error) { return time.Parse(TimeLayout, s) }

// Tracker is something the user logs events for.
type Tracker struct {
	ID        string `json:"id"`
	Name      string `json:"name"`
	Icon      string `json:"icon"`
	Color     string `json:"color"`
	SortOrder int    `json:"sort_order"`
	Archived  bool   `json:"archived"`
	// Deleted is a tombstone: the tracker and all its events are gone. Final (cannot be undone).
	Deleted   bool   `json:"deleted,omitempty"`
	CreatedAt string `json:"created_at"`
	UpdatedAt string `json:"updated_at"`
	// DeviceID is set by the server (the device that last wrote the row); ignored in requests.
	DeviceID string `json:"device_id,omitempty"`
	// Fields are the user's own fields (task 043); CostFormula says how the cost per tap is worked out
	// from them (nil = no cost).
	Fields      []Field `json:"fields"`
	CostFormula *Group  `json:"cost_formula"`
	// FieldsPresent and FormulaPresent are set by UnmarshalJSON when the keys were in the body, so an old
	// client that omits them leaves the stored values alone. Never serialized.
	FieldsPresent  bool `json:"-"`
	FormulaPresent bool `json:"-"`
}

// UnmarshalJSON decodes a Tracker and records whether fields and cost_formula were provided.
func (t *Tracker) UnmarshalJSON(b []byte) error {
	type plain Tracker // no methods: avoids recursion
	*t = Tracker{}
	if err := json.Unmarshal(b, (*plain)(t)); err != nil {
		return err
	}
	var keys struct {
		Fields      json.RawMessage `json:"fields"`
		CostFormula json.RawMessage `json:"cost_formula"`
	}
	if err := json.Unmarshal(b, &keys); err != nil {
		return err
	}
	t.FieldsPresent = keys.Fields != nil
	t.FormulaPresent = keys.CostFormula != nil
	return nil
}

// Event is one logged occurrence.
type Event struct {
	ID               string `json:"id"`
	TrackerID        string `json:"tracker_id"`
	TimestampUTC     string `json:"timestamp_utc"`
	UTCOffsetMinutes int    `json:"utc_offset_minutes"`
	Source           string `json:"source"`
	Deleted          bool   `json:"deleted"`
	CreatedAt        string `json:"created_at"`
	UpdatedAt        string `json:"updated_at"`
	// DeviceID is set by the server (the device that last wrote the row); ignored in requests.
	DeviceID string `json:"device_id,omitempty"`
	// CostMicros and Currency are what the tap cost when it was logged (task 043), both null or both set.
	CostMicros *int64  `json:"cost_micros"`
	Currency   *string `json:"currency"`
	// CostPresent is set by UnmarshalJSON when either cost key was in the body, so an old client's update
	// (no cost keys) keeps the stored cost. Never serialized.
	CostPresent bool `json:"-"`
	// MissingOffset is set by UnmarshalJSON when utc_offset_minutes was absent or null, so
	// validation can tell an omitted value from an explicit 0. Never serialized.
	MissingOffset bool `json:"-"`
}

// UnmarshalJSON decodes an Event and records whether utc_offset_minutes was provided.
func (e *Event) UnmarshalJSON(b []byte) error {
	type plain Event // no methods: avoids recursion
	aux := struct {
		*plain
		UTCOffsetMinutes *int `json:"utc_offset_minutes"`
	}{plain: (*plain)(e)}
	*e = Event{}
	if err := json.Unmarshal(b, &aux); err != nil {
		return err
	}
	e.MissingOffset = aux.UTCOffsetMinutes == nil
	var keys map[string]json.RawMessage
	if err := json.Unmarshal(b, &keys); err != nil {
		return err
	}
	_, hasMicros := keys["cost_micros"]
	_, hasCurrency := keys["currency"]
	e.CostPresent = hasMicros || hasCurrency
	if aux.UTCOffsetMinutes != nil {
		e.UTCOffsetMinutes = *aux.UTCOffsetMinutes
	}
	return nil
}

// SyncRequest is the body of POST /api/sync.
type SyncRequest struct {
	DeviceID string    `json:"device_id"`
	Trackers []Tracker `json:"trackers"`
	Events   []Event   `json:"events"`
	// Since is the cursor from the previous response; null or "" means "from the start".
	Since *string `json:"since"`
}

// Changes are rows other devices (or earlier syncs) changed since the request cursor.
type Changes struct {
	Trackers []Tracker `json:"trackers"`
	Events   []Event   `json:"events"`
}

// SyncResponse is the body of a successful POST /api/sync.
type SyncResponse struct {
	AcceptedEventIDs   []string `json:"accepted_event_ids"`
	AcceptedTrackerIDs []string `json:"accepted_tracker_ids"`
	Changes            Changes  `json:"changes"`
	Cursor             string   `json:"cursor"`
	HasMore            bool     `json:"has_more"`
	ServerTime         string   `json:"server_time"`
	RequestID          string   `json:"request_id"`
}

// FieldError describes one invalid field in a 422 response.
type FieldError struct {
	Field   string `json:"field"`
	Message string `json:"message"`
}

// ErrorBody is the JSON body of every error response.
type ErrorBody struct {
	Error     string       `json:"error"`
	Code      string       `json:"code"`
	RequestID string       `json:"request_id"`
	Details   []FieldError `json:"details,omitempty"`
}

// Stable error codes.
const (
	CodeUnauthorized     = "unauthorized"
	CodeRateLimited      = "rate_limited"
	CodeBadRequest       = "bad_request"
	CodeValidationFailed = "validation_failed"
	CodePayloadTooLarge  = "payload_too_large"
	CodeNotFound         = "not_found"
	CodeMethodNotAllowed = "method_not_allowed"
	CodeInternal         = "internal"
)

// IsUUID reports whether s is a canonical lowercase UUID (8-4-4-4-12 hex digits).
func IsUUID(s string) bool {
	if len(s) != 36 {
		return false
	}
	for i := 0; i < len(s); i++ {
		c := s[i]
		switch i {
		case 8, 13, 18, 23:
			if c != '-' {
				return false
			}
		default:
			if !(c >= '0' && c <= '9' || c >= 'a' && c <= 'f') {
				return false
			}
		}
	}
	return true
}

// NewUUID returns a random version 4 UUID. It panics only if the system RNG fails.
func NewUUID() string {
	var b [16]byte
	if _, err := rand.Read(b[:]); err != nil {
		panic("model: crypto/rand failed: " + err.Error())
	}
	b[6] = b[6]&0x0f | 0x40
	b[8] = b[8]&0x3f | 0x80
	var out [36]byte
	hex.Encode(out[0:8], b[0:4])
	out[8] = '-'
	hex.Encode(out[9:13], b[4:6])
	out[13] = '-'
	hex.Encode(out[14:18], b[6:8])
	out[18] = '-'
	hex.Encode(out[19:23], b[8:10])
	out[23] = '-'
	hex.Encode(out[24:], b[10:])
	return string(out[:])
}
