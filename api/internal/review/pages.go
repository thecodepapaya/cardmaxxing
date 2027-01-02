package review

import (
	"encoding/json"
	"net/http"
	"time"
)

func (s *server) index(r *http.Request) (string, any, error) {
	ctx := r.Context()
	// What waits is counted for every page (waiting in review.go).
	var d struct {
		AwaitingReview  int
		SnapshotVersion *int64
		SnapshotAt      *time.Time
		RunDate         *time.Time
		RunStatus       *string
		RunStarted      *time.Time
	}
	if err := s.db.QueryRow(ctx, `SELECT count(*) FROM extracted_facts WHERE status IN ('staging', 'conflict')
AND review_decision IS NULL AND field <> 'identity'`).Scan(&d.AwaitingReview); err != nil {
		return "", nil, err
	}
	if err := s.db.QueryRow(ctx, `SELECT version, created_at FROM catalog_snapshots ORDER BY version DESC LIMIT 1`).
		Scan(&d.SnapshotVersion, &d.SnapshotAt); err != nil && !noRows(err) {
		return "", nil, err
	}
	if err := s.db.QueryRow(ctx, `SELECT run_date, status, started_at FROM pipeline_runs ORDER BY run_date DESC LIMIT 1`).
		Scan(&d.RunDate, &d.RunStatus, &d.RunStarted); err != nil && !noRows(err) {
		return "", nil, err
	}
	extras, err := s.loungeExtras(r.Context())
	if err != nil {
		return "", nil, err
	}
	return "index", map[string]any{"Nav": "home", "D": d, "LoungeExtras": extras}, nil
}

type ledgerRow struct {
	ID         int64
	Kind       string
	Reason     string
	EntityType *string
	EntityID   *string
	Field      *string
	Old, New   *string
	From, To   *time.Time
	Tier       *int
	SourceURL  *string
	Quote      *string
	Page       *int
	Note       *string
	Snapshot   *int64
	FactID     *int64
	PrevFactID *int64
	CreatedAt  time.Time
}

type nightCount struct {
	Night time.Time
	Count int
}

func (s *server) ledger(r *http.Request) (string, any, error) {
	ctx := r.Context()
	rows, err := s.db.Query(ctx, `SELECT night, count(*) FROM change_ledger GROUP BY night ORDER BY night DESC LIMIT 60`)
	if err != nil {
		return "", nil, err
	}
	var nights []nightCount
	for rows.Next() {
		var n nightCount
		if err := rows.Scan(&n.Night, &n.Count); err != nil {
			rows.Close()
			return "", nil, err
		}
		nights = append(nights, n)
	}
	rows.Close()
	if err := rows.Err(); err != nil {
		return "", nil, err
	}
	night := r.URL.Query().Get("night")
	if night == "" && len(nights) > 0 {
		night = nights[0].Night.Format("2006-01-02")
	}
	data := map[string]any{"Nav": "ledger", "Nights": nights, "Night": night}
	if night == "" {
		return "ledger", data, nil
	}
	if _, err := time.Parse("2006-01-02", night); err != nil {
		return "", nil, badRequest("night must be YYYY-MM-DD")
	}
	lr, err := s.db.Query(ctx, `
SELECT l.id, l.change_kind, l.reason, l.entity_type, l.entity_id, l.field, l.old_value::text, l.new_value::text,
       l.effective_from, l.effective_to, l.tier, so.url, l.citation_quote, l.citation_page, l.note,
       l.snapshot_version, l.fact_id, l.previous_fact_id, l.created_at
FROM change_ledger l LEFT JOIN sources so ON so.id = l.source_id
WHERE l.night = $1 ORDER BY l.id LIMIT 1000`, night)
	if err != nil {
		return "", nil, err
	}
	defer lr.Close()
	var out []ledgerRow
	for lr.Next() {
		var e ledgerRow
		if err := lr.Scan(&e.ID, &e.Kind, &e.Reason, &e.EntityType, &e.EntityID, &e.Field, &e.Old, &e.New,
			&e.From, &e.To, &e.Tier, &e.SourceURL, &e.Quote, &e.Page, &e.Note,
			&e.Snapshot, &e.FactID, &e.PrevFactID, &e.CreatedAt); err != nil {
			return "", nil, err
		}
		if e.Old != nil {
			c := compactJSON([]byte(*e.Old))
			e.Old = &c
		}
		if e.New != nil {
			c := compactJSON([]byte(*e.New))
			e.New = &c
		}
		out = append(out, e)
	}
	if err := lr.Err(); err != nil {
		return "", nil, err
	}
	data["Rows"] = out
	return "ledger", data, nil
}

