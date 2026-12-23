"""Settings from the environment (docs/specs/server-interfaces.md section 2)."""

from __future__ import annotations

import os
import re
from collections.abc import Mapping
from dataclasses import dataclass
from urllib.parse import quote, urlsplit, urlunsplit

DEFAULT_OPENROUTER_BASE_URL = "https://openrouter.ai/api/v1"
DEFAULT_OPENROUTER_MODEL = "openai/gpt-6-luna"
DEFAULT_USER_AGENT = "cardmaxxing-scraper/1.0"
LOG_LEVELS = ("debug", "info", "warn", "error")
KEY_ID_RE = re.compile(r"^[A-Za-z0-9._-]{1,64}$")
# Variables that may instead be read from a file named by NAME_FILE (Docker
# Compose secrets under /run/secrets). Same set and rules as the Go API.
FILE_VARS = ("DATABASE_URL", "DATABASE_PASSWORD", "OPENROUTER_API_KEY", "SNAPSHOT_SIGNING_KEY")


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
    user_agent: str = DEFAULT_USER_AGENT
    log_level: str = "info"

    def __repr__(self) -> str:  # never print secrets
        return (
            f"Settings(database_url=<redacted>, openrouter_api_key="
            f"{'<set>' if self.openrouter_api_key else '<empty>'}, "
            f"openrouter_base_url={self.openrouter_base_url!r}, "
            f"openrouter_model={self.openrouter_model!r}, "
            f"snapshot_signing_key={'<set>' if self.snapshot_signing_key else None}, "
            f"snapshot_key_id={self.snapshot_key_id!r}, user_agent={self.user_agent!r}, "
            f"log_level={self.log_level!r})"
        )

    __str__ = __repr__


def _get(env: Mapping[str, str], name: str) -> str | None:
    value = env.get(name)
    if value is None:
        return None
    value = value.strip()
    return value or None


def _resolve_files(env: Mapping[str, str]) -> dict[str, str]:
    """Return a copy of `env` with each NAME_FILE in FILE_VARS read into NAME.

    NAME and NAME_FILE both set, an unreadable file or an empty file is a
    ConfigError naming the variable (never its value). Trailing whitespace and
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

    log_level = (_get(env, "LOG_LEVEL") or "info").lower()
    if log_level not in LOG_LEVELS:
        raise ConfigError(f"LOG_LEVEL must be one of {', '.join(LOG_LEVELS)}")

    key_id = _get(env, "SNAPSHOT_KEY_ID")
    if key_id is not None and not KEY_ID_RE.match(key_id):
        raise ConfigError("SNAPSHOT_KEY_ID must match ^[A-Za-z0-9._-]{1,64}$")

    return Settings(
        database_url=database_url,
        openrouter_api_key=api_key,
        openrouter_base_url=base_url,
        openrouter_model=_get(env, "OPENROUTER_MODEL") or DEFAULT_OPENROUTER_MODEL,
        snapshot_signing_key=_get(env, "SNAPSHOT_SIGNING_KEY"),
        snapshot_key_id=key_id,
        user_agent=_get(env, "SCRAPER_USER_AGENT") or DEFAULT_USER_AGENT,
        log_level=log_level,
    )
