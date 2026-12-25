"""Settings from the environment (docs/specs/server-interfaces.md section 2)."""

from __future__ import annotations

import os
import re
from collections.abc import Mapping
from dataclasses import dataclass
from pathlib import Path
from urllib.parse import quote, urlsplit, urlunsplit

DEFAULT_OPENROUTER_BASE_URL = "https://openrouter.ai/api/v1"
DEFAULT_OPENROUTER_MODEL = "openai/gpt-6-luna"
# data/pack of the repository this code runs from; the image sets PACK_DIR.
DEFAULT_PACK_DIR = Path(__file__).resolve().parents[3] / "data" / "pack"
DEFAULT_USER_AGENT = "cardmaxxing-scraper/1.0"
DEFAULT_FETCH_MAX_REQUESTS = 800
DEFAULT_FETCH_MAX_PER_HOST = 60
DEFAULT_FETCH_HOST_DELAY_S = 5.0
DEFAULT_FETCH_MAX_STORE_MB = 100
# robots.txt rules are not enforced unless the owner turns this on (decisions.md D100).
DEFAULT_FETCH_OBEY_ROBOTS = False
# The last 90 days of the European Central Bank's reference rates (data-pack.md 15).
DEFAULT_FX_RATES_URL = "https://www.ecb.europa.eu/stats/eurofxref/eurofxref-hist-90d.xml"
DEFAULT_DATABASE_MAX_MB = 800
DEFAULT_RUN_TIME_LIMIT_S = 3 * 60 * 60
DEFAULT_DISCOVER_MAX_CALLS = 30
DEFAULT_DISCOVER_MAX_SOURCES_PER_PRODUCT = 6
# Banks' sitemaps (decisions.md P47): requests a night for the sitemap files (0: none are
# read), and how many of the pages found there fetch asks for a night, of one bank and in all.
DEFAULT_SITEMAP_MAX_REQUESTS = 80
DEFAULT_SITEMAP_MAX_PAGES_PER_ISSUER = 8
DEFAULT_SITEMAP_MAX_PAGES = 80
DEFAULT_EXTRACT_MAX_CALLS = 150
DEFAULT_LLM_MAX_COST_USD = 2.00
# The paid steps of the stepped fetch (decisions.md D110, P64); used only with a key.
DEFAULT_SCRAPINGBEE_BASE_URL = "https://app.scrapingbee.com/api/v1"
DEFAULT_SCRAPINGBEE_MAX_CREDITS = 0  # no cap: until the account has none left
DEFAULT_SCRAPINGBEE_PREMIUM = True
# As date.weekday() counts them.
WEEKDAYS = ("monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday")
# The nightly look at the operators' list of SMS headers (decisions.md D111). Off unless the
# deployment turns it on: a run on a developer's machine does not download 76 MB.
DEFAULT_HEADER_LIST_REFRESH = False
DEFAULT_HEADER_LIST_URL = "https://www.ucc-bsnl.co.in/header_link_doc/"
DEFAULT_HEADER_LIST_TOLERANCE_PCT = 10
LOG_LEVELS = ("debug", "info", "warn", "error")
KEY_ID_RE = re.compile(r"^[A-Za-z0-9._-]{1,64}$")
# Variables that may instead be read from a file named by NAME_FILE (Docker
# Compose secrets under /run/secrets). Same set and rules as the Go API.
FILE_VARS = (
    "DATABASE_URL",
    "DATABASE_PASSWORD",
    "OPENROUTER_API_KEY",
    "SNAPSHOT_SIGNING_KEY",
    "SCRAPINGBEE_API_KEY",
)
# Of these an empty file means "not set": Compose mounts /dev/null when there is no key.
OPTIONAL_FILE_VARS = frozenset({"SCRAPINGBEE_API_KEY"})


class ConfigError(ValueError):
    """A required variable is missing or a value is malformed."""


