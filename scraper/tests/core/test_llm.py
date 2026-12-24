import json
from dataclasses import asdict, replace

import httpx
import pytest

from scraper.core.config import Settings
from scraper.core.fakes import FakeLLMClient
from scraper.core.llm import (
    ESTIMATE_CALL_USD,
    ESTIMATE_COMPLETION_USD,
    ESTIMATE_PROMPT_USD,
    LLMClient,
    LLMError,
    LLMResult,
    LLMUsage,
    OpenRouterClient,
    stated_spend,
)

SETTINGS = Settings(
    database_url="unused",
    openrouter_api_key="sk-fake",
    openrouter_base_url="http://openrouter.test/api/v1",
)
SCHEMA = {
    "type": "object",
    "properties": {"facts": {"type": "array", "items": {"type": "string"}}},
    "required": ["facts"],
    "additionalProperties": False,
}


def ok_body(content, **extra):
    return {
        "id": "gen-1",
        "model": "openai/gpt-6-luna",
        "choices": [
            {
                "index": 0,
                "finish_reason": "stop",
                "message": {"role": "assistant", "content": content},
            }
        ],
        "usage": {"prompt_tokens": 11, "completion_tokens": 7, "total_tokens": 18},
        **extra,
    }


def make_client(handler, **kwargs):
    sleeps: list[float] = []
    http = httpx.Client(transport=httpx.MockTransport(handler))
    client = OpenRouterClient(SETTINGS, http, sleep=sleeps.append, **kwargs)
    return client, sleeps


def call(client):
    return client.complete_json(system="sys", user="usr", schema=SCHEMA, schema_name="facts")


def test_request_shape_and_parse():
    seen = []

    def handler(request: httpx.Request):
        seen.append(request)
        return httpx.Response(200, json=ok_body(json.dumps({"facts": ["a"]})))

    client, sleeps = make_client(handler)
    result = call(client)
    assert result == LLMResult(
        content={"facts": ["a"]}, model="openai/gpt-6-luna", prompt_tokens=11, completion_tokens=7
    )
    assert sleeps == []
    req = seen[0]
    assert str(req.url) == "http://openrouter.test/api/v1/chat/completions"
    assert req.headers["authorization"] == "Bearer sk-fake"
    assert req.headers["user-agent"] == "cardmaxxing-scraper/1.0"
    body = json.loads(req.content)
    assert body["model"] == "openai/gpt-6-luna"
    assert body["messages"] == [
        {"role": "system", "content": "sys"},
        {"role": "user", "content": "usr"},
    ]
    assert body["response_format"] == {
        "type": "json_schema",
        "json_schema": {"name": "facts", "strict": True, "schema": SCHEMA},
    }
    assert body["provider"] == {"require_parameters": True}
    # The model's endpoints support no temperature; with require_parameters one
    # unsupported parameter makes OpenRouter answer 404.
    assert set(body) == {"model", "messages", "max_tokens", "response_format", "provider"}
    assert body["max_tokens"] == 32_000


def test_temperature_sent_only_when_set():
    client, _ = make_client(lambda r: httpx.Response(200, json=ok_body("{}")), temperature=0.0)
    body = client.build_request_body(system="s", user="u", schema=SCHEMA, schema_name="n")
    assert body["temperature"] == 0.0


def test_model_from_settings():
    seen = []

    def handler(request):
        seen.append(json.loads(request.content))
        return httpx.Response(200, json=ok_body('{"facts": []}'))

    s = Settings(
        database_url="x",
        openrouter_api_key="k",
        openrouter_model="openai/custom",
        openrouter_base_url="http://h.test/v1",
    )
    OpenRouterClient(s, httpx.Client(transport=httpx.MockTransport(handler))).complete_json(
        system="s", user="u", schema=SCHEMA, schema_name="n"
    )
    assert seen[0]["model"] == "openai/custom"


def test_retries_then_succeeds():
    responses = iter(
        [
            httpx.Response(
                429,
                json={"error": {"code": 429, "message": "rate limited"}},
                headers={"Retry-After": "2"},
            ),
            httpx.Response(502, text="bad gateway"),
            httpx.Response(200, json=ok_body("not json")),
            httpx.Response(200, json=ok_body('```json\n{"facts": ["x"]}\n```')),
        ]
    )
    client, sleeps = make_client(lambda r: next(responses), max_attempts=4, base_backoff=0.5)
    assert call(client).content == {"facts": ["x"]}
    assert len(sleeps) == 3
    assert sleeps[0] == 2.0  # Retry-After honoured


