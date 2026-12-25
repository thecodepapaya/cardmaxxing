package templating

import (
	"encoding/json"
	"os"
	"path/filepath"
	"regexp"
	"strings"
	"testing"

	"thecodepapaya.dev/cardmaxxing/api/internal/templates"
)

// The sub-patterns that the prompt and template-format.md 9.2 suggest must pass
// the validator: a model that copies one must not be refused for it.
func TestSuggestedSubPatternsAreValid(t *testing.T) {
	spec, err := os.ReadFile(filepath.Join("..", "..", "..", "docs", "specs", "template-format.md"))
	if err != nil {
		t.Fatal(err)
	}
	_, line, ok := strings.Cut(string(spec), "3. Sub-patterns for placeholders")
	if !ok {
		t.Fatal("template-format.md 9.2 has moved")
	}
	line, _, _ = strings.Cut(line, "\n")
	prompt := func(name string) string {
		m := regexp.MustCompile(`\{` + name + `\}(?:, \{\w+\})?: (\S+)`).FindStringSubmatch(systemPrompt)
		if m == nil {
			t.Fatalf("the prompt suggests nothing for {%s}", name)
		}
		return m[1]
	}
	inSpec := func(name string) string {
		m := regexp.MustCompile("`([^`]+)` for (?:`\\{\\w+\\}` and )?`\\{" + name + "\\}`").FindStringSubmatch(line)
		if m == nil {
			t.Fatalf("9.2 suggests nothing for {%s}", name)
		}
		return m[1]
	}
	for where, sub := range map[string]func(string) string{"prompt": prompt, "9.2": inSpec} {
		rail := "upi"
		tpl := templates.Template{FormatVersion: 1, ID: "sub-patterns-v1", Senders: []string{"FAKEBK"}, EventType: "spend", Rail: &rail,
			FundingSource: "bank_account", Priority: 90, Status: "candidate", Origin: "generated",
			Pattern: `^Rs (?<amt>` + sub("AMT") + `) from (?<acct>` + sub("ACCT") + `) card (?<card>` + sub("CARD4") + `) to (?<vpa>` +
				sub("VPA") + `) for (?<shop>` + sub("MERCHANT") + `) ref (?<ref>` + sub("REF") + `)$`,
			Fields: json.RawMessage(`{"amount":{"group":"amt"},"account_suffix":{"group":"acct"},"card_last4":{"group":"card"},
				"vpa":{"group":"vpa"},"merchant":{"group":"shop"},"upi_ref":{"group":"ref"}}`),
			ScrubbedSample: "Rs {AMT} from {ACCT} card {CARD4} to {VPA} for {MERCHANT} ref {REF}"}
		if err := templates.Validate(tpl); err != nil {
			t.Errorf("%s: %v\n%s", where, err, tpl.Pattern)
		}
	}
}
