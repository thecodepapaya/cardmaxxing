"""LLM access through OpenRouter's OpenAI-compatible chat completions API.

Every call asks for JSON-schema structured output (``response_format`` of type
``json_schema`` with ``strict: true``) and sets ``provider.require_parameters``
so OpenRouter only routes to endpoints that honour the schema. That setting
covers every parameter sent: one that no endpoint of the model supports turns
the whole request into HTTP 404 "No endpoints found that can handle the
requested parameters". So the body holds only what the model's endpoints list in
``supported_parameters`` (https://openrouter.ai/api/v1/models/<id>/endpoints);
in particular no ``temperature``, which the GPT-6 models do not take.

Tests never reach the network: inject ``FakeLLMClient`` (scraper.core.fakes)
where a stage takes an ``LLMClient``, or give ``OpenRouterClient`` an
``httpx.Client`` built on ``httpx.MockTransport``.
"""

from __future__ import annotations

import json
import random
import time
from collections.abc import Callable
from dataclasses import dataclass
from typing import Any, Literal, Protocol, runtime_checkable

import httpx

from scraper.core.config import Settings
from scraper.core.log import get_logger

log = get_logger(__name__)

RETRYABLE_STATUS = frozenset({408, 409, 425, 429, 500, 502, 503, 504})
# Bad key, no credit, not allowed, no such model or no endpoint for the request:
# the next request would fail the same way.
STOP_STATUS = frozenset({401, 402, 403, 404})
# 403s about this one input rather than the account (OpenRouter error_type).
CONTENT_ERROR_TYPES = frozenset({"content_policy_violation", "refusal"})

# What a reply that states no cost is counted at, in US dollars: several times the list
# price of the default model on purpose, so LLM_MAX_COST_USD still ends the night.
ESTIMATE_PROMPT_USD = 0.50 / 1_000_000
ESTIMATE_COMPLETION_USD = 2.50 / 1_000_000
ESTIMATE_CALL_USD = 0.02  # a reply that states no tokens either

# A failure's reach. "stop": every request would fail. "outage": the provider is
# unavailable for now. "input": this request is the problem, others may work.
Scope = Literal["stop", "outage", "input"]


@dataclass(frozen=True)
class LLMResult:
    content: dict  # parsed JSON reply
    model: str
    prompt_tokens: int
    completion_tokens: int


@dataclass
class LLMUsage:
    """Running totals of what a client was billed for, thrown-away replies included."""

    calls: int = 0
    prompt_tokens: int = 0
    completion_tokens: int = 0  # reasoning tokens included
    reasoning_tokens: int = 0
    cost_usd: float | None = None  # None until a reply states its cost
    # Our own high estimate for the replies that stated no cost; never part of cost_usd.
    estimated_cost_usd: float = 0.0

    @property
    def spend_usd(self) -> float:
        """What the cost cap counts: the stated cost plus the estimate for the rest."""
        return round((self.cost_usd or 0.0) + self.estimated_cost_usd, 8)

    def add(self, usage: Any) -> None:
        """Count one reply, given its ``usage`` object (OpenRouter sends it with every reply)."""
        usage = usage if isinstance(usage, dict) else {}
        details = usage.get("completion_tokens_details")
        self.calls += 1
        self.prompt_tokens += int(usage.get("prompt_tokens") or 0)
        self.completion_tokens += int(usage.get("completion_tokens") or 0)
        if isinstance(details, dict):
            self.reasoning_tokens += int(details.get("reasoning_tokens") or 0)
        cost = usage.get("cost")
        if isinstance(cost, int | float) and not isinstance(cost, bool):
            self.cost_usd = round((self.cost_usd or 0.0) + cost, 8)
            return
        if not self.estimated_cost_usd:
            log.error(
                "llm.cost_missing",
                extra={"detail": "a reply states no usage.cost; the cost cap uses an estimate"},
            )
        estimate = (
            int(usage.get("prompt_tokens") or 0) * ESTIMATE_PROMPT_USD
            + int(usage.get("completion_tokens") or 0) * ESTIMATE_COMPLETION_USD
        )
        self.estimated_cost_usd = round(
            self.estimated_cost_usd + (estimate or ESTIMATE_CALL_USD), 8
        )

    def since(self, start: LLMUsage) -> LLMUsage:
        cost = self.cost_usd
        if cost is not None:
            cost = round(cost - (start.cost_usd or 0.0), 8)
        return LLMUsage(
            self.calls - start.calls,
            self.prompt_tokens - start.prompt_tokens,
            self.completion_tokens - start.completion_tokens,
            self.reasoning_tokens - start.reasoning_tokens,
            cost,
            round(self.estimated_cost_usd - start.estimated_cost_usd, 8),
        )


def stated_spend(usage: Any) -> float:
    """``spend_usd`` of a usage object as a run's stats stored it (0 for none)."""
    if not isinstance(usage, dict):
        return 0.0
    total = 0.0
    for key in ("cost_usd", "estimated_cost_usd"):
        try:
            total += max(float(usage.get(key) or 0.0), 0.0)
        except TypeError, ValueError:
            continue
    return total


