package review

// Three gaps of /lounges?show=gaps that come from reading (lounges-and-benefits.md section 6):
// lists read short, names not recognised, and documents that cannot be read any more.

import (
	"context"
	"regexp"
	"slices"
	"strconv"
	"strings"
	"time"
)

// gapNote is a gap told in words.
type gapNote struct {
	Title, Under, Text string
	Quote, URL         string
	To, Button         string // where it is settled
	Refuse             int64  // the fact that "Not right" refuses
}

const (
	unreadableDays = 30
	numberedShare  = 0.8
	numberedMin    = 5 // fewer lines prove no numbering
)

func (s *server) readingGaps(ctx context.Context) ([]loungeGap, error) {
	names := loungeGap{ID: "names", Title: "Names not recognised", Why: "A document names a place, a card, a list or a lounge that matches nothing here, or more than one. It stays out until that is settled."}
	all, err := findings(ctx, s.db, "", "", "")
	if err != nil {
		return nil, err
	}
	lists := map[string]string{}
	rows, err := s.db.Query(ctx, `SELECT id, name FROM lounge_programmes WHERE lifecycle <> 'rejected'`)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	for rows.Next() {
		var id, name string
		if err := rows.Scan(&id, &name); err != nil {
			return nil, err
		}
		lists[id] = name
	}
	if err := rows.Err(); err != nil {
		return nil, err
	}
	for _, f := range all {
		list, known := lists[f.List]
		if f.State != "waiting" || !f.Unknown || (!known && f.List != "x") {
			continue
		}
		n := gapNote{Title: f.Label(), Under: list, Text: f.Blocked, Quote: f.Quote, URL: f.URL, Refuse: f.ID}
		if n.Under == "" {
			n.Under = f.Bank
		}
		if to := f.Form(); to != "" {
			n.To, n.Button = to, "Set its list"
		}
		names.Notes = append(names.Notes, n)
	}
	short, err := s.shortLists(ctx, lists)
	if err != nil {
		return nil, err
	}
	stale, err := s.unreadable(ctx)
	if err != nil {
		return nil, err
	}
	var out []loungeGap
	for _, g := range []loungeGap{names, short, stale} {
		if g.N() > 0 {
			out = append(out, g)
		}
	}
	return out, nil
}

var rowNumber = regexp.MustCompile(`^\s*(\d{1,3})(?:[.):|\s]|$)`)

// shortLists are the lists whose document numbers its lines and some numbers were not read.
func (s *server) shortLists(ctx context.Context, lists map[string]string) (loungeGap, error) {
	g := loungeGap{ID: "short", Title: "Lists read only in part", Why: "The document numbers its lounges, and some numbers were not read. Compare with the document."}
	rows, err := s.db.Query(ctx, `SELECT DISTINCT f.source_id, src.url, split_part(f.entity_id, ':', 1), f.citation_quote
FROM extracted_facts f JOIN sources src ON src.id = f.source_id
WHERE f.entity_type = 'lounge_listing' AND coalesce(f.status_reason, '') NOT IN ('document_superseded', 'reextracted')
  AND f.citation_document_sha256 = coalesce(src.last_sha256, f.citation_document_sha256)
ORDER BY 1, 3, 4`)
	if err != nil {
		return g, err
	}
	defer rows.Close()
	type reading struct {
		list, url       string
		source          int64
		lines, numbered int
		numbers         []int
	}
	var all []*reading
	for rows.Next() {
		var source int64
		var url, list, quote string
		if err := rows.Scan(&source, &url, &list, &quote); err != nil {
			return g, err
		}
		if len(all) == 0 || all[len(all)-1].source != source || all[len(all)-1].list != list {
			all = append(all, &reading{list: list, url: url, source: source})
		}
		r := all[len(all)-1]
		r.lines++
		if m := rowNumber.FindStringSubmatch(quote); m != nil {
			n, _ := strconv.Atoi(m[1])
			r.numbered++
			r.numbers = append(r.numbers, n)
		}
	}
	if err := rows.Err(); err != nil {
		return g, err
	}
	for _, r := range all {
		if lists[r.list] == "" || r.lines < numberedMin || float64(r.numbered) < numberedShare*float64(r.lines) {
			continue
		}
		var missing []int
		for n := 1; n <= slices.Max(r.numbers); n++ {
			// Two lists of a document that share no number are numbered together.
			elsewhere := func(o *reading) bool {
				return o != r && o.source == r.source && slices.Contains(o.numbers, n) &&
					!slices.ContainsFunc(o.numbers, func(i int) bool { return slices.Contains(r.numbers, i) })
			}
			if !slices.Contains(r.numbers, n) && !slices.ContainsFunc(all, elsewhere) {
				missing = append(missing, n)
			}
		}
		if len(missing) > 0 {
			what := "line "
			if len(missing) > 1 {
				what = "lines "
			}
			g.Notes = append(g.Notes, gapNote{Title: lists[r.list], Under: strconv.Itoa(r.lines) + " lounges read",
				Text: "not read: " + what + ranges(missing), URL: r.url, To: listPath(r.list, "", 0), Button: "See the list"})
		}
	}
	return g, nil
}

