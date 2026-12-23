package templating

import (
	"context"
	"errors"
	"fmt"
	"net/http"

	"cccompare.app/api/internal/platform"
	"cccompare.app/api/internal/ratelimit"
	"cccompare.app/api/internal/templates"
	"cccompare.app/api/internal/templating/engine"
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
		Store:    StoreAdapter{S: templates.NewStore(d.DB)},
		LLM:      d.LLM,
		Validate: ValidateBoth,
		Now:      now,
		DailyCap: d.Config.TemplateDailyCap,
		Logger:   d.Logger,
	}
	limiter := ratelimit.New(d.Config.TemplateRatePerMinute, d.Config.TemplateRateBurst, now)
	m.Public.Handle(Route, Handler(d.Config.AppToken, limiter, svc))
	return nil
}

// Handler wraps svc in the middleware chain of server-interfaces.md 3.4.
func Handler(appToken string, limiter *ratelimit.Limiter, svc *Service) http.Handler {
	return platform.RequireAppToken(appToken,
		limiter.Middleware(ratelimit.ClientKey,
			platform.LimitBody(MaxBodyBytes, svc)))
}

// ValidateBoth runs this package's validator and templates.Validate, the
// validator the spec names, and reports the first failure as an
// *engine.RuleError.
func ValidateBoth(t engine.Template) error {
	if err := engine.Validate(t); err != nil {
		return err
	}
	if err := templates.Validate(templates.Template(t)); err != nil {
		var re *templates.RuleError
		if errors.As(err, &re) {
			return &engine.RuleError{Code: re.Code, Detail: re.Detail}
		}
		return &engine.RuleError{Code: "T01", Detail: err.Error()}
	}
	return nil
}

// StoreAdapter adapts *templates.Store to TemplateStore.
type StoreAdapter struct{ S *templates.Store }

// InsertCandidate implements TemplateStore.
func (a StoreAdapter) InsertCandidate(ctx context.Context, t engine.Template) (engine.Template, bool, error) {
	got, existed, err := a.S.InsertCandidate(ctx, templates.Template(t))
	return engine.Template(got), existed, err
}

// Get implements TemplateStore.
func (a StoreAdapter) Get(ctx context.Context, id string) (engine.Template, error) {
	got, err := a.S.Get(ctx, id)
	return engine.Template(got), err
}
