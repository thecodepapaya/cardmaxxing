"""How a run's time limit is shared (scraper.core.deadline): the stages that spend it
stop early enough for the ones that publish."""

import pytest

from scraper.core.cli import PIPELINE
from scraper.core.deadline import RESERVE_S, stage_deadline
from scraper.core.order import with_share_for_oldest

HOUR = 3600.0


@pytest.mark.parametrize("limit", [600.0, HOUR, 3 * HOUR, 5 * HOUR])
def test_stages_share_the_limit_and_leave_time_to_publish(limit):
    ends = [
        stage_deadline(s, PIPELINE, started=100.0, limit_s=limit)
        for s in ("fetch", "discover", "extract")
    ]
    assert 100.0 < ends[0] < ends[1] < ends[2]
    assert ends[2] == 100.0 + limit - min(RESERVE_S, limit / 4)
    # The stages after extract are not bounded: they must run.
    for stage in ("reconcile", "publish", "lounges", "headers", "snapshot"):
        assert stage_deadline(stage, PIPELINE, started=100.0, limit_s=limit) is None


def test_a_stage_run_alone_gets_all_the_usable_time():
    assert stage_deadline("fetch", ("fetch",), started=0.0, limit_s=3 * HOUR) == 2.5 * HOUR


def test_no_limit():
    assert stage_deadline("extract", PIPELINE, started=0.0, limit_s=0) is None


def test_every_fourth_place_goes_to_the_longest_waiting():
    items = [("a", 9), ("b", 8), ("c", 7), ("d", 6), ("e", 5), ("f", 1), ("g", 2)]
    order = with_share_for_oldest(items, lambda i: i[1])
    assert "".join(i[0] for i in order) == "abcfdeg"
    assert with_share_for_oldest([], lambda i: i) == []
