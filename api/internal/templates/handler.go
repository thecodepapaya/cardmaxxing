package templates

import (
	"errors"
	"log/slog"
	"net/http"
	"strconv"

	"thecodepapaya.dev/cardmaxxing/api/internal/platform"
)

const (
	defaultLimit = 500
	maxLimit     = 1000
)

// Register mounts GET /v1/templates on the public mux.
func Register(m platform.Muxes, d platform.Deps) error {
	if m.Public == nil {
		return errors.New("templates: public mux is nil")
	}
	if d.DB == nil {
		return errors.New("templates: database pool is nil")
	}
	log := d.Logger
	if log == nil {
		log = slog.Default()
	}
	store := NewStore(d.DB)
	m.Public.HandleFunc("GET /v1/templates", func(w http.ResponseWriter, r *http.Request) {
		q := r.URL.Query()
		since := int64(0)
		if s := q.Get("since_version"); s != "" {
			v, err := strconv.ParseInt(s, 10, 64)
			if err != nil || v < 0 {
				platform.WriteError(w, http.StatusBadRequest, "bad_request", "since_version must be a non-negative integer")
				return
			}
			since = v
		}
		limit := defaultLimit
		if s := q.Get("limit"); s != "" {
			v, err := strconv.Atoi(s)
			if err != nil || v < 1 || v > maxLimit {
				platform.WriteError(w, http.StatusBadRequest, "bad_request", "limit must be between 1 and 1000")
				return
			}
			limit = v
		}
		page, err := store.Sync(r.Context(), since, limit)
		if err != nil {
			log.Error("templates: sync", "error", err)
			platform.WriteError(w, http.StatusInternalServerError, "internal", "internal error")
			return
		}
		w.Header().Set("Cache-Control", "no-cache")
		platform.WriteJSON(w, http.StatusOK, page)
	})
	return nil
}
