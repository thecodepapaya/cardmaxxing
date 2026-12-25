package main

import (
	"encoding/json"
	"fmt"
	"maps"
	"slices"
	"time"
)

// The part `lounges` of the data pack (docs/specs/lounges-and-benefits.md section 3).

type loungesPart struct {
	Documents []struct {
		ID     string `json:"id"`
		ReadOn string `json:"read_on"`
	} `json:"documents"`
	Places []struct {
		Kind string `json:"kind"`
		Code string `json:"code"`
	} `json:"places"`
	Programmes []struct {
		ID string `json:"id"`
	} `json:"programmes"`
	Lounges []struct {
		ID     string `json:"id"`
		Kind   string `json:"kind"`
		Place  string `json:"place"`
		Access []struct {
			Programme string `json:"programme"`
			Document  string `json:"document"`
		} `json:"access"`
	} `json:"lounges"`
}

// loungeProblems: every array in its order and without repeats, every name leads to a row,
// every row is named, and every read_on is a day. linked holds the programmes the card links
// of the catalog name; nil when the catalog could not be read.
func loungeProblems(p loungesPart, linked map[string]bool) []string {
	var out []string
	rows := func(what string, ids []string, named map[string]bool) {
		have := map[string]bool{}
		for i, id := range ids {
			if i > 0 && ids[i-1] >= id {
				out = append(out, fmt.Sprintf("%s are not ascending and unique at %s", what, id))
			}
			have[id] = true
			if named != nil && !named[id] {
				out = append(out, fmt.Sprintf("%s: nothing names %s", what, id))
			}
		}
		for _, id := range slices.Sorted(maps.Keys(named)) {
			if !have[id] {
				out = append(out, fmt.Sprintf("%s: %s is named and not there", what, id))
			}
		}
	}
	documents, places, programmes := map[string]bool{}, map[string]bool{}, map[string]bool{}
	var ids []string
	for _, l := range p.Lounges {
		ids = append(ids, l.ID)
		places[l.Kind+" "+l.Place] = true
		var access []string
		for _, a := range l.Access {
			access = append(access, a.Programme)
			documents[a.Document], programmes[a.Programme] = true, true
		}
		rows("access of "+l.ID, access, nil)
	}
	rows("lounges", ids, nil)
	ids = nil
	for _, d := range p.Documents {
		ids = append(ids, d.ID)
		if _, err := time.Parse(time.DateOnly, d.ReadOn); err != nil {
			out = append(out, fmt.Sprintf("read_on %q of document %s is not a day", d.ReadOn, d.ID))
		}
	}
	rows("documents", ids, documents)
	ids = nil
	for _, x := range p.Places {
		ids = append(ids, x.Kind+" "+x.Code)
	}
	rows("places", ids, places)
	ids = nil
	for _, x := range p.Programmes {
		ids = append(ids, x.ID)
	}
	if linked == nil {
		rows("programmes", ids, nil)
		return out
	}
	maps.Copy(programmes, linked)
	rows("programmes", ids, programmes)
	return out
}

func checkLounges(rep *Report, dir string, raws map[string][]byte) {
	var part loungesPart
	if json.Unmarshal(raws["lounges"], &part) != nil {
		return
	}
	var catalog struct {
		CardProgrammes []struct {
			ProgrammeID string `json:"programme_id"`
		} `json:"card_programmes"`
	}
	var linked map[string]bool
	if json.Unmarshal(raws["catalog"], &catalog) == nil {
		linked = map[string]bool{}
		for _, c := range catalog.CardProgrammes {
			linked[c.ProgrammeID] = true
		}
	}
	for _, problem := range loungeProblems(part, linked) {
		rep.Fail("pack", dir+"/lounges.json", "%s", problem)
	}
}
