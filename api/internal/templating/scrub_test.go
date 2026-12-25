package templating

import (
	"math/rand"
	"net/http"
	"regexp"
	"strings"
	"testing"
	"time"

	"thecodepapaya.dev/cardmaxxing/api/internal/openrouter"
	"thecodepapaya.dev/cardmaxxing/api/internal/platform"
	"thecodepapaya.dev/cardmaxxing/api/internal/scrubcheck"
)

// Every text here is synthetic.

// TestCheckScrubbedAcceptsScrubbedText: correctly scrubbed texts, including
// every placeholder of template-format.md 9.1 and short digit runs, pass.
func TestCheckScrubbedAcceptsScrubbedText(t *testing.T) {
	ok := []string{
		auSample,
		"Rs.{AMT} spent on card XX{CARD4} at {MERCHANT} on {DATE:dd-MMM-yy}",
		"INR {AMT} debited from A/c XX{ACCT} on {DATE:dd/MM/yyyy} {TIME:hh:mm a}. UPI Ref {REF}",
		"₹{AMT} sent to {VPA} ({NAME}). Not you? Call {PHONE} or mail {EMAIL} or see {URL}",
		"Rs {AMT} paid. Avl Bal Rs {BAL}. {NUM} points earned",
		"Your EMI of Rs.{AMT} for 12 months, 3 of 123 left", // runs of up to three digits
		"OTP is not shared. 1 2 3 4 5 6",                    // separated digits
		"Rs.{AMT} at {MERCHANT}. Txn 123-456-789",
		"Card 12.34.56",
		"Pay before {DATE:yyyy-MM-dd}", // format letters, not digits
		"Email us @ support desk",      // '@' not between an address
		"Trust in 999 and rs {AMT}",
		"Prices on wwwhat site",
	}
	for _, s := range ok {
		if p := checkScrubbed(s); p != textOK {
			t.Errorf("rejected scrubbed text %q: %s", s, p)
		}
	}
}

// TestCheckScrubbedRejectsLeaks: text still holding a value the scrubber
// must replace is rejected.
func TestCheckScrubbedRejectsLeaks(t *testing.T) {
	bad := []string{
		"1234",
		"Card XX4821 used",
		"A/c no 000012345 debited",
		"Call 9000000001",
		"Ref 600112345678",
		"Rs.{AMT} spent on {DATE:dd-MM-yyyy} 21-12-2026", // year is a run of four
		"Rs.500 spent",
		"Rs 50 spent",
		"rs.5 spent",
		"RS.5 spent",
		"INR 7 spent",
		"inr75.20",
		"₹1 spent",
		"₹ 99 spent",
		"Rs.५ spent", // Devanagari digit after a currency marker
		"Sent to someone@okbank",
		"Mail a.b@example.org",
		"See https://example.com/a",
		"See HTTP://EXAMPLE.COM",
		"See www.example.com",
		"Card XX１２３４", // full-width
		"Card XX१२३४", // Devanagari
		"Card XX১২৩৪", // Bengali
		"Card XX12３४", // mixed scripts
		"Avl bal {BAL}, card 98765432109876",
	}
	for _, s := range bad {
		if p := checkScrubbed(s); p != textUnscrubbed {
			t.Errorf("accepted unscrubbed text %q", s)
		}
	}
}

// TestCheckScrubbedProperty: for random texts over an alphabet rich in ASCII
// digits, the check rejects every text holding a run of four or more ASCII
// digits (the documented rule and the database CHECK), so the database can
// never refuse a text the handler let through.
func TestCheckScrubbedProperty(t *testing.T) {
	alphabet := []rune("0123456789 .,-/:XxRsINabc{}@٣१")
	ascii4 := regexp.MustCompile(`[0-9]{4,}`)
	rng := rand.New(rand.NewSource(42))
	rejected, accepted := 0, 0
	for i := 0; i < 20000; i++ {
		n := 1 + rng.Intn(24)
		r := make([]rune, n)
		for j := range r {
			r[j] = alphabet[rng.Intn(len(alphabet))]
		}
		s := string(r)
		p := checkScrubbed(s)
		if ascii4.MatchString(s) && p != textUnscrubbed {
			t.Fatalf("accepted %q, which has a run of four ASCII digits", s)
		}
		if p == textUnscrubbed {
			rejected++
		} else {
			accepted++
		}
	}
	if rejected == 0 || accepted == 0 {
		t.Fatalf("degenerate sample: %d rejected, %d accepted", rejected, accepted)
	}
}