// ranges writes ascending numbers shortly: "4, 7 to 9".
func ranges(ns []int) string {
	var out []string
	for i := 0; i < len(ns); {
		j := i
		for j+1 < len(ns) && ns[j+1] == ns[j]+1 {
			j++
		}
		switch j {
		case i:
			out = append(out, strconv.Itoa(ns[i]))
		case i + 1:
			out = append(out, strconv.Itoa(ns[i]), strconv.Itoa(ns[j]))
		default:
			out = append(out, strconv.Itoa(ns[i])+" to "+strconv.Itoa(ns[j]))
		}
		i = j + 1
	}
	return strings.Join(out, ", ")
}

// unreadable are the documents of lists that refuse the scraper, last read long ago.
func (s *server) unreadable(ctx context.Context) (loungeGap, error) {
	g := loungeGap{ID: "unread", Title: "Documents that cannot be read any more", Why: "The last try failed, and the last good reading is more than 30 days old. The list may have changed since."}
	rows, err := s.db.Query(ctx, `
WITH used AS (
    SELECT programme_id, source_id FROM lounge_aliases WHERE programme_id IS NOT NULL
    UNION SELECT programme_id, id FROM sources WHERE programme_id IS NOT NULL
    UNION SELECT pl.programme_id, f.source_id FROM programme_lounges pl JOIN extracted_facts f ON f.id = pl.fact_id)
SELECT s.url, string_agg(DISTINCT g.name, ', ' ORDER BY g.name), min(g.id), t.error, r.good
FROM used u JOIN lounge_programmes g ON g.id = u.programme_id AND g.lifecycle = 'listed' JOIN sources s ON s.id = u.source_id
LEFT JOIN seed_documents d ON d.source_id = s.id
JOIN LATERAL (SELECT outcome, error FROM source_fetches sf WHERE sf.source_id = s.id AND sf.outcome <> 'skipped'
    ORDER BY sf.fetched_at DESC, sf.id DESC LIMIT 1) t ON t.outcome = 'error'
CROSS JOIN LATERAL (SELECT greatest(d.retrieved_at,
    (SELECT max(sf.fetched_at) FROM source_fetches sf WHERE sf.source_id = s.id AND sf.document_sha256 IS NOT NULL)) AS good) r
WHERE s.tier BETWEEN 1 AND 3 AND coalesce(r.good, s.created_at) < $1
GROUP BY s.id, s.url, t.error, r.good ORDER BY 2, s.url`, s.now().AddDate(0, 0, -unreadableDays))
	if err != nil {
		return g, err
	}
	defer rows.Close()
	for rows.Next() {
		var n gapNote
		var list, why string
		var good *time.Time
		if err := rows.Scan(&n.URL, &n.Title, &list, &why, &good); err != nil {
			return g, err
		}
		n.Under = "never read"
		if good != nil {
			n.Under = "last read " + good.In(s.ist).Format("2 Jan 2006")
		}
		n.Text, n.To, n.Button = "last try: "+clip(why, 160), listPath(list, "", 0), "See the list"
		g.Notes = append(g.Notes, n)
	}
	return g, rows.Err()
}