def test_transport_error_retried():
    attempts = {"n": 0}

    def handler(request):
        attempts["n"] += 1
        if attempts["n"] == 1:
            raise httpx.ConnectError("refused", request=request)
        return httpx.Response(200, json=ok_body('{"facts": []}'))

    client, sleeps = make_client(handler)
    assert call(client).content == {"facts": []}
    assert attempts["n"] == 2 and len(sleeps) == 1


def test_gives_up_after_max_attempts():
    client, sleeps = make_client(lambda r: httpx.Response(503, text="down"), max_attempts=3)
    with pytest.raises(LLMError) as info:
        call(client)
    assert info.value.status == 503
    assert len(sleeps) == 2


@pytest.mark.parametrize(
    "response",
    [
        httpx.Response(401, json={"error": {"code": 401, "message": "bad key"}}),
        httpx.Response(400, json={"error": {"code": 400, "message": "schema invalid"}}),
        httpx.Response(
            200,
            json={
                **ok_body("{}"),
                "choices": [{"finish_reason": "content_filter", "message": {"content": None}}],
            },
        ),
    ],
)
def test_non_retryable(response):
    client, sleeps = make_client(lambda r: response)
    with pytest.raises(LLMError):
        call(client)
    assert sleeps == []


def cut_off_reply(content='{"fa'):
    choice = {"finish_reason": "length", "message": {"content": content}}
    return httpx.Response(200, json={**ok_body("{}"), "choices": [choice]})


@pytest.mark.parametrize("content", ['{"fa', None])
def test_cut_off_reply_retried_once_with_larger_limit(content):
    limits = []

    def handler(request):
        limits.append(json.loads(request.content)["max_tokens"])
        if len(limits) == 1:
            return cut_off_reply(content)
        return httpx.Response(200, json=ok_body('{"facts": ["long"]}'))

    client, sleeps = make_client(handler)
    assert call(client).content == {"facts": ["long"]}
    assert limits == [32_000, 128_000] and sleeps == []


@pytest.mark.parametrize(
    "second",
    [
        cut_off_reply(),
        httpx.Response(404, json={"error": {"code": 404, "message": "No endpoints found"}}),
        httpx.Response(400, json={"error": {"code": 400, "message": "max_tokens too large"}}),
        httpx.Response(503, text="down"),
    ],
)
def test_cut_off_twice_is_a_failure_of_this_input(second):
    responses = iter([cut_off_reply(), second])
    client, sleeps = make_client(lambda r: next(responses))
    with pytest.raises(LLMError, match="cut off") as info:
        call(client)
    assert info.value.cut_off and info.value.scope == "input" and info.value.answered
    assert sleeps == []


def test_no_credit_on_the_cut_off_retry_stops():
    responses = iter([cut_off_reply(), httpx.Response(402, json={"error": {"code": 402}})])
    client, _ = make_client(lambda r: next(responses))
    with pytest.raises(LLMError) as info:
        call(client)
    assert info.value.scope == "stop"


def error_reply(code, **metadata):
    return httpx.Response(
        code, json={"error": {"code": code, "message": "m", "metadata": metadata}}
    )


@pytest.mark.parametrize(
    ("response", "scope", "answered"),
    [
        (error_reply(401), "stop", False),
        (error_reply(402), "stop", False),
        (error_reply(403), "stop", False),
        (error_reply(404), "stop", False),
        (error_reply(403, flagged_input="text"), "input", True),
        (error_reply(403, error_type="content_policy_violation"), "input", True),
        (error_reply(400), "input", False),
        (error_reply(429), "outage", False),
        (error_reply(503), "outage", False),
        (httpx.Response(200, json=ok_body("not json")), "input", True),
        (httpx.Response(200, json={"error": {"code": 502, "message": "m"}}), "outage", False),
    ],
)
def test_failure_scope(response, scope, answered):
    client, _ = make_client(lambda r: response, max_attempts=1)
    with pytest.raises(LLMError) as info:
        call(client)
    assert (info.value.scope, info.value.answered) == (scope, answered)


