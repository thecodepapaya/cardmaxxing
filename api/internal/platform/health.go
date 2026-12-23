package platform

import (
	"context"
	"net/http"
	"time"

	"github.com/jackc/pgx/v5/pgxpool"
)

// Health is the body of GET /healthz (openapi components.schemas.Health).
type Health struct {
	Status   string `json:"status"`   // ok | degraded
	Database string `json:"database"` // ok | unreachable
}

// HealthHandler serves GET /healthz: 200 {"status":"ok","database":"ok"} when
// the database answers a ping within 2 s, else 503 degraded/unreachable.
// A nil pool counts as unreachable.
func HealthHandler(db *pgxpool.Pool) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Cache-Control", "no-store")
		if db != nil && ping(r.Context(), db) == nil {
			WriteJSON(w, http.StatusOK, Health{Status: "ok", Database: "ok"})
			return
		}
		WriteJSON(w, http.StatusServiceUnavailable, Health{Status: "degraded", Database: "unreachable"})
	})
}

func ping(ctx context.Context, db *pgxpool.Pool) error {
	ctx, cancel := context.WithTimeout(ctx, 2*time.Second)
	defer cancel()
	return db.Ping(ctx)
}