type runRow struct {
	ID                              int64
	Date                            time.Time
	Status                          string
	Started                         time.Time
	Finished                        *time.Time
	Stats                           string
	Error                           *string
	New, Unchanged, Errors, Skipped int
	Failures                        []fetchFailure
	Bee                             *beeUse // nil when the fetch had no ScrapingBee key
	BeeNight                        int     // credits of the whole night, every pass
	PaidLeft                        int     // pages waiting for the monthly night with ScrapingBee
	Headers                         *headersRun
	Rates                           *rateUse // nil when the run did not ask for exchange rates
}

// headersRun is stats.headers: what became of the operators' list of SMS headers that
// night (server-interfaces.md 4.4, "headers"). Nil while the stage is off.
type headersRun struct {
	Outcome string  `json:"outcome"`
	Reason  *string `json:"reason"`
	AsOn    *string `json:"as_on"`
	Banks   int     `json:"bank_headers"`
	Others  int     `json:"other_headers"`
	Added   int     `json:"senders_added"`
}

// Says is the outcome in words.
func (h headersRun) Says() string {
	switch h.Outcome {
	case "same_file", "same_bytes":
		return "no new list"
	case "unchanged":
		return "a new list, nothing in it changed for phones"
	case "updated":
		return "updated from a new list"
	case "refused":
		return "a new list was refused, the old one stays"
	case "failed":
		return "the list could not be read, the old one stays"
	}
	return h.Outcome
}

func headersOf(stats []byte) *headersRun {
	var s struct {
		Headers *headersRun `json:"headers"`
	}
	if json.Unmarshal(stats, &s) != nil || s.Headers == nil || s.Headers.Outcome == "" || s.Headers.Outcome == "off" {
		return nil
	}
	return s.Headers
}

// beeUse is stats.fetch.scrapingbee: what the paid steps of the night's last fetch did
// (server-interfaces.md 4.4, "Stepped fetch").
type beeUse struct {
	Requests      int            `json:"requests"`
	CreditsByStep map[string]int `json:"credits_by_step"`
	Rescued       map[string]int `json:"rescued"`
	Unserved      int            `json:"unserved"`
	CreditsLeft   *int           `json:"credits_left"`
	Stopped       *string        `json:"stopped"`
}

// fetchBee reads it from a run's stats, nil when there is none, and how many pages wait
// for the monthly night that has the paid steps.
func fetchBee(stats []byte) (*beeUse, int) {
	var s struct {
		Fetch struct {
			Bee      *beeUse `json:"scrapingbee"`
			PaidLeft int     `json:"paid_pages_left"`
		} `json:"fetch"`
	}
	if json.Unmarshal(stats, &s) != nil {
		return nil, 0
	}
	return s.Fetch.Bee, s.Fetch.PaidLeft
}

// rateUse is stats.fx_rates: what came of the night's one request for exchange rates
// (data-pack.md section 15).
type rateUse struct {
	Error   *string           `json:"error"`
	Newest  *string           `json:"newest"`
	Refused map[string]string `json:"refused"` // currency to the first day whose rate was not believed
}

func fetchRates(stats []byte) *rateUse {
	var s struct {
		Rates *rateUse `json:"fx_rates"`
	}
	if json.Unmarshal(stats, &s) != nil {
		return nil
	}
	return s.Rates
}

type fetchFailure struct {
	URL   string
	Tier  int
	Error string
}

