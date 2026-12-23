package platform

import (
	"context"
	"encoding/json"
	"errors"
	"log/slog"
	"net/http"
	"time"

	"github.com/jackc/pgx/v5/pgxpool"
)

// Deps is the single dependency bundle every feature package receives.
type Deps struct {
	Config Config
	DB     *pgxpool.Pool
	Logger *slog.Logger
	Now    func() time.Time // time.Now in main; fixed clocks in tests
	LLM    LLM              // nil when OPENROUTER_API_KEY is empty
}

// Muxes are the two listeners' routers.
type Muxes struct {
	Public   *http.ServeMux // PUBLIC_ADDR
	Internal *http.ServeMux // INTERNAL_ADDR, review page only
}

// NewMuxes returns a pair of empty routers.
func NewMuxes() Muxes {
	return Muxes{Public: http.NewServeMux(), Internal: http.NewServeMux()}
}

// ChatMessage is one message of a chat request.
type ChatMessage struct {
	Role    string // "system" | "user" | "assistant"
	Content string
}

// ChatRequest is what server code sends to a model.
type ChatRequest struct {
	Messages    []ChatMessage
	SchemaName  string          // name for response_format json_schema; empty = free text
	JSONSchema  json.RawMessage // strict JSON schema the reply must satisfy; nil = free text
	MaxTokens   int
	Temperature float64
}

// ChatResponse is the model's reply.
type ChatResponse struct {
	Content          string // the assistant message text (JSON when JSONSchema was set)
	Model            string // model id reported by the provider
	PromptTokens     int
	CompletionTokens int
}

// LLM is the only way server code talks to a model.
type LLM interface {
	Chat(ctx context.Context, req ChatRequest) (ChatResponse, error)
}

// ErrLLMUnavailable reports a transport failure, a 5xx or a 429 from the provider.
var ErrLLMUnavailable = errors.New("llm unavailable")
