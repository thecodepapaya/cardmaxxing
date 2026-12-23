import json

import httpx
import pytest

from scraper.core.config import Settings
from scraper.core.fakes import FakeLLMClient
from scraper.core.llm import LLMClient, LLMError, LLMResult, OpenRouterClient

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
                **ok_body('{"facts": []}'),
                "choices": [{"finish_reason": "length", "message": {"content": '{"fa'}}],
            },
        ),
    ],
)
def test_non_retryable(response):
    client, sleeps = make_client(lambda r: response)
    with pytest.raises(LLMError):
        call(client)
    assert sleeps == []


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