func (s *server) runs(r *http.Request) (string, any, error) {
	ctx := r.Context()
	rows, err := s.db.Query(ctx, `
SELECT p.id, p.run_date, p.status, p.started_at, p.finished_at, p.stats::text, p.error, p.scrapingbee_credits,
       count(f.id) FILTER (WHERE f.outcome = 'new'),
       count(f.id) FILTER (WHERE f.outcome = 'unchanged'),
       count(f.id) FILTER (WHERE f.outcome = 'error'),
       count(f.id) FILTER (WHERE f.outcome = 'skipped')
FROM pipeline_runs p LEFT JOIN source_fetches f ON f.run_id = p.id
GROUP BY p.id ORDER BY p.run_date DESC LIMIT 30`)
	if err != nil {
		return "", nil, err
	}
	var runs []runRow
	for rows.Next() {
		var x runRow
		var stats string
		if err := rows.Scan(&x.ID, &x.Date, &x.Status, &x.Started, &x.Finished, &stats, &x.Error, &x.BeeNight,
			&x.New, &x.Unchanged, &x.Errors, &x.Skipped); err != nil {
			rows.Close()
			return "", nil, err
		}
		x.Stats = indentJSON([]byte(stats))
		x.Bee, x.PaidLeft = fetchBee([]byte(stats))
		x.Headers = headersOf([]byte(stats))
		x.Rates = fetchRates([]byte(stats))
		runs = append(runs, x)
	}
	rows.Close()
	if err := rows.Err(); err != nil {
		return "", nil, err
	}
	for i := range runs {
		if runs[i].Errors == 0 {
			continue
		}
		fr, err := s.db.Query(ctx, `
SELECT so.url, so.tier, coalesce(f.error, '') FROM source_fetches f JOIN sources so ON so.id = f.source_id
WHERE f.run_id = $1 AND f.outcome = 'error' ORDER BY so.url LIMIT 50`, runs[i].ID)
		if err != nil {
			return "", nil, err
		}
		for fr.Next() {
			var ff fetchFailure
			if err := fr.Scan(&ff.URL, &ff.Tier, &ff.Error); err != nil {
				fr.Close()
				return "", nil, err
			}
			ff.Error = clip(ff.Error, 300)
			runs[i].Failures = append(runs[i].Failures, ff)
		}
		fr.Close()
		if err := fr.Err(); err != nil {
			return "", nil, err
		}
	}
	return "runs", map[string]any{"Nav": "runs", "Rows": runs}, nil
}

type signalRow struct {
	URL         string
	Description *string
	ChangedAt   *time.Time
	FetchedAt   *time.Time
	RunID       *int64
	LastOutcome *string
	LastError   *string
}

func (s *server) signals(r *http.Request) (string, any, error) {
	since := s.now().AddDate(0, 0, -14)
	rows, err := s.db.Query(r.Context(), `
SELECT s.url, s.description, s.last_changed_at, s.last_fetched_at, ch.run_id, lf.outcome, lf.error
FROM sources s
LEFT JOIN LATERAL (SELECT run_id FROM source_fetches WHERE source_id = s.id AND outcome = 'new'
                   ORDER BY fetched_at DESC, id DESC LIMIT 1) ch ON true
LEFT JOIN LATERAL (SELECT outcome, error FROM source_fetches WHERE source_id = s.id
                   ORDER BY fetched_at DESC, id DESC LIMIT 1) lf ON true
WHERE s.tier = 4 AND s.last_changed_at >= $1 ORDER BY s.last_changed_at DESC LIMIT 200`, since)
	if err != nil {
		return "", nil, err
	}
	defer rows.Close()
	var out []signalRow
	for rows.Next() {
		var x signalRow
		if err := rows.Scan(&x.URL, &x.Description, &x.ChangedAt, &x.FetchedAt, &x.RunID, &x.LastOutcome, &x.LastError); err != nil {
			return "", nil, err
		}
		out = append(out, x)
	}
	if err := rows.Err(); err != nil {
		return "", nil, err
	}
	return "signals", map[string]any{"Nav": "signals", "Rows": out}, nil
}

type snapshotRow struct {
	Version    int64
	Schema     int
	Size       int
	SHA        string
	RunID      *int64
	RollbackOf *int64
	CreatedAt  time.Time
	Changes    int
}

func (s *server) snapshots(r *http.Request) (string, any, error) {
	rows, err := s.db.Query(r.Context(), `
SELECT version, schema_version, size_bytes, sha256, run_id, rollback_of, created_at, jsonb_array_length(changelog)
FROM catalog_snapshots ORDER BY version DESC LIMIT 100`)
	if err != nil {
		return "", nil, err
	}
	defer rows.Close()
	var out []snapshotRow
	for rows.Next() {
		var x snapshotRow
		if err := rows.Scan(&x.Version, &x.Schema, &x.Size, &x.SHA, &x.RunID, &x.RollbackOf, &x.CreatedAt, &x.Changes); err != nil {
			return "", nil, err
		}
		out = append(out, x)
	}
	if err := rows.Err(); err != nil {
		return "", nil, err
	}
	return "snapshots", map[string]any{"Nav": "snapshots", "Rows": out}, nil
}
