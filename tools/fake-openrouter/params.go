package main

import (
	"encoding/json"
	"slices"
	"sort"
)

// common holds the parameters every endpoint of openai/gpt-6-luna supports.
var common = []string{
	"include_reasoning", "reasoning", "reasoning_effort", "response_format",
	"structured_outputs", "tool_choice", "tools", "verbosity",
}

// endpoints mirrors supported_parameters of the configured model's endpoints
// (https://openrouter.ai/api/v1/models/openai/gpt-6-luna/endpoints, read
// 2026-12-24). None supports temperature or any other sampling parameter. When
// the configured model changes, update this list from the same URL.
var endpoints = [][]string{
	append([]string{"max_tokens", "seed"}, common...),            // openai, google-vertex
	append([]string{"max_tokens"}, common...),                    // amazon-bedrock
	append([]string{"max_completion_tokens", "seed"}, common...), // azure
}

// notParameters are top-level request keys that do not take part in routing.
var notParameters = []string{
	"messages", "metadata", "model", "models", "plugins", "provider", "route",
	"stream", "stream_options", "transforms", "usage", "user",
}

// unroutableParameters returns the parameters of a request that sets
// provider.require_parameters and that no single endpoint supports together,
// nil when the request can be routed.
func unroutableParameters(body []byte) []string {
	var req map[string]json.RawMessage
	if json.Unmarshal(body, &req) != nil {
		return nil
	}
	var provider struct {
		RequireParameters bool `json:"require_parameters"`
	}
	if json.Unmarshal(req["provider"], &provider) != nil || !provider.RequireParameters {
		return nil
	}
	var sent []string
	for k := range req {
		if !slices.Contains(notParameters, k) {
			sent = append(sent, k)
		}
	}
	sort.Strings(sent)
	for _, supported := range endpoints {
		if !slices.ContainsFunc(sent, func(p string) bool { return !slices.Contains(supported, p) }) {
			return nil
		}
	}
	return sent
}
