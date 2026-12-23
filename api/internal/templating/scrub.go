package templating

import "thecodepapaya.dev/cardmaxxing/api/internal/scrubcheck"

// MaxTextCodePoints is the longest scrubbed text accepted (openapi
// GenerateTemplateRequest.scrubbed_text, rule too_long of
// docs/specs/scrub-check/scrub-check.json).
const MaxTextCodePoints = 2000

// textProblem names why a request text is unacceptable; "" means acceptable.
// The values are the API error codes the handler answers with.
type textProblem string

const (
	textOK         textProblem = ""
	textTooLong    textProblem = "text_too_long"
	textUnscrubbed textProblem = "unscrubbed_text"
)

// checkText runs the shared scrubbed-text check (docs/specs/scrub-check.md),
// the same rule file the phone applies before upload. The server must never
// store or forward personal data, so a text that breaks any rule is refused
// unseen. text_too_long keeps its own API code; every other reason
// (text_empty, not_canonical, unscrubbed_text) answers unscrubbed_text.
func checkText(text string) textProblem {
	v := scrubcheck.Check(text)
	switch {
	case v == nil:
		return textOK
	case v.Reason == scrubcheck.ReasonTooLong:
		return textTooLong
	default:
		return textUnscrubbed
	}
}

// checkScrubbed reports whether text still carries a value the scrubber
// replaces with a placeholder: only the unscrubbed_text rules, so a model
// description is judged on content and not on its length or line breaks.
func checkScrubbed(text string) textProblem {
	if scrubcheck.Rules.Check(text, func(r string) bool { return r == scrubcheck.ReasonUnscrubbed }) != nil {
		return textUnscrubbed
	}
	return textOK
}
