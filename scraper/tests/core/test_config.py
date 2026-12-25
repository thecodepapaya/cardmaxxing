from pathlib import Path

import pytest

from scraper.core.config import ConfigError, Settings, load_settings
from tests.conftest import REPO_ROOT

BASE = {"DATABASE_URL": "postgres://u:p@localhost:5432/db", "OPENROUTER_API_KEY": "sk-test"}


def test_defaults():
    s = load_settings(BASE)
    assert s == Settings(database_url=BASE["DATABASE_URL"], openrouter_api_key="sk-test")
    assert s.openrouter_model == "openai/gpt-6-luna"
    assert s.openrouter_base_url == "https://openrouter.ai/api/v1"
    assert s.user_agent == "cardmaxxing-scraper/1.0"
    assert s.log_level == "info"
    assert s.pack_dir == REPO_ROOT / "data" / "pack"
    assert s.snapshot_signing_key is None and s.snapshot_key_id is None


def test_overrides_and_trailing_slash():
    s = load_settings(
        {
            **BASE,
            "OPENROUTER_BASE_URL": "http://127.0.0.1:9999/v1/",
            "OPENROUTER_MODEL": "openai/other",
            "SNAPSHOT_SIGNING_KEY": "abc=",
            "SNAPSHOT_KEY_ID": "prod-2027-01",
            "PACK_DIR": "/srv/pack",
            "SCRAPER_USER_AGENT": "agent/2",
            "LOG_LEVEL": "DEBUG",
        }
    )
    assert s.openrouter_base_url == "http://127.0.0.1:9999/v1"
    assert s.openrouter_model == "openai/other"
    assert s.snapshot_key_id == "prod-2027-01"
    assert s.pack_dir == Path("/srv/pack")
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


def test_fx_rates_url():
    assert load_settings(BASE).fx_rates_url.startswith("https://www.ecb.europa.eu/")
    assert load_settings({**BASE, "FX_RATES_URL": "http://docs:8000/x.xml"}).fx_rates_url == (
        "http://docs:8000/x.xml"
    )
    with pytest.raises(ConfigError, match="FX_RATES_URL"):
        load_settings({**BASE, "FX_RATES_URL": "ftp://x"})


def test_budget_defaults_and_overrides():
    s = load_settings(BASE)
    assert (s.fetch_max_requests, s.fetch_max_per_host, s.fetch_host_delay_s) == (800, 60, 5.0)
    assert (s.discover_max_calls, s.discover_max_sources_per_product) == (30, 6)
    assert (s.sitemap_max_requests, s.sitemap_max_pages_per_issuer, s.sitemap_max_pages) == (
        80,
        8,
        80,
    )
    assert (s.extract_max_calls, s.llm_max_cost_usd) == (150, 2.0)
    assert (s.fetch_max_store_mb, s.database_max_mb, s.run_time_limit_s) == (100, 800, 10800)
    assert s.fetch_obey_robots is False and Settings.fetch_obey_robots is False  # D100
    s = load_settings(
        {
            **BASE,
            "FETCH_MAX_REQUESTS": "40",
            "FETCH_MAX_PER_HOST": " 3 ",
            "FETCH_HOST_DELAY_S": "0.5",
            "DISCOVER_MAX_CALLS": "0",
            "SITEMAP_MAX_REQUESTS": "0",
            "SITEMAP_MAX_PAGES_PER_ISSUER": "2",
            "SITEMAP_MAX_PAGES": "9",
            "DISCOVER_MAX_SOURCES_PER_PRODUCT": "4",
            "EXTRACT_MAX_CALLS": "9",
            "LLM_MAX_COST_USD": "0.25",
            "FETCH_MAX_STORE_MB": "7",
            "DATABASE_MAX_MB": "2000",
            "RUN_TIME_LIMIT_S": "0",
            "FETCH_OBEY_ROBOTS": " True ",
        }
    )
    assert s.fetch_obey_robots is True and "fetch_obey_robots=True" in repr(s)
    for off in ("false", "0", "no", "OFF", " "):
        assert load_settings({**BASE, "FETCH_OBEY_ROBOTS": off}).fetch_obey_robots is False
    assert (s.fetch_max_requests, s.fetch_max_per_host, s.fetch_host_delay_s) == (40, 3, 0.5)
    assert (s.discover_max_calls, s.discover_max_sources_per_product) == (0, 4)
    assert (s.sitemap_max_requests, s.sitemap_max_pages_per_issuer, s.sitemap_max_pages) == (
        0,
        2,
        9,
    )
    assert (s.extract_max_calls, s.llm_max_cost_usd) == (9, 0.25)
    assert (s.fetch_max_store_mb, s.database_max_mb, s.run_time_limit_s) == (7, 2000, 0)
    assert "llm_max_cost_usd=0.25" in repr(s) and "sk-test" not in repr(s)


