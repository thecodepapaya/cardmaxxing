package main

import (
	"context"
	"encoding/json"
	"fmt"
	"io"
	"net"
	"net/http"
	"strings"
	"time"

	"thecodepapaya.dev/cardmaxxing/api/internal/platform"
)

// Probe timeouts: healthcheck runs as the container HEALTHCHECK (distroless
// image, no shell or curl), status is for the operator and monitors.
const (
	healthcheckTimeout = 3 * time.Second
	statusTimeout      = 10 * time.Second
	maxProbeBody       = 1 << 20
)

// probeURL turns a listen address into a URL on this machine: an empty or
// unspecified host (":8080", "0.0.0.0:8080", "[::]:8080") becomes 127.0.0.1;
// a specific host is kept.
func probeURL(addr, path string) (string, error) {
	host, port, err := net.SplitHostPort(addr)
	if err != nil || port == "" {
		return "", fmt.Errorf("%q is not host:port", addr)
	}
	if ip := net.ParseIP(host); host == "" || (ip != nil && ip.IsUnspecified()) {
		host = "127.0.0.1"
	}
	return "http://" + net.JoinHostPort(host, port) + path, nil
}

// healthcheck GETs /healthz on PUBLIC_ADDR (default :8080) and returns 0 on
// 200, else 1. It reads only PUBLIC_ADDR, so it runs without the secrets.
func healthcheck(getenv func(string) string, stderr io.Writer) int {
	addr := strings.TrimSpace(getenv("PUBLIC_ADDR"))
	if addr == "" {
		addr = platform.DefaultPublicAddr
	}
	u, err := probeURL(addr, "/healthz")
	if err != nil {
		logf(stderr, "healthcheck: PUBLIC_ADDR %v\n", err)
		return 1
	}
	ctx, cancel := context.WithTimeout(context.Background(), healthcheckTimeout)
	defer cancel()
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, u, nil)
	if err != nil {
		logf(stderr, "healthcheck: %v\n", err)
		return 1
	}
	resp, err := noProxyClient().Do(req)
	if err != nil {
		logf(stderr, "healthcheck: %v\n", err)
		return 1
	}
	defer func() { _ = resp.Body.Close() }()
	_, _ = io.Copy(io.Discard, io.LimitReader(resp.Body, maxProbeBody))
	if resp.StatusCode != http.StatusOK {
		logf(stderr, "healthcheck: /healthz answered %d\n", resp.StatusCode)
		return 1
	}
	return 0
}

// status loads the full configuration (so NAME_FILE secrets work), GETs
// /status on INTERNAL_ADDR with Basic auth when REVIEW_PASSWORD is set,
// prints the body to stdout and returns 0 when its status is "ok", else 1.
func status(getenv func(string) string, stdout, stderr io.Writer) int {
	cfg, err := platform.LoadConfig(getenv)
	if err != nil {
		logf(stderr, "status: %v\n", err)
		return 1
	}
	u, err := probeURL(cfg.InternalAddr, "/status")
	if err != nil {
		logf(stderr, "status: INTERNAL_ADDR %v\n", err)
		return 1
	}
	ctx, cancel := context.WithTimeout(context.Background(), statusTimeout)
	defer cancel()
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, u, nil)
	if err != nil {
		logf(stderr, "status: %v\n", err)
		return 1
	}
	if cfg.ReviewPassword != "" {
		req.SetBasicAuth(cfg.ReviewUser, cfg.ReviewPassword)
	}
	resp, err := noProxyClient().Do(req)
	if err != nil {
		logf(stderr, "status: %v\n", err)
		return 1
	}
	defer func() { _ = resp.Body.Close() }()
	body, err := io.ReadAll(io.LimitReader(resp.Body, maxProbeBody))
	if err != nil {
		logf(stderr, "status: reading body: %v\n", err)
		return 1
	}
	if resp.StatusCode != http.StatusOK {
		logf(stderr, "status: /status answered %d\n", resp.StatusCode)
		return 1
	}
	_, _ = stdout.Write(body)
	var st struct {
		Status string `json:"status"`
	}
	if err := json.Unmarshal(body, &st); err != nil {
		logf(stderr, "status: body is not JSON: %v\n", err)
		return 1
	}
	if st.Status != "ok" {
		return 1
	}
	return 0
}

// noProxyClient ignores HTTP_PROXY: probes always talk to this machine.
func noProxyClient() *http.Client {
	return &http.Client{Transport: &http.Transport{Proxy: nil}, CheckRedirect: func(*http.Request, []*http.Request) error {
		return http.ErrUseLastResponse
	}}
}

func logf(w io.Writer, format string, a ...any) { _, _ = fmt.Fprintf(w, format, a...) }