def test_read_timeout_retried_once():
    attempts = []

    def handler(request):
        attempts.append(1)
        raise httpx.ReadTimeout("slow", request=request)

    client, sleeps = make_client(handler)
    with pytest.raises(LLMError) as info:
        call(client)
    assert len(attempts) == 2 and len(sleeps) == 1
    assert info.value.timed_out and info.value.scope == "input" and not info.value.answered


def test_error_in_200_body():
    body = {"error": {"code": 502, "message": "provider failed"}}
    responses = iter(
        [httpx.Response(200, json=body), httpx.Response(200, json=ok_body('{"facts": []}'))]
    )
    client, sleeps = make_client(lambda r: next(responses))
    assert call(client).content == {"facts": []}
    assert len(sleeps) == 1


def test_non_object_reply_rejected():
    client, _ = make_client(lambda r: httpx.Response(200, json=ok_body("[1, 2]")), max_attempts=1)
    with pytest.raises(LLMError, match="not a JSON object"):
        call(client)


def test_content_parts_joined():
    parts = [{"type": "text", "text": '{"facts":'}, {"type": "text", "text": ' ["p"]}'}]
    client, _ = make_client(lambda r: httpx.Response(200, json=ok_body(parts)))
    assert call(client).content == {"facts": ["p"]}


def test_empty_key_refused():
    with pytest.raises(LLMError):
        OpenRouterClient(Settings(database_url="x", openrouter_api_key=""))


def test_fake_client():
    fake = FakeLLMClient(replies=[{"facts": ["one"]}, LLMError("boom")])
    assert isinstance(fake, LLMClient)
    assert call(fake).content == {"facts": ["one"]}
    with pytest.raises(LLMError, match="boom"):
        call(fake)
    with pytest.raises(LLMError, match="no reply left"):
        call(fake)
    assert [c.schema_name for c in fake.calls] == ["facts"] * 3
    assert fake.calls[0].user == "usr"


def test_fake_responder():
    fake = FakeLLMClient(responder=lambda c: {"echo": c.user})
    assert call(fake).content == {"echo": "usr"}


def test_openrouter_client_satisfies_protocol():
    client, _ = make_client(lambda r: httpx.Response(200, json=ok_body("{}")))
    assert isinstance(client, LLMClient)


def test_usage_adds_up_over_replies_including_discarded_ones():
    usage = {
        "prompt_tokens": 100,
        "completion_tokens": 40,
        "completion_tokens_details": {"reasoning_tokens": 30},
        "cost": 0.0125,
    }
    replies = [
        httpx.Response(200, json=ok_body("not json", usage=usage)),  # billed, then retried
        httpx.Response(503, json={"error": {"message": "busy", "code": 503}}),  # not billed
        httpx.Response(200, json=ok_body("{}", usage=usage)),
    ]
    client, _ = make_client(lambda request: replies.pop(0))
    before = replace(client.usage)
    call(client)
    assert client.usage.since(before) == LLMUsage(2, 200, 80, 60, 0.025)


def test_usage_without_a_cost_is_estimated_and_logged_once(caplog):
    """A reply that states no cost must not leave the cost cap blind."""
    client, _ = make_client(lambda request: httpx.Response(200, json=ok_body("{}")))
    call(client)
    estimate = 11 * ESTIMATE_PROMPT_USD + 7 * ESTIMATE_COMPLETION_USD
    assert client.usage.cost_usd is None  # never reported as a stated cost
    assert client.usage.spend_usd == pytest.approx(estimate) and estimate > 0
    call(client)
    assert client.usage.spend_usd == pytest.approx(2 * estimate)
    assert [r.msg for r in caplog.records].count("llm.cost_missing") == 1


def test_spend_adds_stated_costs_and_estimates():
    usage = LLMUsage()
    usage.add({"cost": 0.25, "prompt_tokens": 9})
    start = replace(usage)
    usage.add(None)  # neither tokens nor a cost
    usage.add({"cost": 0.0})  # a stated zero is a cost
    assert usage.cost_usd == 0.25 and usage.spend_usd == pytest.approx(0.25 + ESTIMATE_CALL_USD)
    assert usage.since(start).spend_usd == pytest.approx(ESTIMATE_CALL_USD)
    assert stated_spend(asdict(usage)) == pytest.approx(usage.spend_usd)
    assert stated_spend(None) == 0.0 and stated_spend({"cost_usd": None}) == 0.0