@pytest.mark.parametrize(
    "name, value",
    [
        ("FETCH_MAX_REQUESTS", "-1"),
        ("FETCH_MAX_PER_HOST", "1.5"),
        ("DISCOVER_MAX_CALLS", "many"),
        ("SITEMAP_MAX_REQUESTS", "-1"),
        ("EXTRACT_MAX_CALLS", "1e3"),
        ("FETCH_HOST_DELAY_S", "-2"),
        ("LLM_MAX_COST_USD", "nan"),
        ("FETCH_MAX_STORE_MB", "-5"),
        ("DATABASE_MAX_MB", "1GB"),
        ("RUN_TIME_LIMIT_S", "3h"),
        ("LLM_MAX_COST_USD", "inf"),
        ("LLM_MAX_COST_USD", "$2"),
        ("FETCH_OBEY_ROBOTS", "sometimes"),
    ],
)
def test_bad_budget_is_a_config_error_naming_the_variable(name, value):
    with pytest.raises(ConfigError, match=name):
        load_settings({**BASE, name: value})


def test_scrapingbee_key_is_optional_and_never_shown(tmp_path):
    key = tmp_path / "bee"
    env = {**BASE, "SCRAPINGBEE_API_KEY_FILE": str(key)}
    key.write_text("")  # what Compose mounts when there is no key (/dev/null)
    assert load_settings(env).scrapingbee_api_key == ""
    key.write_text("bee-secret-1\n")
    s = load_settings(env)
    assert s.scrapingbee_api_key == "bee-secret-1" and "bee-secret-1" not in repr(s)
    assert s.scrapingbee_max_credits == 0  # no cap
    assert s.scrapingbee_base_url == "https://app.scrapingbee.com/api/v1"
    assert s.scrapingbee_premium and s.scrapingbee_weekday is None  # every night
    assert not load_settings({**BASE, "SCRAPINGBEE_PREMIUM": "false"}).scrapingbee_premium
    days = {"mon": 0, "Sunday": 6, "sun": 6, " ": None}
    for text, day in days.items():
        assert load_settings({**BASE, "SCRAPINGBEE_WEEKDAY": text}).scrapingbee_weekday == day
    for text in ("0", "someday"):  # a number is Monday to some and Sunday to others
        with pytest.raises(ConfigError, match="SCRAPINGBEE_WEEKDAY"):
            load_settings({**BASE, "SCRAPINGBEE_WEEKDAY": text})
    key.write_text("two\nlines")
    with pytest.raises(ConfigError, match="SCRAPINGBEE_API_KEY") as e:
        load_settings(env)
    assert "lines" not in str(e.value)
    with pytest.raises(ConfigError, match="SCRAPINGBEE_BASE_URL"):
        load_settings({**BASE, "SCRAPINGBEE_BASE_URL": "app.scrapingbee.com"})


def test_header_list_settings():
    s = load_settings(BASE)
    assert s.header_list_refresh is False  # only a deployment turns it on
    assert (s.header_list_url, s.header_list_tolerance_pct) == (
        "https://www.ucc-bsnl.co.in/header_link_doc/",
        10,
    )
    env = {**BASE, "HEADER_LIST_REFRESH": "true", "HEADER_LIST_TOLERANCE_PCT": "3"}
    assert load_settings(env).header_list_refresh is True
    assert load_settings(env).header_list_tolerance_pct == 3
    with pytest.raises(ConfigError, match="HEADER_LIST_URL"):
        load_settings({**BASE, "HEADER_LIST_URL": "www.ucc-bsnl.co.in"})
