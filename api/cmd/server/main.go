// Command server runs the API: a public listener for the app and an internal
// listener for the review page. See docs/specs/server-interfaces.md section 3.
package main

import (
	"context"
	"errors"
	"fmt"
	"log/slog"
	"net"
	"net/http"
	"os"
	"os/signal"
	"syscall"
	"time"

	"cccompare.app/api/internal/catalog"
	"cccompare.app/api/internal/openrouter"
	"cccompare.app/api/internal/platform"
	"cccompare.app/api/internal/review"
	"cccompare.app/api/internal/templates"
	"cccompare.app/api/internal/templating"
)

const shutdownTimeout = 10 * time.Second

func main() {
	if err := run(context.Background(), os.Getenv); err != nil {
		slog.New(slog.NewJSONHandler(os.Stderr, nil)).Error("server stopped", "err", err)
		os.Exit(1)
	}
}

func run(ctx context.Context, getenv func(string) string) error {
	cfg, err := platform.LoadConfig(getenv)
	if err != nil {
		return err
	}
	logger := slog.New(slog.NewJSONHandler(os.Stderr, &slog.HandlerOptions{Level: cfg.LogLevel}))

	ctx, stop := signal.NotifyContext(ctx, syscall.SIGINT, syscall.SIGTERM)
	defer stop()

	pool, err := platform.OpenPool(ctx, cfg.DatabaseURL)
	if err != nil {
		return err
	}
	defer pool.Close()

	if err := platform.Migrate(ctx, pool, cfg.MigrationsDir, cfg.SeedsDir, logger); err != nil {
		return err
	}

	deps := platform.Deps{
		Config: cfg,
		DB:     pool,
		Logger: logger,
		Now:    time.Now,
	}
	if cfg.OpenRouterAPIKey != "" {
		deps.LLM = openrouter.New(cfg.OpenRouterAPIKey, cfg.OpenRouterBaseURL, cfg.OpenRouterModel, nil)
	} else {
		logger.Warn("OPENROUTER_API_KEY is empty; template generation is disabled")
	}

	muxes := platform.NewMuxes()
	registrations := []struct {
		name string
		fn   func(platform.Muxes, platform.Deps) error
	}{
		{"catalog", catalog.Register},
		{"templates", templates.Register},
		{"templating", templating.Register},
		{"review", review.Register},
	}
	for _, reg := range registrations {
		if err := reg.fn(muxes, deps); err != nil {
			return fmt.Errorf("register %s: %w", reg.name, err)
		}
	}
	health := platform.HealthHandler(pool)
	muxes.Public.Handle("GET /healthz", health)
	muxes.Internal.Handle("GET /healthz", health)
	// Unknown public routes get the openapi Error body instead of plain text.
	muxes.Public.Handle("/", http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		platform.WriteError(w, http.StatusNotFound, platform.CodeNotFound, "no such route")
	}))

	servers := []*http.Server{
		newServer(cfg.PublicAddr, muxes.Public, logger),
		newServer(cfg.InternalAddr, muxes.Internal, logger),
	}
	return serve(ctx, servers, logger)
}

func newServer(addr string, mux *http.ServeMux, logger *slog.Logger) *http.Server {
	return &http.Server{
		Addr:              addr,
		Handler:           platform.AccessLog(logger, platform.Recover(logger, mux)),
		ReadHeaderTimeout: 5 * time.Second,
		ReadTimeout:       15 * time.Second,
		WriteTimeout:      60 * time.Second,
		IdleTimeout:       60 * time.Second,
		ErrorLog:          slog.NewLogLogger(logger.Handler(), slog.LevelWarn),
	}
}

// serve listens on every server, then waits for ctx to end or a server to
// fail, and shuts all of them down within shutdownTimeout.
func serve(ctx context.Context, servers []*http.Server, logger *slog.Logger) error {
	listeners := make([]net.Listener, 0, len(servers))
	for _, s := range servers {
		ln, err := net.Listen("tcp", s.Addr)
		if err != nil {
			for _, l := range listeners {
				_ = l.Close()
			}
			return fmt.Errorf("listen %s: %w", s.Addr, err)
		}
		listeners = append(listeners, ln)
	}

	errc := make(chan error, len(servers))
	for i, s := range servers {
		logger.Info("listening", "addr", listeners[i].Addr().String())
		go func() {
			if err := s.Serve(listeners[i]); err != nil && !errors.Is(err, http.ErrServerClosed) {
				errc <- fmt.Errorf("serve %s: %w", s.Addr, err)
				return
			}
			errc <- nil
		}()
	}

	var runErr error
	select {
	case <-ctx.Done():
		logger.Info("shutting down")
	case runErr = <-errc:
		logger.Error("listener failed; shutting down", "err", runErr)
	}

	shutdownCtx, cancel := context.WithTimeout(context.WithoutCancel(ctx), shutdownTimeout)
	defer cancel()
	for _, s := range servers {
		if err := s.Shutdown(shutdownCtx); err != nil {
			logger.Error("shutdown", "addr", s.Addr, "err", err)
			_ = s.Close()
		}
	}
	return runErr
}
