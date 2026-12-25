"""When each stage of a run must stop starting work, so the last stages always run.

The nightly job kills the scraper at its time limit (deploy/scripts/nightly.sh,
which passes the limit as RUN_TIME_LIMIT_S). A run killed during extract would
publish nothing, so fetch, discover and extract share what is left after a
reserve kept for reconcile, publish, lounges, headers, snapshot and pack
(server-interfaces.md 4.3). The reserve also covers the one request or model call that is under way
when a deadline passes.
"""

from __future__ import annotations

from collections.abc import Sequence

# Kept for the stages after extract, and for the call under way at a deadline.
RESERVE_S = 30 * 60.0
# The part of the time before the reserve after which a stage starts nothing new,
# measured from the start of the run. Time a stage does not use goes to the next.
STAGE_END = {"fetch": 0.45, "discover": 0.60, "extract": 1.0}


def stage_deadline(
    stage: str, names: Sequence[str], *, started: float, limit_s: float
) -> float | None:
    """The clock value at which `stage` stops starting work; None for no limit.

    `names` are the stages of this run: the last bounded one of them gets all the
    time before the reserve. `limit_s` 0 means the run has no limit."""
    if limit_s <= 0 or stage not in STAGE_END:
        return None
    usable = limit_s - min(RESERVE_S, limit_s / 4)
    last = [n for n in names if n in STAGE_END][-1:]
    return started + usable * (1.0 if [stage] == last else STAGE_END[stage])
