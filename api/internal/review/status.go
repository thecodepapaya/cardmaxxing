package review

import (
	"context"
	"net/http"
	"time"

	"thecodepapaya.dev/cardmaxxing/api/internal/platform"
)

// Status is the body of GET /status on the internal listener: a
// machine-readable summary of catalog freshness for monitors and
// `server status` (docs/specs/server-interfaces.md section 3.5).
type Status struct {
	Status   string          `json:"status"` // ok | stale | failed | empty
	Now      string          `json:"now"`
	Snapshot *StatusSnapshot `json:"snapshot"`
	Pack     *StatusPack     `json:"pack"` // the newest data pack
	LastRun  *StatusRun      `json:"last_run"`
	// FreshAsOf is the later of the latest snapshot's created_at and the
	// latest succeeded run's finished_at: a night with no catalog change
	// writes no snapshot, so a succeeded run also proves the catalog current.
	FreshAsOf             *string `json:"fresh_as_of"`
	FreshAgeSeconds       *int64  `json:"fresh_age_seconds"`
	MaxSnapshotAgeSeconds int64   `json:"max_snapshot_age_seconds"`
}

// StatusSnapshot describes the latest catalog snapshot.
type StatusSnapshot struct {
	Version    int64  `json:"version"`
	CreatedAt  string `json:"created_at"`
	AgeSeconds int64  `json:"age_seconds"`
}

// StatusPack describes the newest data pack.
type StatusPack struct {
	Version   int64  `json:"version"`
	CreatedAt string `json:"created_at"`
}

// StatusRun describes a pipeline run.
type StatusRun struct {
	RunDate    string  `json:"run_date"`
	Status     string  `json:"status"` // running | succeeded | partial | failed
	StartedAt  string  `json:"started_at"`
	FinishedAt *string `json:"finished_at"`
}

// statusInput is what computeStatus needs from the database.
type statusInput struct {
	snapVersion   int64
	snapCreated   *time.Time    // nil: no snapshot
	pack          *StatusPack   // nil: no pack
	lastRun       *statusRunRow // latest run by run_date, any status
	lastFinished  string        // status of the latest finished run; "" if none
	lastSucceeded *time.Time    // finished_at of the latest succeeded run
}

type statusRunRow struct {
	runDate    time.Time
	status     string
	startedAt  time.Time
	finishedAt *time.Time
}

func rfc3339(t time.Time) string { return t.UTC().Format(time.RFC3339) }

// computeStatus: "empty" when there is no snapshot; else "failed" when the
// latest finished run failed; else "stale" when the catalog was last proven
// current (FreshAsOf) longer than maxAge ago; else "ok".
func computeStatus(now time.Time, in statusInput, maxAge time.Duration) Status {
	st := Status{Now: rfc3339(now), Pack: in.pack, MaxSnapshotAgeSeconds: int64(maxAge / time.Second)}
	if r := in.lastRun; r != nil {
		sr := &StatusRun{RunDate: r.runDate.Format("2006-01-02"), Status: r.status, StartedAt: rfc3339(r.startedAt)}
		if r.finishedAt != nil {
			f := rfc3339(*r.finishedAt)
			sr.FinishedAt = &f
		}
		st.LastRun = sr
	}
	if in.snapCreated == nil {
		st.Status = "empty"
		return st
	}
	st.Snapshot = &StatusSnapshot{
		Version:    in.snapVersion,
		CreatedAt:  rfc3339(*in.snapCreated),
		AgeSeconds: int64(now.Sub(*in.snapCreated) / time.Second),
	}
	fresh := *in.snapCreated
	if in.lastSucceeded != nil && in.lastSucceeded.After(fresh) {
		fresh = *in.lastSucceeded
	}
	fs, age := rfc3339(fresh), now.Sub(fresh)
	ageSecs := int64(age / time.Second)
	st.FreshAsOf, st.FreshAgeSeconds = &fs, &ageSecs
	switch {
	case in.lastFinished == "failed":
		st.Status = "failed"
	case age > maxAge:
		st.Status = "stale"
	default:
		st.Status = "ok"
	}
	return st
}

func (s *server) loadStatusInput(ctx context.Context) (statusInput, error) {
	var in statusInput
	var created time.Time
	err := s.db.QueryRow(ctx,
		`SELECT version, created_at FROM catalog_snapshots ORDER BY version DESC LIMIT 1`).Scan(&in.snapVersion, &created)
	switch {
	case err == nil:
		in.snapCreated = &created
	case !noRows(err):
		return in, err
	}
	var p StatusPack
	var packed time.Time
	err = s.db.QueryRow(ctx,
		`SELECT version, created_at FROM packs ORDER BY version DESC LIMIT 1`).Scan(&p.Version, &packed)
	switch {
	case err == nil:
		p.CreatedAt = rfc3339(packed)
		in.pack = &p
	case !noRows(err):
		return in, err
	}
	var r statusRunRow
	err = s.db.QueryRow(ctx,
		`SELECT run_date, status, started_at, finished_at FROM pipeline_runs ORDER BY run_date DESC, id DESC LIMIT 1`).
		Scan(&r.runDate, &r.status, &r.startedAt, &r.finishedAt)
	switch {
	case err == nil:
		in.lastRun = &r
	case !noRows(err):
		return in, err
	}
	err = s.db.QueryRow(ctx,
		`SELECT status FROM pipeline_runs WHERE finished_at IS NOT NULL ORDER BY run_date DESC, id DESC LIMIT 1`).
		Scan(&in.lastFinished)
	if err != nil && !noRows(err) {
		return in, err
	}
	var succeeded time.Time
	err = s.db.QueryRow(ctx,
		`SELECT finished_at FROM pipeline_runs WHERE status = 'succeeded' ORDER BY finished_at DESC LIMIT 1`).Scan(&succeeded)
	switch {
	case err == nil:
		in.lastSucceeded = &succeeded
	case !noRows(err):
		return in, err
	}
	return in, nil
}

// status serves GET /status (JSON, always 200 when the database answers;
// the verdict is in the body).
func (s *server) status(w http.ResponseWriter, r *http.Request) {
	w.Header().Set("Cache-Control", "no-store")
	if !s.allowedHost(r) {
		platform.WriteError(w, http.StatusForbidden, "forbidden", "unexpected host name")
		return
	}
	in, err := s.loadStatusInput(r.Context())
	if err != nil {
		s.log.Error("review status failed", "err", err)
		platform.WriteError(w, http.StatusInternalServerError, platform.CodeInternal, "internal error")
		return
	}
	maxAge := s.cfg.StatusMaxSnapshotAge
	if maxAge <= 0 {
		maxAge = platform.DefaultStatusMaxAge
	}
	platform.WriteJSON(w, http.StatusOK, computeStatus(s.now(), in, maxAge))
}
