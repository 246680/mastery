"""Operator-only aggregate export. Never export raw answers, IDs or timestamps of individuals."""

import json
import os
from collections import Counter, defaultdict
from datetime import UTC, datetime

import psycopg
from followup import SKILLS, phase
from psycopg.rows import dict_row


def rate(n, d):
    return {"n": n, "of": d, "pct": round(100 * n / d, 2) if d else None}


def measure(rows):
    attempted = [r for r in rows if r["fresh"] is not None]
    independent = [r for r in attempted if r["fresh"] and not r["hint"]]
    originals = [r for r in rows if r["old"] is not None]
    return {
        "original_correct": rate(sum(r["old"] for r in originals), len(originals)),
        "original_hinted": sum(bool(r["old_hint"]) for r in originals),
        "transfer_independent": rate(len(independent), len(attempted)),
        "coverage": rate(len(attempted), len(rows)),
        "transfer_hinted": sum(bool(r["hint"]) for r in attempted),
        "hinted_correct": sum(bool(r["hint"] and r["fresh"]) for r in attempted),
        "paired": sum(r["fresh"] is not None for r in originals),
        "people": {
            k: len({r["owner"] for r in group})
            for k, group in [
                ("due", rows),
                ("tested", attempted),
                ("independent", independent),
                ("original", originals),
            ]
        },
    }


def plans(events):
    # Keep the last observation per confirmed version. A time-only change keeps task identity.
    versions = defaultdict(dict)
    for row in events:
        state = row["state"]
        history = versions[row["owner"]]
        version = state["plan_version"]
        action = row["command"]["action"]
        if state["active"] and (
            action == "confirm" or (action == "complete" and version in history)
        ):
            history[version] = state
    counts = Counter()

    def key(i, m):
        return i, m["title"], m["task"], m["evidence"]

    for history in versions.values():
        confirmed = list(history.items())
        if not confirmed:
            continue
        completed = set()
        for v, s in confirmed:
            for i, m in enumerate(s["active"]):
                counts[v, "all"] += 1
                if i in s["completed"]:
                    counts[v, "done"] += 1
                    completed.add(key(i, m))
        for i, m in enumerate(confirmed[0][1]["active"]):
            counts[0, "all"] += 1
            counts[0, "done"] += key(i, m) in completed
    return {
        str(v) if v else "original": rate(counts[v, "done"], counts[v, "all"])
        for v in sorted({0} | {k[0] for k in counts})
    }


def report(db, now):
    members = db.execute(
        "SELECT feedback FROM pilot_member WHERE withdrawn IS NULL"
    ).fetchall()
    rows = db.execute(
        """SELECT t.owner,t.skill,t.wrong_at,t.baseline_hints,t.first_due,
        f.correct fresh,f.hinted_at hint,o.correct old,o.hinted_at old_hint,
        f.submitted_at fresh_time,o.submitted_at old_time,
        EXISTS(SELECT 1 FROM memory_event e WHERE e.card_id=t.card AND e.action IN ('known','hint','forgot','answer')
               AND e.at BETWEEN t.first_due AND %s) OR
        EXISTS(SELECT 1 FROM study_session s JOIN round r ON r.session_id=s.id JOIN attempt a ON a.token=r.token
               WHERE s.card_id=t.card AND a.at BETWEEN t.first_due AND %s) AS reviewed
        FROM week_task t JOIN pilot_member p USING(owner)
        JOIN week_item f ON f.task=t.id AND f.kind='transfer'
        JOIN week_item o ON o.task=t.id AND o.kind='original'
        WHERE p.withdrawn IS NULL""",
        (now, now),
    ).fetchall()
    mature = [r for r in rows if phase(r["wrong_at"], now) == "closed"]
    due = [r for r in rows if r["first_due"] <= now]

    def split(group):
        return {
            k: measure([r for r in group if k == "all" or r["skill"] == k])
            for k in ["all", *SKILLS]
        }

    events = db.execute("""SELECT owner,state,command FROM advisor_checkpoint JOIN pilot_member USING(owner)
      WHERE withdrawn IS NULL AND saved_at>=joined ORDER BY owner,version""").fetchall()
    jobs = db.execute("""SELECT count(*) jobs,count(cost_usd) priced,sum(cost_usd)::float cost_usd,
      percentile_disc(0.95) WITHIN GROUP (ORDER BY elapsed_ms) p95_ms
      FROM quiz_job JOIN pilot_member USING(owner)
      WHERE withdrawn IS NULL AND created>=joined AND state NOT IN ('queued','running')""").fetchone()
    return {
        "protocol": "week-1",
        "as_of": now.isoformat(),
        "participants": len(members),
        "queue": sorted(
            [
                {
                    "skill": r["skill"],
                    "phase": phase(r["wrong_at"], now),
                    "baseline_hints": r["baseline_hints"],
                    "transfer_day": (r["fresh_time"] - r["wrong_at"]).days
                    if r["fresh_time"]
                    else None,
                    "original_day": (r["old_time"] - r["wrong_at"]).days
                    if r["old_time"]
                    else None,
                    "transfer_hint": bool(r["hint"]),
                    "original_hint": bool(r["old_hint"]),
                    "transfer_correct": r["fresh"],
                    "original_correct": r["old"],
                }
                for r in rows
            ],
            key=str,
        ),
        "closed": split(mature),
        "open_provisional": split(
            [r for r in rows if phase(r["wrong_at"], now) == "open"]
        ),
        "not_yet_open": dict(
            Counter(r["skill"] for r in rows if phase(r["wrong_at"], now) == "pending")
        ),
        "baseline_assisted": sum(r["baseline_hints"] > 0 for r in rows),
        "first_review": rate(sum(r["reviewed"] for r in due), len(due)),
        "plan_completion": plans(events),
        "quiz_jobs": jobs,
        "feedback": dict(Counter(m["feedback"] for m in members if m["feedback"])),
    }


if __name__ == "__main__":
    with psycopg.connect(os.environ["DATABASE_URL"], row_factory=dict_row) as db:
        db.execute("SET TRANSACTION ISOLATION LEVEL REPEATABLE READ, READ ONLY")
        print(json.dumps(report(db, datetime.now(UTC)), ensure_ascii=False, indent=2))
