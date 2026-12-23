import pytest

from scraper.core.config import ConfigError, Settings, load_settings

BASE = {"DATABASE_URL": "postgres://u:p@localhost:5432/db", "OPENROUTER_API_KEY": "sk-test"}


def test_defaults():
    s = load_settings(BASE)
    assert s == Settings(database_url=BASE["DATABASE_URL"], openrouter_api_key="sk-test")
    assert s.openrouter_model == "openai/gpt-6-luna"
    assert s.openrouter_base_url == "https://openrouter.ai/api/v1"
    assert s.user_agent == "cardcatalog-scraper/1.0"
    assert s.log_level == "info"
    assert s.snapshot_signing_key is None and s.snapshot_key_id is None


def test_overrides_and_trailing_slash():
    s = load_settings(
        {
            **BASE,
            "OPENROUTER_BASE_URL": "http://127.0.0.1:9999/v1/",
            "OPENROUTER_MODEL": "openai/other",
            "SNAPSHOT_SIGNING_KEY": "abc=",
            "SNAPSHOT_KEY_ID": "prod-2027-01",
            "SCRAPER_USER_AGENT": "agent/2",
            "LOG_LEVEL": "DEBUG",
        }
    )
    assert s.openrouter_base_url == "http://127.0.0.1:9999/v1"
    assert s.openrouter_model == "openai/other"
    assert s.snapshot_key_id == "prod-2027-01"
    assert s.user_agent == "agent/2"
    assert s.log_level == "debug"


@pytest.mark.parametrize(
    "env, message",
    [
        ({"OPENROUTER_API_KEY": "x"}, "DATABASE_URL"),
        ({"DATABASE_URL": "postgres://x"}, "OPENROUTER_API_KEY"),
        ({**BASE, "LOG_LEVEL": "loud"}, "LOG_LEVEL"),
        ({**BASE, "SNAPSHOT_KEY_ID": "bad id!"}, "SNAPSHOT_KEY_ID"),
        ({**BASE, "OPENROUTER_BASE_URL": "ftp://x"}, "OPENROUTER_BASE_URL"),
        ({**BASE, "DATABASE_URL": "   "}, "DATABASE_URL"),
    ],
)
def test_errors(env, message):
    with pytest.raises(ConfigError, match=message):
        load_settings(env)


def test_llm_key_optional_when_not_required():
    s = load_settings({"DATABASE_URL": "postgres://x"}, require_llm=False)
    assert s.openrouter_api_key == ""


def test_repr_hides_secrets():
    s = load_settings({**BASE, "SNAPSHOT_SIGNING_KEY": "c2VjcmV0"})
    text = repr(s) + str(s)
    assert "sk-test" not in text and "c2VjcmV0" not in text and "u:p@" not in text
