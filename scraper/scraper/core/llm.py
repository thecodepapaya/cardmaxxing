"""LLM access through OpenRouter's OpenAI-compatible chat completions API.

Every call asks for JSON-schema structured output (``response_format`` of type
``json_schema`` with ``strict: true``) and sets ``provider.require_parameters``
so OpenRouter only routes to endpoints that honour the schema.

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
from typing import Any, Protocol, runtime_checkable

import httpx

from scraper.core.config import Settings
from scraper.core.log import get_logger

log = get_logger(__name__)

RETRYABLE_STATUS = frozenset({408, 409, 425, 429, 500, 502, 503, 504})


@dataclass(frozen=True)
class LLMResult:
    content: dict  # parsed JSON reply
    model: str
    prompt_tokens: int
    completion_tokens: int


@runtime_checkable
class LLMClient(Protocol):
    def complete_json(
        self, *, system: str, user: str, schema: dict, schema_name: str
    ) -> LLMResult: ...


class LLMError(RuntimeError):
    """The model call failed for good (after retries, or a non-retryable error)."""

    def __init__(self, message: str, *, status: int | None = None, retryable: bool = False):
        super().__init__(message)
        self.status = status
        self.retryable = retryable


class OpenRouterClient:
    """Implements LLMClient against Settings.openrouter_*.

    Retries transport errors, HTTP 408/409/425/429/5xx, error bodies with such a
    code, and replies that are not valid JSON objects, with exponential backoff
    and jitter (honouring ``Retry-After`` up to ``max_backoff``).
    """

    def __init__(
        self,
        settings: Settings,
        http: httpx.Client | None = None,
        *,
        max_attempts: int = 4,
        base_backoff: float = 1.0,
        max_backoff: float = 30.0,
        timeout: float = 120.0,
        temperature: float = 0.0,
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
        self._sleep = sleep
        self._url = settings.openrouter_base_url.rstrip("/") + "/chat/completions"

    def close(self) -> None:
        if self._owns_http:
            self._http.close()

    def __enter__(self) -> OpenRouterClient:
        return self

    def __exit__(self, *exc: object) -> None:
        self.close()

    def build_request_body(self, *, system: str, user: str, schema: dict, schema_name: str) -> dict:
        return {
            "model": self._settings.openrouter_model,
            "messages": [
                {"role": "system", "content": system},
                {"role": "user", "content": user},
            ],
            "temperature": self._temperature,
            "response_format": {
                "type": "json_schema",
                "json_schema": {"name": schema_name, "strict": True, "schema": schema},
            },
            "provider": {"require_parameters": True},
        }

    def complete_json(self, *, system: str, user: str, schema: dict, schema_name: str) -> LLMResult:
        body = self.build_request_body(
            system=system, user=user, schema=schema, schema_name=schema_name
        )
        headers = {
            "Authorization": f"Bearer {self._settings.openrouter_api_key}",
            "Content-Type": "application/json",
            "User-Agent": self._settings.user_agent,
            "X-Title": "cardmaxxing-scraper",
        }
        last_error: LLMError | None = None
        for attempt in range(1, self._max_attempts + 1):
            retry_after: float | None = None
            try:
                response = self._http.post(
                    self._url, json=body, headers=headers, timeout=self._timeout
                )
                retry_after = _retry_after_seconds(response)
                return self._parse(response)
            except httpx.TransportError as exc:
                last_error = LLMError(f"transport error: {type(exc).__name__}", retryable=True)
            except LLMError as exc:
                last_error = exc
            if not last_error.retryable or attempt == self._max_attempts:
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
            )
        if not isinstance(data, dict):
            raise LLMError("OpenRouter returned a non-JSON body", status=status, retryable=True)
        if data.get("error"):
            code = data["error"].get("code") if isinstance(data["error"], dict) else None
            retryable = isinstance(code, int) and code in RETRYABLE_STATUS
            raise LLMError(
                f"OpenRouter error: {_error_message(data)}",
                status=code if isinstance(code, int) else status,
                retryable=retryable,
            )
        try:
            choice = data["choices"][0]
            content = choice["message"]["content"]
        except (KeyError, IndexError, TypeError) as exc:
            raise LLMError(
                "OpenRouter reply has no choices[0].message.content", status=status, retryable=True
            ) from exc
        if choice.get("finish_reason") == "length":
            raise LLMError(
                "model reply was cut off (finish_reason=length)", status=status, retryable=False
            )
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