func TestCheckTextCountsCodePoints(t *testing.T) {
	cases := []struct {
		s    string
		want textProblem
	}{
		{strings.Repeat("a", MaxTextCodePoints), textOK},
		{strings.Repeat("a", MaxTextCodePoints+1), textTooLong},
		{strings.Repeat("₹", MaxTextCodePoints), textOK}, // 3 bytes each
		{strings.Repeat("😀", MaxTextCodePoints), textOK}, // 4 bytes each
		{strings.Repeat("₹", MaxTextCodePoints+1), textTooLong},
		{"", textUnscrubbed}, // rule empty; the handler answers 400 before this
		{" ", textUnscrubbed},
		{"Rs.{AMT}\u00a0spent", textUnscrubbed}, // rule non_canonical_space
	}
	for _, c := range cases {
		if got := checkText(c.s); got != c.want {
			t.Errorf("len %d runes: got %q, want %q", len([]rune(c.s)), got, c.want)
		}
	}
}

// TestUnscrubbedTextNeverLeavesTheServer: every unscrubbed text is refused
// before any database row, cache lookup or model call, and the error body
// never echoes the text. JSON escapes are decoded before the check.
func TestUnscrubbedTextNeverLeavesTheServer(t *testing.T) {
	e := newEnv(t, 1000)
	bodies := []string{
		reqBody("AUBANK", "Spent Rs.{AMT} on card XX4821", "spend"),
		reqBody("AUBANK", "Rs.75 spent on card XX{CARD4}", ""),
		reqBody("AUBANK", "Paid to someone@okbank", ""),
		reqBody("AUBANK", "Open https://example.com/t/abc", ""),
		reqBody("AUBANK", "Card XX４８２１", ""),
		reqBody("AUBANK", "Rs.{AMT}\u00a0spent", ""),
		reqBody("AUBANK", "Rs.{AMT}\nspent", ""),
		`{"sender_id":"AUBANK","scrubbed_text":"Card XX\u0034\u0038\u0032\u0031 used","scrub_rules":"` + scrubcheck.SHA256 + `"}`,
	}
	for _, b := range bodies {
		r := e.post(t, testToken, b)
		if r.code != http.StatusUnprocessableEntity || errCode(r) != platform.CodeUnscrubbedText {
			t.Errorf("%s: got %d %v", b, r.code, r.body)
		}
		msg, _ := r.body["error"].(map[string]any)["message"].(string)
		for _, leak := range []string{"4821", "４８２１", "75", "someone", "example.com"} {
			if strings.Contains(msg, leak) {
				t.Errorf("error message echoes request content: %q", msg)
			}
		}
	}
	if n := len(e.llm.Calls()); n != 0 {
		t.Fatalf("model called %d times", n)
	}
	if n := len(e.repo.rows); n != 0 {
		t.Fatalf("%d request rows recorded", n)
	}
}

// TestDuplicateJSONKeysCannotSmuggleText: with a key given twice, the value
// checked is the value used (the last one), so an unscrubbed text cannot
// hide behind a scrubbed one.
func TestDuplicateJSONKeysCannotSmuggleText(t *testing.T) {
	e := newEnv(t, 1000)
	r := e.post(t, testToken, `{"sender_id":"AUBANK","scrubbed_text":"Rs.{AMT} ok","scrubbed_text":"Card XX4821","scrub_rules":"`+scrubcheck.SHA256+`"}`)
	if r.code != http.StatusUnprocessableEntity || errCode(r) != platform.CodeUnscrubbedText {
		t.Fatalf("got %d %v", r.code, r.body)
	}
	if len(e.llm.Calls()) != 0 || len(e.repo.rows) != 0 {
		t.Fatal("unscrubbed text went further")
	}
}

// TestLLMSeesOnlyScrubbedText: the user message sent to the model is built
// from the sender, the hint and the text alone, for random scrubbed inputs.
func TestLLMSeesOnlyScrubbedText(t *testing.T) {
	rng := rand.New(rand.NewSource(5))
	words := []string{"Rs.{AMT}", "XX{CARD4}", "{MERCHANT}", "on", "{DATE:dd-MM-yy}", "spent", "Avl", "Bal", "{BAL}", "12", "-"}
	for i := 0; i < 200; i++ {
		var parts []string
		for j := 0; j < 3+rng.Intn(10); j++ {
			parts = append(parts, words[rng.Intn(len(words))])
		}
		text := strings.Join(parts, " ")
		hint := ""
		var hp *string
		if rng.Intn(2) == 0 {
			hint = EventTypes[rng.Intn(len(EventTypes))]
			hp = &hint
		}
		req := buildRequest("AUBANK", text, hp)
		if req.Temperature != 0 || len(req.Messages) != 2 || req.Messages[0].Content != systemPrompt {
			t.Fatalf("request shape %+v", req)
		}
		user := req.Messages[1].Content
		if !strings.HasSuffix(user, "\n"+text) || !strings.Contains(user, "AUBANK") {
			t.Fatalf("user message %q", user)
		}
		rest := strings.TrimSuffix(user, text)
		allowed := "Sender id: AUBANK\n"
		if hp != nil {
			allowed += "Event type hint: " + hint + "\n"
		}
		allowed += "Scrubbed SMS:\n"
		if rest != allowed {
			t.Fatalf("user message carries more than sender, hint and text: %q", rest)
		}
	}
}

