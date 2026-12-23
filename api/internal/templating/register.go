package templating

import (
	"errors"
	"fmt"
	"net/http"

	"thecodepapaya.dev/cardmaxxing/api/internal/platform"
	"thecodepapaya.dev/cardmaxxing/api/internal/ratelimit"
	"thecodepapaya.dev/cardmaxxing/api/internal/templates"
)

// Register mounts POST /v1/templates/generate on the public mux, wrapped in
// app token check -> per-client rate limit -> 8 KiB body limit.
func Register(m platform.Muxes, d platform.Deps) error {
	if m.Public == nil {
		return errors.New("templating: public mux is nil")
	}
	if d.Config.AppToken == "" {
		return errors.New("templating: APP_TOKEN is required")
	}
	if d.DB == nil {
		return errors.New("templating: database pool is nil")
	}
	if d.Config.TemplateRatePerMinute < 1 || d.Config.TemplateRateBurst < 1 || d.Config.TemplateDailyCap < 1 {
		return fmt.Errorf("templating: rate %d/min, burst %d and daily cap %d must all be at least 1",
			d.Config.TemplateRatePerMinute, d.Config.TemplateRateBurst, d.Config.TemplateDailyCap)
	}
	now := d.Now
	if now == nil {
		return errors.New("templating: Deps.Now is nil")
	}
	svc := &Service{
		Repo:     NewPGRepo(d.DB),
		Store:    templates.NewStore(d.DB),
		LLM:      d.LLM,
		Validate: templates.Validate,
		Now:      now,
		DailyCap: d.Config.TemplateDailyCap,
		Logger:   d.Logger,
	}
	limiter := ratelimit.New(d.Config.TemplateRatePerMinute, d.Config.TemplateRateBurst, now)
	m.Public.Handle(Route, Handler(d.Config.AppToken, limiter, ratelimit.ClientKeyFunc(d.Config.ClientIPHeader), svc))
	return nil
}

// Handler wraps svc in the middleware chain of server-interfaces.md 3.4.
// Every response, errors from the middleware included, carries
// Cache-Control: no-store, so no CDN or proxy keeps one.
func Handler(appToken string, limiter *ratelimit.Limiter, clientKey func(*http.Request) string, svc *Service) http.Handler {
	if clientKey == nil {
		clientKey = ratelimit.ClientKey
	}
	return platform.NoStore(
		platform.RequireAppToken(appToken,
			limiter.Middleware(clientKey,
				platform.LimitBody(MaxBodyBytes, svc))))
}
