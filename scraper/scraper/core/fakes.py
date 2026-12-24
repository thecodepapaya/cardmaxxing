"""Test doubles shared by every stage's tests. Never used in production code paths."""

from __future__ import annotations

import copy
from collections.abc import Callable
from dataclasses import dataclass, field
from typing import Any

from scraper.core.llm import LLMError, LLMResult, LLMUsage


@dataclass(frozen=True)
class LLMCall:
    system: str
    user: str
    schema: dict
    schema_name: str


Responder = Callable[[LLMCall], dict | LLMResult | Exception]


@dataclass
class FakeLLMClient:
    """An LLMClient that returns scripted replies and records every call.

    ``replies`` is consumed in order; each item is a dict (the parsed JSON
    reply), a full LLMResult, or an exception to raise. Alternatively pass
    ``responder``, a function of the call. Running out of replies raises
    LLMError so a test notices an unexpected extra call.
    """

    replies: list[dict | LLMResult | Exception] = field(default_factory=list)
    responder: Responder | None = None
    model: str = "fake/model"
    calls: list[LLMCall] = field(default_factory=list)
    usage: LLMUsage = field(default_factory=LLMUsage)
    cost: float | None = 0.0  # what each reply states it cost; None states nothing

    def complete_json(self, *, system: str, user: str, schema: dict, schema_name: str) -> LLMResult:
        call = LLMCall(system=system, user=user, schema=schema, schema_name=schema_name)
        self.calls.append(call)
        if self.responder is not None:
            reply: Any = self.responder(call)
        elif self.replies:
            reply = self.replies.pop(0)
        else:
            raise LLMError("FakeLLMClient has no reply left for this call")
        if isinstance(reply, Exception):
            raise reply
        if isinstance(reply, LLMResult):
            self.usage.add(
                {
                    "prompt_tokens": reply.prompt_tokens,
                    "completion_tokens": reply.completion_tokens,
                    "cost": self.cost,
                }
            )
            return reply
        if not isinstance(reply, dict):
            raise TypeError("FakeLLMClient replies must be dict, LLMResult or Exception")
        self.usage.add({"cost": self.cost})
        return LLMResult(
            content=copy.deepcopy(reply), model=self.model, prompt_tokens=0, completion_tokens=0
        )
