package main

import (
	"encoding/json"
	"errors"
	"io/fs"
	"os"
	"strings"
)

// CheckCatalogIssuers compares the registry's issuers with the catalog seed
// (db/seeds/catalog/catalog_seed.json), which owns the issuers of the seeded
// card products. An issuer the catalog has must appear here with the same id,
// name, short name and website; a registry issuer may not reuse a catalog
// issuer's name or short name under another id, because that would create a
// duplicate issuer and attach senders to it instead of to the catalog's cards.
// A missing catalog file is not an error (found reports false).
func CheckCatalogIssuers(reg *Registry, catalogPath string) (found bool, errs problems) {
	b, err := os.ReadFile(catalogPath)
	if errors.Is(err, fs.ErrNotExist) {
		return false, nil
	}
	if err != nil {
		errs.add("catalog seed: %v", err)
		return true, errs
	}
	var cat struct {
		Issuers []Issuer `json:"issuers"`
	}
	if err := json.Unmarshal(b, &cat); err != nil {
		errs.add("catalog seed: %v", err)
		return true, errs
	}
	str := func(p *string) string {
		if p == nil {
			return ""
		}
		return *p
	}
	byID := map[string]Issuer{}
	for _, c := range cat.Issuers {
		byID[c.ID] = c
	}
	for _, r := range reg.Issuers {
		if c, ok := byID[r.ID]; ok {
			if r.Name != c.Name || r.ShortName != c.ShortName || str(r.Website) != str(c.Website) {
				errs.add("issuer %q: differs from the catalog seed (catalog: %q / %q / %q)", r.ID, c.Name, c.ShortName, str(c.Website))
			}
			continue
		}
		for _, c := range cat.Issuers {
			for _, a := range []string{r.Name, r.ShortName} {
				for _, b := range []string{c.Name, c.ShortName} {
					if strings.EqualFold(a, b) {
						errs.add("issuer %q: %q is the catalog issuer %q; use the catalog id", r.ID, a, c.ID)
					}
				}
			}
		}
	}
	return true, errs
}
