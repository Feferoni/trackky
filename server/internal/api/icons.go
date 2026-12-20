package api

import (
	"bytes"
	"crypto/sha256"
	"encoding/hex"
	"errors"
	"image/png"
	"io"
	"net/http"
	"strconv"
	"strings"

	"github.com/feferoni/trackky/server/internal/model"
	"github.com/feferoni/trackky/server/internal/store"
)

const (
	// IconSidePx is the width and height every icon must have.
	IconSidePx = 192
	// MaxIconBytes caps the uploaded and the stored PNG.
	MaxIconBytes = 64 << 10
	iconPrefix   = "custom_"
	iconKeyLen   = len(iconPrefix) + 32
)

var pngMagic = []byte("\x89PNG\r\n\x1a\n")

// ValidIconKey reports whether key is `custom_` plus 32 lowercase hex characters.
func ValidIconKey(key string) bool {
	if len(key) != iconKeyLen || !strings.HasPrefix(key, iconPrefix) {
		return false
	}
	for _, c := range key[len(iconPrefix):] {
		if !(c >= '0' && c <= '9' || c >= 'a' && c <= 'f') {
			return false
		}
	}
	return true
}

// IconKeyFor is the content-addressed key of an uploaded PNG.
func IconKeyFor(body []byte) string {
	sum := sha256.Sum256(body)
	return iconPrefix + hex.EncodeToString(sum[:16])
}

// iconProblem is why an upload was refused; field names the offending part.
type iconProblem struct{ field, msg string }

// checkIcon validates an upload and returns the PNG to store: decoded and re-encoded, so the
// stored file has no ancillary chunks (text, profiles, trailing data) whatever was uploaded.
// The dimensions are read from the header before the pixels are decoded.
func checkIcon(body []byte) ([]byte, *iconProblem) {
	if !bytes.HasPrefix(body, pngMagic) {
		return nil, &iconProblem{"body", "not a PNG file"}
	}
	cfg, err := png.DecodeConfig(bytes.NewReader(body))
	if err != nil {
		return nil, &iconProblem{"body", "not a valid PNG file"}
	}
	if cfg.Width != IconSidePx || cfg.Height != IconSidePx {
		return nil, &iconProblem{"body", "image must be " + strconv.Itoa(IconSidePx) + "x" + strconv.Itoa(IconSidePx) + " pixels"}
	}
	img, err := png.Decode(bytes.NewReader(body))
	if err != nil {
		return nil, &iconProblem{"body", "not a valid PNG file"}
	}
	var out bytes.Buffer
	if err := (&png.Encoder{CompressionLevel: png.BestCompression}).Encode(&out, img); err != nil {
		return nil, &iconProblem{"body", "PNG cannot be re-encoded"}
	}
	if out.Len() > MaxIconBytes {
		return nil, &iconProblem{"body", "image is too large after re-encoding"}
	}
	return out.Bytes(), nil
}

type iconPutBody struct {
	Key       string `json:"key"`
	Created   bool   `json:"created"`
	RequestID string `json:"request_id"`
}

func (s *Server) handleIcon(w http.ResponseWriter, r *http.Request) {
	key := strings.TrimPrefix(r.URL.Path, "/api/icons/")
	switch r.Method {
	case http.MethodGet, http.MethodHead, http.MethodPut:
	default:
		s.methodNotAllowed(w, r, "GET, HEAD, PUT")
		return
	}
	if !s.authenticate(w, r) {
		return
	}
	info := infoFrom(r.Context())
	if r.Method == http.MethodPut {
		s.putIcon(w, r, key)
		return
	}
	if !ValidIconKey(key) {
		s.writeError(w, r, http.StatusNotFound, model.CodeNotFound, "no such icon", nil)
		return
	}
	data, err := s.store.GetIcon(r.Context(), key)
	switch {
	case errors.Is(err, store.ErrIconNotFound):
		s.writeError(w, r, http.StatusNotFound, model.CodeNotFound, "no such icon", nil)
		return
	case err != nil:
		s.log.Error("read icon failed", "request_id", info.requestID, "error", err.Error())
		s.writeError(w, r, http.StatusInternalServerError, model.CodeInternal, "internal server error", nil)
		return
	}
	info.iconBytes = len(data)
	w.Header().Set("Content-Type", "image/png")
	w.Header().Set("Content-Length", strconv.Itoa(len(data)))
	// The key is a hash of the content, so the bytes behind it never change.
	w.Header().Set("Cache-Control", "private, max-age=31536000, immutable")
	w.WriteHeader(http.StatusOK)
	if r.Method == http.MethodGet {
		_, _ = w.Write(data)
	}
}

func (s *Server) putIcon(w http.ResponseWriter, r *http.Request, key string) {
	info := infoFrom(r.Context())
	invalid := func(field, msg string) {
		s.writeError(w, r, http.StatusUnprocessableEntity, model.CodeValidationFailed, "request failed validation",
			[]model.FieldError{{Field: field, Message: msg}})
	}
	tooLarge := func() {
		s.writeError(w, r, http.StatusRequestEntityTooLarge, model.CodePayloadTooLarge,
			"icon exceeds the "+strconv.Itoa(MaxIconBytes)+" byte limit", nil)
	}
	if !ValidIconKey(key) {
		invalid("key", "must be custom_ followed by 32 lowercase hex characters")
		return
	}
	if r.ContentLength > MaxIconBytes {
		tooLarge()
		return
	}
	body, err := io.ReadAll(http.MaxBytesReader(w, r.Body, MaxIconBytes))
	var mbe *http.MaxBytesError
	if errors.As(err, &mbe) {
		tooLarge()
		return
	}
	if err != nil {
		s.writeError(w, r, http.StatusBadRequest, model.CodeBadRequest, "cannot read the request body", nil)
		return
	}
	info.iconBytes = len(body)
	if IconKeyFor(body) != key {
		invalid("key", "does not match the SHA-256 of the body")
		return
	}
	stored, problem := checkIcon(body)
	if problem != nil {
		invalid(problem.field, problem.msg)
		return
	}
	created, err := s.store.PutIcon(r.Context(), key, stored)
	if err != nil {
		s.log.Error("store icon failed", "request_id", info.requestID, "error", err.Error())
		s.writeError(w, r, http.StatusInternalServerError, model.CodeInternal, "internal server error", nil)
		return
	}
	status := http.StatusOK
	if created {
		status = http.StatusCreated
	}
	s.writeJSON(w, status, iconPutBody{Key: key, Created: created, RequestID: info.requestID})
}