@dataclass(frozen=True)
class Settings:
    database_url: str
    openrouter_api_key: str
    openrouter_base_url: str = DEFAULT_OPENROUTER_BASE_URL
    openrouter_model: str = DEFAULT_OPENROUTER_MODEL
    snapshot_signing_key: str | None = None  # base64 32-byte Ed25519 seed
    snapshot_key_id: str | None = None  # SNAPSHOT_KEY_ID
    pack_dir: Path = DEFAULT_PACK_DIR  # the committed parts of the data pack
    user_agent: str = DEFAULT_USER_AGENT
    log_level: str = "info"
    fx_rates_url: str = DEFAULT_FX_RATES_URL  # asked once a night
    # Nightly budgets (section 2). Fetch reads the first four; the database size
    # limit holds for fetch and discover; the cost cap covers discover and extract
    # together; the time limit is the whole run's (scraper.core.deadline).
    fetch_max_requests: int = DEFAULT_FETCH_MAX_REQUESTS
    fetch_max_per_host: int = DEFAULT_FETCH_MAX_PER_HOST
    fetch_host_delay_s: float = DEFAULT_FETCH_HOST_DELAY_S
    fetch_max_store_mb: int = DEFAULT_FETCH_MAX_STORE_MB
    fetch_obey_robots: bool = DEFAULT_FETCH_OBEY_ROBOTS
    database_max_mb: int = DEFAULT_DATABASE_MAX_MB
    run_time_limit_s: int = DEFAULT_RUN_TIME_LIMIT_S
    discover_max_calls: int = DEFAULT_DISCOVER_MAX_CALLS
    discover_max_sources_per_product: int = DEFAULT_DISCOVER_MAX_SOURCES_PER_PRODUCT
    sitemap_max_requests: int = DEFAULT_SITEMAP_MAX_REQUESTS
    sitemap_max_pages_per_issuer: int = DEFAULT_SITEMAP_MAX_PAGES_PER_ISSUER
    sitemap_max_pages: int = DEFAULT_SITEMAP_MAX_PAGES
    extract_max_calls: int = DEFAULT_EXTRACT_MAX_CALLS
    llm_max_cost_usd: float = DEFAULT_LLM_MAX_COST_USD
    scrapingbee_api_key: str = ""  # empty: the paid steps do not exist
    scrapingbee_base_url: str = DEFAULT_SCRAPINGBEE_BASE_URL
    scrapingbee_max_credits: int = DEFAULT_SCRAPINGBEE_MAX_CREDITS
    scrapingbee_premium: bool = DEFAULT_SCRAPINGBEE_PREMIUM
    scrapingbee_weekday: int | None = None  # the one paid night, 0 = Monday; None: every night
    header_list_refresh: bool = DEFAULT_HEADER_LIST_REFRESH
    header_list_url: str = DEFAULT_HEADER_LIST_URL
    header_list_tolerance_pct: int = DEFAULT_HEADER_LIST_TOLERANCE_PCT

    def __repr__(self) -> str:  # never print secrets
        return (
            f"Settings(database_url=<redacted>, openrouter_api_key="
            f"{'<set>' if self.openrouter_api_key else '<empty>'}, "
            f"openrouter_base_url={self.openrouter_base_url!r}, "
            f"openrouter_model={self.openrouter_model!r}, "
            f"snapshot_signing_key={'<set>' if self.snapshot_signing_key else None}, "
            f"snapshot_key_id={self.snapshot_key_id!r}, pack_dir={str(self.pack_dir)!r}, "
            f"user_agent={self.user_agent!r}, "
            f"log_level={self.log_level!r}, "
            f"fx_rates_url={self.fx_rates_url!r}, "
            f"fetch_max_requests={self.fetch_max_requests}, "
            f"fetch_max_per_host={self.fetch_max_per_host}, "
            f"fetch_host_delay_s={self.fetch_host_delay_s}, "
            f"fetch_max_store_mb={self.fetch_max_store_mb}, "
            f"fetch_obey_robots={self.fetch_obey_robots}, "
            f"database_max_mb={self.database_max_mb}, "
            f"run_time_limit_s={self.run_time_limit_s}, "
            f"discover_max_calls={self.discover_max_calls}, "
            f"discover_max_sources_per_product={self.discover_max_sources_per_product}, "
            f"sitemap_max_requests={self.sitemap_max_requests}, "
            f"sitemap_max_pages_per_issuer={self.sitemap_max_pages_per_issuer}, "
            f"sitemap_max_pages={self.sitemap_max_pages}, "
            f"extract_max_calls={self.extract_max_calls}, "
            f"llm_max_cost_usd={self.llm_max_cost_usd}, "
            f"scrapingbee_api_key={'<set>' if self.scrapingbee_api_key else '<empty>'}, "
            f"scrapingbee_base_url={self.scrapingbee_base_url!r}, "
            f"scrapingbee_max_credits={self.scrapingbee_max_credits}, "
            f"scrapingbee_premium={self.scrapingbee_premium}, "
            f"scrapingbee_weekday={self.scrapingbee_weekday}, "
            f"header_list_refresh={self.header_list_refresh}, "
            f"header_list_url={self.header_list_url!r}, "
            f"header_list_tolerance_pct={self.header_list_tolerance_pct})"
        )

    __str__ = __repr__


def _get(env: Mapping[str, str], name: str) -> str | None:
    value = env.get(name)
    if value is None:
        return None
    value = value.strip()
    return value or None


def _int(env: Mapping[str, str], name: str, default: int) -> int:
    """A whole number >= 0 from `name`, or `default` when unset or blank."""
    raw = _get(env, name)
    if raw is None:
        return default
    if not re.fullmatch(r"[0-9]{1,9}", raw):
        raise ConfigError(f"{name} must be a whole number, 0 or more")
    return int(raw)


