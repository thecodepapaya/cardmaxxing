from scraper.fetch.render import default_renderer


def test_disabled_by_default():
    assert default_renderer({}) is None


def test_enabled_flag_without_package_returns_none(monkeypatch):
    monkeypatch.setattr("scraper.fetch.render.playwright_available", lambda: False)
    assert default_renderer({"SCRAPER_ENABLE_PLAYWRIGHT": "1"}) is None


def test_enabled_flag_with_package(monkeypatch):
    monkeypatch.setattr("scraper.fetch.render.playwright_available", lambda: True)
    assert default_renderer({"SCRAPER_ENABLE_PLAYWRIGHT": "1"}) is not None
