"""Settings from the environment (docs/specs/server-interfaces.md section 2)."""

from __future__ import annotations

import os
import re
from collections.abc import Mapping
from dataclasses import dataclass

DEFAULT_OPENROUTER_BASE_URL = "https://openrouter.ai/api/v1"
DEFAULT_OPENROUTER_MODEL = "openai/gpt-6-luna"
DEFAULT_USER_AGENT = "cardcatalog-scraper/1.0"
LOG_LEVELS = ("debug", "info", "warn", "error")
KEY_ID_RE = re.compile(r"^[A-Za-z0-9._-]{1,64}$")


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


def load_settings(env: Mapping[str, str] = os.environ, *, require_llm: bool = True) -> Settings:
    """Read Settings from `env`.

    DATABASE_URL is always required. OPENROUTER_API_KEY is required unless
    `require_llm` is False (stages that never call the model may run without it);
    when absent it is stored as an empty string.
    """
    database_url = _get(env, "DATABASE_URL")
    if database_url is None:
        raise ConfigError("DATABASE_URL is required")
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