@runtime_checkable
class LLMClient(Protocol):
    usage: LLMUsage

    def complete_json(
        self, *, system: str, user: str, schema: dict, schema_name: str
    ) -> LLMResult: ...


class LLMError(RuntimeError):
    """The model call failed for good (after retries, or a non-retryable error)."""

    def __init__(
        self,
        message: str,
        *,
        status: int | None = None,
        retryable: bool = False,
        scope: Scope | None = None,
        cut_off: bool = False,
        timed_out: bool = False,
    ):
        super().__init__(message)
        self.status = status
        self.retryable = retryable
        self.cut_off = cut_off  # the reply hit the output token limit
        self.timed_out = timed_out
        self.scope: Scope = scope or _scope_of(status, retryable)

    @property
    def answered(self) -> bool:
        """The model did reply (or refused this input), so the provider is working."""
        return self.scope == "input" and (self.status or 0) in (200, 403)


def _scope_of(status: int | None, retryable: bool) -> Scope:
    if status is None:
        return "outage" if retryable else "stop"
    if status in STOP_STATUS:
        return "stop"
    return "outage" if status in RETRYABLE_STATUS else "input"


class OpenRouterClient:
    """Implements LLMClient against Settings.openrouter_*.

    Retries transport errors, HTTP 408/409/425/429/5xx, error bodies with such a
    code, and replies that are not valid JSON objects, with exponential backoff
    and jitter (honouring ``Retry-After`` up to ``max_backoff``). A read timeout is
    retried once only: the provider may bill the abandoned reply.

    ``max_tokens`` covers reasoning and reply together. A reply cut off at that
    limit is asked for once more with ``cutoff_max_tokens``.
    """

    def __init__(
        self,
        settings: Settings,
        http: httpx.Client | None = None,
        *,
        max_attempts: int = 4,
        base_backoff: float = 1.0,
        max_backoff: float = 30.0,
        timeout: float = 300.0,
        temperature: float | None = None,
        max_tokens: int = 32_000,
        cutoff_max_tokens: int = 128_000,
        cutoff_timeout: float = 900.0,
        sleep: Callable[[float], None] = time.sleep,
    ) -> None:
        if not settings.openrouter_api_key:
            raise LLMError("OPENROUTER_API_KEY is empty")
        if max_attempts < 1:
            raise ValueError("max_attempts must be at least 1")
        self._settings = settings
        self._http = http or httpx.Client(timeout=timeout)
        self._owns_http = http is None
        self._max_attempts = max_attempts
        self._base_backoff = base_backoff
        self._max_backoff = max_backoff
        self._timeout = timeout
        self._temperature = temperature
        self._max_tokens = max_tokens
        self._cutoff_max_tokens = cutoff_max_tokens
        self._cutoff_timeout = cutoff_timeout
        self._sleep = sleep
        self.usage = LLMUsage()
        self._url = settings.openrouter_base_url.rstrip("/") + "/chat/completions"

    def close(self) -> None:
        if self._owns_http:
            self._http.close()

    def __enter__(self) -> OpenRouterClient:
        return self

    def __exit__(self, *exc: object) -> None:
        self.close()

    def build_request_body(self, *, system: str, user: str, schema: dict, schema_name: str) -> dict:
        body: dict[str, Any] = {
            "model": self._settings.openrouter_model,
            "messages": [
                {"role": "system", "content": system},
                {"role": "user", "content": user},
            ],
            "max_tokens": self._max_tokens,
            "response_format": {
                "type": "json_schema",
                "json_schema": {"name": schema_name, "strict": True, "schema": schema},
            },
            "provider": {"require_parameters": True},
        }
        if self._temperature is not None:
            body["temperature"] = self._temperature
        return body

    def complete_json(self, *, system: str, user: str, schema: dict, schema_name: str) -> LLMResult:
        body = self.build_request_body(
            system=system, user=user, schema=schema, schema_name=schema_name
        )
        try:
            return self._send(body, timeout=self._timeout, max_attempts=self._max_attempts)
        except LLMError as exc:
            if not exc.cut_off or self._cutoff_max_tokens <= self._max_tokens:
                raise
            cut_off = exc
        log.warning(
            "llm.cut_off",
            extra={"max_tokens": self._max_tokens, "retry_max_tokens": self._cutoff_max_tokens},
        )
        body["max_tokens"] = self._cutoff_max_tokens
        try:
            return self._send(body, timeout=self._cutoff_timeout, max_attempts=1)
        except LLMError as exc:
            if exc.status in (401, 402):
                raise
            # A model that does not allow the larger limit answers 400 or 404: that
            # says nothing about other documents, so report the cut-off.
            raise cut_off from exc

    def _send(self, body: dict, *, timeout: float, max_attempts: int) -> LLMResult:
        headers = {
            "Authorization": f"Bearer {self._settings.openrouter_api_key}",
            "Content-Type": "application/json",
            "User-Agent": self._settings.user_agent,
            "X-Title": "cardmaxxing-scraper",
        }
        last_error: LLMError | None = None
        for attempt in range(1, max_attempts + 1):
            retry_after: float | None = None
            try:
                response = self._http.post(self._url, json=body, headers=headers, timeout=timeout)
                retry_after = _retry_after_seconds(response)
                return self._parse(response)
            except httpx.ReadTimeout:
                last_error = LLMError(
                    f"no reply within {timeout:.0f} s",
                    retryable=attempt == 1,
                    scope="input",
                    timed_out=True,
                )
            except httpx.TransportError as exc:
                last_error = LLMError(f"transport error: {type(exc).__name__}", retryable=True)
            except LLMError as exc:
                last_error = exc
            if not last_error.retryable or attempt == max_attempts:
                break
            delay = self._backoff(attempt, retry_after)
            log.warning(
                "llm.retry",
                extra={
                    "attempt": attempt,
                    "status": last_error.status,
                    "delay_s": round(delay, 2),
                    "error": str(last_error),
                },
            )
            self._sleep(delay)
        assert last_error is not None
        raise last_error

    def _backoff(self, attempt: int, retry_after: float | None) -> float:
        if retry_after is not None:
            return min(retry_after, self._max_backoff)
        delay = self._base_backoff * (2 ** (attempt - 1))
        return min(delay + random.uniform(0, delay / 4), self._max_backoff)

    def _parse(self, response: httpx.Response) -> LLMResult:
        status = response.status_code
        try:
            data = response.json()
        except ValueError:
            data = None
        if status >= 400:
            message = _error_message(data) or response.reason_phrase
            raise LLMError(
                f"OpenRouter HTTP {status}: {message}",
                status=status,
                retryable=status in RETRYABLE_STATUS,
                scope="input" if _is_content_refusal(status, data) else None,
                cut_off=_error_type(data) == "max_tokens_exceeded",
            )
        if not isinstance(data, dict):
            raise LLMError("OpenRouter returned a non-JSON body", status=status, retryable=True)
        if not data.get("error") or data.get("usage"):
            self.usage.add(data.get("usage"))
        if data.get("error"):
            code = data["error"].get("code") if isinstance(data["error"], dict) else None
            retryable = isinstance(code, int) and code in RETRYABLE_STATUS
            raise LLMError(
                f"OpenRouter error: {_error_message(data)}",
                status=code if isinstance(code, int) else status,
                retryable=retryable,
                scope="input" if _is_content_refusal(code, data) else None,
                cut_off=_error_type(data) == "max_tokens_exceeded",
            )
        try:
            choice = data["choices"][0]
            content = choice["message"].get("content")
        except (KeyError, IndexError, TypeError, AttributeError) as exc:
            raise LLMError(
                "OpenRouter reply has no choices[0].message", status=status, retryable=True
            ) from exc
        if choice.get("finish_reason") == "length":
            raise LLMError(
                "model reply was cut off (finish_reason=length)", status=status, cut_off=True
            )
        if choice.get("finish_reason") == "content_filter":
            raise LLMError("model refused the input (content_filter)", status=status)
        if isinstance(content, list):  # some providers return content parts
            content = "".join(p.get("text", "") for p in content if isinstance(p, dict))
        if not isinstance(content, str):
            raise LLMError("model reply content is not text", status=status, retryable=True)
        try:
            parsed = json.loads(_strip_fences(content))
        except json.JSONDecodeError as exc:
            raise LLMError("model reply is not valid JSON", status=status, retryable=True) from exc
        if not isinstance(parsed, dict):
            raise LLMError("model reply is not a JSON object", status=status, retryable=True)
        usage = data.get("usage") or {}
        return LLMResult(
            content=parsed,
            model=str(data.get("model") or self._settings.openrouter_model),
            prompt_tokens=int(usage.get("prompt_tokens") or 0),
            completion_tokens=int(usage.get("completion_tokens") or 0),
        )


