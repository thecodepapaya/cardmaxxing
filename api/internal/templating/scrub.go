package templating

import (
	"regexp"
	"unicode/utf8"
)

// MaxTextCodePoints is the longest scrubbed text accepted (openapi
// GenerateTemplateRequest.scrubbed_text).
const MaxTextCodePoints = 2000

// Checks that scrubbed text really is scrubbed. The server must never store
// or forward personal data, so text that still carries a value the phone's
// scrubber should have replaced with a placeholder is rejected unseen.
var (
	// The rule of server-interfaces.md section 3.4 step 2 (and the database
	// CHECK): card, account and reference numbers, phone numbers and most
	// amounts are runs of four or more digits. \p{Nd} widens the documented
	// [0-9]{4,} to every Unicode decimal digit (full-width, Devanagari, ...)
	// and to mixed runs, so digits written in another script cannot slip
	// through; it accepts everything the documented rule accepts minus those.
	reDigitRun = regexp.MustCompile(`\p{Nd}{4,}`)
	// The checks below go beyond the documented rule (see the report of this
	// package); each matches only text the phone's RuleScrubber always
	// replaces with a placeholder, so a correctly scrubbed text never trips
	// them.
	//
	// An amount the scrubber missed: a currency marker directly followed by a
	// digit ("Rs.500", "INR 75.20", "₹ 99"). Scrubbed text reads "Rs.{AMT}".
	reCurrencyAmount = regexp.MustCompile(`(?i)(?:\brs\.?|\binr|₹) ?\p{Nd}`)
	// An email address or UPI id the scrubber missed ({EMAIL}, {VPA}).
	reAtAddress = regexp.MustCompile(`[A-Za-z0-9._-]@[A-Za-z]`)
	// A link the scrubber missed ({URL}); links can carry personal tokens.
	reLink = regexp.MustCompile(`(?i)\bhttps?://|\bwww\.`)
)

// textProblem names why a request text is unacceptable; "" means acceptable.
type textProblem string

const (
	textOK         textProblem = ""
	textTooLong    textProblem = "text_too_long"
	textUnscrubbed textProblem = "unscrubbed_text"
)

// checkLength reports whether text is within MaxTextCodePoints.
func checkLength(text string) textProblem {
	if utf8.RuneCountInString(text) > MaxTextCodePoints {
		return textTooLong
	}
	return textOK
}

// checkScrubbed reports whether text looks scrubbed.
func checkScrubbed(text string) textProblem {
	switch {
	case reDigitRun.MatchString(text),
		reCurrencyAmount.MatchString(text),
		reAtAddress.MatchString(text),
		reLink.MatchString(text):
		return textUnscrubbed
	}
	return textOK
}