def _float(env: Mapping[str, str], name: str, default: float) -> float:
    """A plain decimal >= 0 from `name` (no exponent, inf or nan), or `default`."""
    raw = _get(env, name)
    if raw is None:
        return default
    if not re.fullmatch(r"[0-9]{1,9}(\.[0-9]{1,6})?|\.[0-9]{1,6}", raw):
        raise ConfigError(f"{name} must be a number, 0 or more")
    return float(raw)


def _bool(env: Mapping[str, str], name: str, default: bool) -> bool:
    """true/false (also 1/0, yes/no, on/off; any case) from `name`, or `default`."""
    raw = _get(env, name)
    if raw is None:
        return default
    if raw.lower() in ("1", "true", "yes", "on"):
        return True
    if raw.lower() in ("0", "false", "no", "off"):
        return False
    raise ConfigError(f"{name} must be true or false")


def _weekday(env: Mapping[str, str], name: str) -> int | None:
    """A day of the week by name, or None when unset. Not a number: 0 is Sunday to some."""
    raw = (_get(env, name) or "").lower()
    if not raw:
        return None
    for i, day in enumerate(WEEKDAYS):
        if raw in (day[:3], day):
            return i
    raise ConfigError(f"{name} must be a day of the week by name, e.g. sun")


def _resolve_files(env: Mapping[str, str]) -> dict[str, str]:
    """Return a copy of `env` with each NAME_FILE in FILE_VARS read into NAME.

    NAME and NAME_FILE both set, an unreadable file or an empty file (but for
    OPTIONAL_FILE_VARS) is a ConfigError naming the variable (never its value). Trailing whitespace and
    newlines are trimmed.
    """
    out = dict(env)
    for name in FILE_VARS:
        path = _get(env, f"{name}_FILE")
        if path is None:
            continue
        if _get(env, name) is not None:
            raise ConfigError(f"set only one of {name} and {name}_FILE")
        try:
            with open(path, encoding="utf-8") as fh:
                value = fh.read().rstrip(" \t\r\n")
        except OSError as exc:
            raise ConfigError(f"{name}_FILE: cannot read {path} ({type(exc).__name__})") from None
        if not value and name in OPTIONAL_FILE_VARS:
            continue
        if not value:
            raise ConfigError(f"{name}_FILE: {path} is empty")
        out[name] = value
    return out


def _with_password(database_url: str, password: str) -> str:
    """Put `password` into the userinfo of a postgres:// URL."""
    parts = urlsplit(database_url)
    if parts.scheme not in ("postgres", "postgresql") or not parts.username:
        raise ConfigError("DATABASE_PASSWORD needs DATABASE_URL as postgres://user@host/db")
    host = parts.hostname or ""
    if ":" in host:
        host = f"[{host}]"
    if parts.port:
        host = f"{host}:{parts.port}"
    netloc = f"{quote(parts.username, safe='')}:{quote(password, safe='')}@{host}"
    return urlunsplit((parts.scheme, netloc, parts.path, parts.query, parts.fragment))


def pack_dir(env: Mapping[str, str]) -> Path:
    """PACK_DIR: the directory with the committed parts of the data pack. For the
    commands that need no other setting; the rest read ``Settings.pack_dir``."""
    return Path(_get(env, "PACK_DIR") or DEFAULT_PACK_DIR)


