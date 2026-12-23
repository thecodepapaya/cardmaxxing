import io
import json

from scraper.core.log import configure_logging, get_logger


def test_json_lines_with_extra_fields():
    stream = io.StringIO()
    configure_logging("debug", stream=stream)
    log = get_logger("core.test")
    assert log.name == "scraper.core.test"
    log.info("stage.done", extra={"stage": "fetch", "changed": 2})
    log.debug("detail")
    record = json.loads(stream.getvalue().splitlines()[0])
    assert record["msg"] == "stage.done"
    assert record["level"] == "info"
    assert record["stage"] == "fetch" and record["changed"] == 2
    assert record["logger"] == "scraper.core.test"
    assert len(stream.getvalue().splitlines()) == 2


def test_level_filter_and_idempotent_configure():
    stream = io.StringIO()
    configure_logging("warn", stream=stream)
    configure_logging("warn", stream=stream)
    log = get_logger("scraper.x")
    log.info("hidden")
    log.warning("shown")
    lines = stream.getvalue().splitlines()
    assert len(lines) == 1 and json.loads(lines[0])["msg"] == "shown"


def test_exception_logged():
    stream = io.StringIO()
    configure_logging("info", stream=stream)
    try:
        raise ValueError("boom")
    except ValueError:
        get_logger("x").exception("failed")
    assert "ValueError" in json.loads(stream.getvalue())["exc"]
