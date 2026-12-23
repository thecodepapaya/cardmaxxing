package main

import (
	"context"
	"os"
	"path/filepath"

	"github.com/getkin/kin-openapi/openapi3"
)

// CheckOpenAPI parses api/openapi.yaml and validates it as an OpenAPI document.
func CheckOpenAPI(rep *Report, root string) {
	p := filepath.Join(root, openapiPath)
	if _, err := os.Stat(p); err != nil {
		rep.Note("%s not found, skipped", openapiPath)
		return
	}
	loader := openapi3.NewLoader()
	loader.IsExternalRefsAllowed = true
	loader.ReadFromURIFunc = openapi3.URIMapCachePerLoader(openapi3.ReadFromFile) // local files only, no cross-run cache
	doc, err := loader.LoadFromFile(p)
	if err != nil {
		rep.Fail("openapi", openapiPath, "does not parse: %v", err)
		return
	}
	if err := doc.Validate(context.Background()); err != nil {
		rep.Fail("openapi", openapiPath, "invalid OpenAPI document: %v", err)
		return
	}
	if doc.Paths == nil || doc.Paths.Len() == 0 {
		rep.Fail("openapi", openapiPath, "document declares no paths")
		return
	}
	rep.Pass()
}