def _strip_fences(text: str) -> str:
    """Tolerate a reply wrapped in a ```json fence despite structured output."""
    s = text.strip()
    if s.startswith("```"):
        s = s.split("\n", 1)[1] if "\n" in s else ""
        if s.rstrip().endswith("```"):
            s = s.rstrip()[:-3]
    return s.strip()


def _error_metadata(data: Any) -> dict:
    error = data.get("error") if isinstance(data, dict) else None
    metadata = error.get("metadata") if isinstance(error, dict) else None
    return metadata if isinstance(metadata, dict) else {}


def _error_type(data: Any) -> Any:
    return _error_metadata(data).get("error_type")


def _is_content_refusal(status: Any, data: Any) -> bool:
    """A 403 about the text sent (moderation, refusal), not about the key or budget."""
    return status == 403 and (
        _error_type(data) in CONTENT_ERROR_TYPES or "flagged_input" in _error_metadata(data)
    )


def _error_message(data: Any) -> str | None:
    if isinstance(data, dict):
        err = data.get("error")
        if isinstance(err, dict):
            return str(err.get("message") or err.get("code") or "")
        if isinstance(err, str):
            return err
    return None


def _retry_after_seconds(response: httpx.Response) -> float | None:
    value = response.headers.get("retry-after")
    if value is None:
        return None
    try:
        return max(0.0, float(value))
    except ValueError:
        return None
