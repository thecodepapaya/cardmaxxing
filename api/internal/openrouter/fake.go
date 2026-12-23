package openrouter

import (
	"context"
	"errors"
	"sync"

	"thecodepapaya.dev/cardmaxxing/api/internal/platform"
)

// Fake is an in-memory platform.LLM for tests. It never touches the network.
// Each call takes the next entry of Replies; when Replies is exhausted it
// calls Func, and with neither it returns platform.ErrLLMUnavailable.
type Fake struct {
	mu      sync.Mutex
	Replies []FakeReply
	Func    func(ctx context.Context, req platform.ChatRequest) (platform.ChatResponse, error)
	calls   []platform.ChatRequest
}

// FakeReply is one canned answer.
type FakeReply struct {
	Response platform.ChatResponse
	Err      error
}

var _ platform.LLM = (*Fake)(nil)

// Chat records the request and returns the next canned answer.
func (f *Fake) Chat(ctx context.Context, req platform.ChatRequest) (platform.ChatResponse, error) {
	f.mu.Lock()
	f.calls = append(f.calls, req)
	var reply *FakeReply
	if len(f.Replies) > 0 {
		r := f.Replies[0]
		f.Replies = f.Replies[1:]
		reply = &r
	}
	fn := f.Func
	f.mu.Unlock()
	if err := ctx.Err(); err != nil {
		return platform.ChatResponse{}, errors.Join(platform.ErrLLMUnavailable, err)
	}
	if reply != nil {
		return reply.Response, reply.Err
	}
	if fn != nil {
		return fn(ctx, req)
	}
	return platform.ChatResponse{}, platform.ErrLLMUnavailable
}

// Calls returns a copy of the requests received so far.
func (f *Fake) Calls() []platform.ChatRequest {
	f.mu.Lock()
	defer f.mu.Unlock()
	return append([]platform.ChatRequest(nil), f.calls...)
}
