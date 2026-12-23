package templates

import (
	"regexp"
	"time"
)

// Rehydration check of template-format.md section 9.3 (rule T10).

var placeholderRe = regexp.MustCompile(`\{([A-Z0-9]+)(?::([^{}]*))?\}`)

type sampleSet struct {
	simple map[string]string
	date   time.Time
	clock  time.Time
}

var sampleSets = []sampleSet{
	{
		simple: map[string]string{
			"AMT": "1,234.56", "BAL": "98,765.43", "CARD4": "4321", "ACCT": "5566", "REF": "600112345678",
			"NAME": "TEST USER", "VPA": "merchant01@ybl", "MERCHANT": "ACME STORE", "NUM": "125",
			"PHONE": "9000000001", "EMAIL": "user@example.com", "URL": "https://example.com/a1",
		},
		date:  time.Date(2026, 11, 5, 0, 0, 0, 0, time.UTC),
		clock: time.Date(2000, 1, 1, 9, 5, 7, 0, time.UTC),
	},
	{
		simple: map[string]string{
			"AMT": "50", "BAL": "7,00,000.00", "CARD4": "9087", "ACCT": "778", "REF": "700298765431",
			"NAME": "Sample Person", "VPA": "sample.payee-2@oksbi", "MERCHANT": "Blue Kettle Cafe Pvt Ltd",
			"NUM": "2,400", "PHONE": "18000000002", "EMAIL": "x.y@example.org", "URL": "https://example.org/b/2",
		},
		date:  time.Date(2027, 1, 28, 0, 0, 0, 0, time.UTC),
		clock: time.Date(2000, 1, 1, 21, 47, 30, 0, time.UTC),
	},
}

// Rehydrate replaces every placeholder of a scrubbed text with the value of
// sample set 0 (A) or 1 (B). Unknown names are left as they are. ok is false
// when a DATE or TIME placeholder carries an invalid format.
func Rehydrate(scrubbed string, set int) (string, bool) {
	s := sampleSets[set]
	ok := true
	out := placeholderRe.ReplaceAllStringFunc(scrubbed, func(m string) string {
		sub := placeholderRe.FindStringSubmatch(m)
		name, format := sub[1], sub[2]
		switch name {
		case "DATE":
			v, err := renderDate(format, s.date)
			if err != nil {
				ok = false
				return m
			}
			return v
		case "TIME":
			v, err := renderTime(format, s.clock)
			if err != nil {
				ok = false
				return m
			}
			return v
		}
		if format != "" {
			return m
		}
		if v, found := s.simple[name]; found {
			return v
		}
		return m
	})
	return out, ok
}

func checkRehydration(t Template) error {
	receivedAt := time.Date(2026, 12, 15, 12, 0, 0, 0, time.FixedZone("IST", 5*3600+1800))
	for i, name := range []string{"A", "B"} {
		text, ok := Rehydrate(t.ScrubbedSample, i)
		if !ok {
			return fail("T10", "sample set %s: a DATE or TIME placeholder has a bad format", name)
		}
		probe := t
		probe.Status = "active"
		out := Match(MatchInput{
			Templates:  []Template{probe},
			Mode:       ModeNew,
			Sender:     t.Senders[0],
			Body:       text,
			ReceivedAt: receivedAt,
		})
		if !out.Matched {
			outcome := "no attempt"
			if len(out.Attempts) > 0 {
				outcome = out.Attempts[0].Outcome
			}
			return fail("T10", "sample set %s does not match the template (%s)", name, outcome)
		}
	}
	return nil
}