def load_settings(env: Mapping[str, str] = os.environ, *, require_llm: bool = True) -> Settings:
    """Read Settings from `env`.

    DATABASE_URL is always required. OPENROUTER_API_KEY is required unless
    `require_llm` is False (stages that never call the model may run without it);
    when absent it is stored as an empty string. Secrets may come from files
    (NAME_FILE, see FILE_VARS); DATABASE_PASSWORD replaces the URL's password.
    """
    env = _resolve_files(env)
    database_url = _get(env, "DATABASE_URL")
    if database_url is None:
        raise ConfigError("DATABASE_URL is required")
    db_password = _get(env, "DATABASE_PASSWORD")
    if db_password is not None:
        database_url = _with_password(database_url, db_password)
    api_key = _get(env, "OPENROUTER_API_KEY") or ""
    if require_llm and not api_key:
        raise ConfigError("OPENROUTER_API_KEY is required")

    base_url = (_get(env, "OPENROUTER_BASE_URL") or DEFAULT_OPENROUTER_BASE_URL).rstrip("/")
    if not re.match(r"^https?://", base_url):
        raise ConfigError("OPENROUTER_BASE_URL must start with http:// or https://")

    fx_url = _get(env, "FX_RATES_URL") or DEFAULT_FX_RATES_URL
    if not re.match(r"^https?://", fx_url):
        raise ConfigError("FX_RATES_URL must start with http:// or https://")

    log_level = (_get(env, "LOG_LEVEL") or "info").lower()
    if log_level not in LOG_LEVELS:
        raise ConfigError(f"LOG_LEVEL must be one of {', '.join(LOG_LEVELS)}")

    key_id = _get(env, "SNAPSHOT_KEY_ID")
    if key_id is not None and not KEY_ID_RE.match(key_id):
        raise ConfigError("SNAPSHOT_KEY_ID must match ^[A-Za-z0-9._-]{1,64}$")

    bee_key = _get(env, "SCRAPINGBEE_API_KEY") or ""
    if bee_key and not re.fullmatch(r"[\x21-\x7e]+", bee_key):
        raise ConfigError("SCRAPINGBEE_API_KEY must be one line of printable characters")
    bee_url = (_get(env, "SCRAPINGBEE_BASE_URL") or DEFAULT_SCRAPINGBEE_BASE_URL).rstrip("/")
    if not re.match(r"^https?://", bee_url):
        raise ConfigError("SCRAPINGBEE_BASE_URL must start with http:// or https://")

    list_url = _get(env, "HEADER_LIST_URL") or DEFAULT_HEADER_LIST_URL
    if not re.match(r"^https?://", list_url):
        raise ConfigError("HEADER_LIST_URL must start with http:// or https://")

    return Settings(
        database_url=database_url,
        openrouter_api_key=api_key,
        openrouter_base_url=base_url,
        openrouter_model=_get(env, "OPENROUTER_MODEL") or DEFAULT_OPENROUTER_MODEL,
        snapshot_signing_key=_get(env, "SNAPSHOT_SIGNING_KEY"),
        snapshot_key_id=key_id,
        pack_dir=pack_dir(env),
        user_agent=_get(env, "SCRAPER_USER_AGENT") or DEFAULT_USER_AGENT,
        log_level=log_level,
        fx_rates_url=fx_url,
        fetch_max_requests=_int(env, "FETCH_MAX_REQUESTS", DEFAULT_FETCH_MAX_REQUESTS),
        fetch_max_per_host=_int(env, "FETCH_MAX_PER_HOST", DEFAULT_FETCH_MAX_PER_HOST),
        fetch_host_delay_s=_float(env, "FETCH_HOST_DELAY_S", DEFAULT_FETCH_HOST_DELAY_S),
        fetch_max_store_mb=_int(env, "FETCH_MAX_STORE_MB", DEFAULT_FETCH_MAX_STORE_MB),
        fetch_obey_robots=_bool(env, "FETCH_OBEY_ROBOTS", DEFAULT_FETCH_OBEY_ROBOTS),
        database_max_mb=_int(env, "DATABASE_MAX_MB", DEFAULT_DATABASE_MAX_MB),
        run_time_limit_s=_int(env, "RUN_TIME_LIMIT_S", DEFAULT_RUN_TIME_LIMIT_S),
        discover_max_calls=_int(env, "DISCOVER_MAX_CALLS", DEFAULT_DISCOVER_MAX_CALLS),
        discover_max_sources_per_product=_int(
            env, "DISCOVER_MAX_SOURCES_PER_PRODUCT", DEFAULT_DISCOVER_MAX_SOURCES_PER_PRODUCT
        ),
        sitemap_max_requests=_int(env, "SITEMAP_MAX_REQUESTS", DEFAULT_SITEMAP_MAX_REQUESTS),
        sitemap_max_pages_per_issuer=_int(
            env, "SITEMAP_MAX_PAGES_PER_ISSUER", DEFAULT_SITEMAP_MAX_PAGES_PER_ISSUER
        ),
        sitemap_max_pages=_int(env, "SITEMAP_MAX_PAGES", DEFAULT_SITEMAP_MAX_PAGES),
        extract_max_calls=_int(env, "EXTRACT_MAX_CALLS", DEFAULT_EXTRACT_MAX_CALLS),
        llm_max_cost_usd=_float(env, "LLM_MAX_COST_USD", DEFAULT_LLM_MAX_COST_USD),
        scrapingbee_api_key=bee_key,
        scrapingbee_base_url=bee_url,
        scrapingbee_max_credits=_int(
            env, "SCRAPINGBEE_MAX_CREDITS", DEFAULT_SCRAPINGBEE_MAX_CREDITS
        ),
        scrapingbee_premium=_bool(env, "SCRAPINGBEE_PREMIUM", DEFAULT_SCRAPINGBEE_PREMIUM),
        scrapingbee_weekday=_weekday(env, "SCRAPINGBEE_WEEKDAY"),
        header_list_refresh=_bool(env, "HEADER_LIST_REFRESH", DEFAULT_HEADER_LIST_REFRESH),
        header_list_url=list_url,
        header_list_tolerance_pct=_int(
            env, "HEADER_LIST_TOLERANCE_PCT", DEFAULT_HEADER_LIST_TOLERANCE_PCT
        ),
    )
