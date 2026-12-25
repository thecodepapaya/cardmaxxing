"""Fetch stage. Public entry points: fetch_sources, failed_sources."""

from .stage import failed_sources, fetch_sources

__all__ = ["failed_sources", "fetch_sources"]
