import pytest

from scraper.core.config import ConfigError, Settings, load_settings

BASE = {"DATABASE_URL": "postgres://u:p@localhost:5432/db", "OPENROUTER_API_KEY": "sk-test"}


def test_defaults():
    s = load_settings(BASE)
    assert s == Settings(database_url=BASE["DATABASE_URL"], openrouter_api_key="sk-test")
    assert s.openrouter_model == "openai/gpt-6-luna"
    assert s.openrouter_base_url == "https://openrouter.ai/api/v1"
    assert s.user_agent == "cardmaxxing-scraper/1.0"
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


def test_file_variables(tmp_path):
    (tmp_path / "key").write_text("sk-from-file\n")
    (tmp_path / "seed").write_text("c2VlZA==\n")
    (tmp_path / "pw").write_text("p@ss/word\n")
    s = load_settings(
        {
            "DATABASE_URL": "postgres://app@db:5432/catalog?sslmode=disable",
            "DATABASE_PASSWORD_FILE": str(tmp_path / "pw"),
            "OPENROUTER_API_KEY_FILE": str(tmp_path / "key"),
            "SNAPSHOT_SIGNING_KEY_FILE": str(tmp_path / "seed"),
        }
    )
    assert s.openrouter_api_key == "sk-from-file"
    assert s.snapshot_signing_key == "c2VlZA=="
    assert s.database_url == "postgres://app:p%40ss%2Fword@db:5432/catalog?sslmode=disable"


def test_database_password_plain_env_replaces_url_password():
    s = load_settings({**BASE, "DATABASE_PASSWORD": "new"})
    assert s.database_url == "postgres://u:new@localhost:5432/db"


@pytest.mark.parametrize(
    "extra, message",
    [
        ({"OPENROUTER_API_KEY_FILE": "/nonexistent/key"}, "OPENROUTER_API_KEY_FILE"),
        ({"DATABASE_PASSWORD_FILE": "/nonexistent/pw"}, "DATABASE_PASSWORD_FILE"),
    ],
)
def test_file_variable_errors(extra, message):
    env = {"DATABASE_URL": "postgres://u@h/db", **extra}
    if "OPENROUTER_API_KEY_FILE" not in extra:
        env["OPENROUTER_API_KEY"] = "sk"
    with pytest.raises(ConfigError, match=message):
        load_settings(env)


def test_file_variable_conflicts_and_empty(tmp_path):
    (tmp_path / "k").write_text("x")
    (tmp_path / "e").write_text("\n")
    with pytest.raises(ConfigError, match="only one of OPENROUTER_API_KEY"):
        load_settings({**BASE, "OPENROUTER_API_KEY_FILE": str(tmp_path / "k")})
    with pytest.raises(ConfigError, match="empty"):
        load_settings(
            {"DATABASE_URL": "postgres://x", "OPENROUTER_API_KEY_FILE": str(tmp_path / "e")}
        )
    with pytest.raises(ConfigError, match="DATABASE_PASSWORD"):
        load_settings({**BASE, "DATABASE_URL": "not a url", "DATABASE_PASSWORD": "p"})