// TestDailyCapFollowsIndiaMidnight: the cap resets at 00:00 IST (18:30 UTC),
// not at UTC midnight, and Retry-After counts down to that instant.
func TestDailyCapFollowsIndiaMidnight(t *testing.T) {
	e := newEnv(t, 1000)
	e.svc.DailyCap = 1
	// 23:59:58 IST on 23 Dec.
	e.now = time.Date(2026, 12, 23, 18, 29, 58, 0, time.UTC)
	if r := e.post(t, testToken, reqBody("AUBANK", auSample+" a", "")); r.code != 503 {
		t.Fatalf("first: %d %v", r.code, r.body)
	}
	r := e.post(t, testToken, reqBody("AUBANK", auSample+" b", ""))
	if r.code != 429 || errCode(r) != platform.CodeDailyCapReached || r.retry != "3" {
		t.Fatalf("capped: %d %v retry=%q", r.code, r.body, r.retry)
	}
	// 23:59:59.999 IST: still the same day.
	e.now = time.Date(2026, 12, 23, 18, 29, 59, 999_000_000, time.UTC)
	if r := e.post(t, testToken, reqBody("AUBANK", auSample+" c", "")); r.code != 429 || r.retry != "1" {
		t.Fatalf("last instant: %d retry=%q", r.code, r.retry)
	}
	// 00:00:00 IST on 24 Dec: a new day, although it is still 23 Dec in UTC.
	e.now = time.Date(2026, 12, 23, 18, 30, 0, 0, time.UTC)
	if r := e.post(t, testToken, reqBody("AUBANK", auSample+" d", "")); r.code != 503 {
		t.Fatalf("IST midnight: %d %v", r.code, r.body)
	}
	// UTC midnight is mid-morning in India: the 24 Dec quota is spent.
	e.now = time.Date(2026, 12, 24, 0, 0, 0, 0, time.UTC)
	r = e.post(t, testToken, reqBody("AUBANK", auSample+" e", ""))
	if r.code != 429 || r.retry != "66601" { // 18.5 h to 00:00 IST on 25 Dec, plus one
		t.Fatalf("UTC midnight: %d retry=%q", r.code, r.retry)
	}
}

// TestCacheHitsDoNotCountTowardCap: replays of a succeeded request are served
// from cache even when the cap is reached, and add no model calls.
func TestCacheHitsDoNotCountTowardCap(t *testing.T) {
	e := newEnv(t, 1000)
	e.svc.DailyCap = 1
	e.llm.Replies = []openrouter.FakeReply{{Response: platform.ChatResponse{Content: auOutput(auPattern)}}}
	if r := e.post(t, testToken, reqBody("AUBANK", auSample, "")); r.code != 200 {
		t.Fatalf("first: %d %v", r.code, r.body)
	}
	for i := 0; i < 5; i++ {
		r := e.post(t, testToken, reqBody("AUBANK", auSample, ""))
		if r.code != 200 || r.body["cached"] != true {
			t.Fatalf("replay %d: %d %v", i, r.code, r.body)
		}
	}
	if len(e.llm.Calls()) != 1 {
		t.Fatalf("model calls = %d", len(e.llm.Calls()))
	}
	// A different sender with the same text is not a cache hit and is capped.
	if r := e.post(t, testToken, reqBody("HDFCBK", auSample, "")); r.code != 429 {
		t.Fatalf("other sender: %d %v", r.code, r.body)
	}
}

// TestUnauthenticatedRequestsDoNotSpendRateTokens: the app token is checked
// before the rate limit, so requests without it cannot exhaust a client's
// bucket, and with an empty bucket a bad token still gets 401.
func TestUnauthenticatedRequestsDoNotSpendRateTokens(t *testing.T) {
	e := newEnv(t, 1)
	for i := 0; i < 10; i++ {
		if r := e.post(t, "wrong-token-but-long-enough-0123456789", reqBody("AUBANK", auSample, "")); r.code != 401 {
			t.Fatalf("bad token %d: %d", i, r.code)
		}
	}
	if r := e.post(t, testToken, reqBody("AUBANK", auSample, "")); r.code == 429 {
		t.Fatal("bucket was drained by unauthenticated requests")
	}
	if r := e.post(t, testToken, reqBody("AUBANK", auSample+" x", "")); r.code != 429 || errCode(r) != "rate_limited" || r.retry == "" {
		t.Fatalf("second: %d %v", r.code, r.body)
	}
	if r := e.post(t, "", reqBody("AUBANK", auSample, "")); r.code != 401 {
		t.Fatalf("no token with empty bucket: %d", r.code)
	}
}
