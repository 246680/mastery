"""Disposable, consent-gated week-1 cohort with hand-counted expectations."""

import json
from datetime import UTC, datetime, timedelta
from uuid import uuid4

import jsonschema
import pgserver
import psycopg
from fastapi.testclient import TestClient
from main import ROOT, create_app
from psycopg.rows import dict_row
from verify import answer, call, spec, student
from week_report import plans, report


def verify(url):
    start = datetime(2026, 1, 1, 9, tzinfo=UTC)
    now = start
    client = TestClient(
        create_app(url, clock=lambda: now), base_url="http://testserver/api/v1/"
    )

    def data(token):
        week = call(client, "study", token)["week"]
        jsonschema.validate(
            week,
            spec["components"]["schemas"]["Week"],
            format_checker=jsonschema.FormatChecker(),
        )
        return week

    def enroll(name):
        _, token, session = student(client, name)
        assert data(token) == {"status": "invited"}
        call(client, "followup", token, {"action": "join"})
        return token, session

    def fixed(token, path, first="1"):
        for index, value in enumerate([first, "2"]):
            question = call(client, path + "/next", token)
            payload = answer(question, value)
            call(
                client, "attempts", token, payload, status=201, key="fixed" + str(index)
            )
            call(
                client, "attempts", token, payload, status=201, key="fixed" + str(index)
            )

    def command(q, value="", action="answer"):
        return {"action": action, "task": q["task"], "kind": q["kind"], "value": value}

    def export():
        with psycopg.connect(url, row_factory=dict_row) as db:
            r = report(db, now)
            assert "weekA" not in json.dumps(r) and "prompt" not in json.dumps(r)
            return r

    assert export()["participants"] == 0
    assert export()["closed"]["all"]["coverage"]["pct"] is None
    _, outsider, path = student(client, "outside")
    fixed(outsider, path)
    call(client, "followup", outsider, {"action": "join"})
    assert not data(outsider)["tasks"]
    call(client, "followup", outsider, {"action": "leave"})
    a, sa = enroll("weekA")
    b, sb = enroll("weekB")
    c, _ = enroll("weekC")
    fixed(a, sa, "2")
    fixed(b, sb)
    for v, (action, value) in enumerate(
        [("exam", "示例"), ("answer", "影响"), ("next", ""), ("answer", "efect")]
    ):
        call(
            client, "english/turns", c, {"action": action, "value": value, "version": v}
        )
    assert len(data(a)["tasks"]) == 2 and data(c)["tasks"][0]["skill"] == "拼写"
    extra, sx = enroll("quit")
    fixed(extra, sx)
    call(client, "followup", extra, {"action": "leave"})
    assert data(extra)["status"] == "left"
    call(client, "followup", extra, {"action": "join"}, status=409)
    assert export()["not_yet_open"] == {"recognize": 1, "spell": 1, "apply": 2}
    now += timedelta(minutes=10)
    card = call(client, "study", c)["memory"][0]
    call(
        client,
        "reviews",
        c,
        {"action": "known", "version": card["version"], "id": card["id"]},
    )
    with psycopg.connect(url) as db:
        db.execute("UPDATE login_token SET expires_at='2030-01-01'")
    now = start + timedelta(days=6, seconds=-1)
    assert data(a)["next"] is None
    now += timedelta(seconds=1)
    assert export()["closed"]["all"]["coverage"]["pct"] is None
    for i in range(4):
        q = data(a)["next"]
        assert "keys" not in q
        if q["kind"] == "transfer":
            assert "original" not in q["prompt"]
            call(client, "followup", b, command(q, "affect"), status=409)
            if q["skill"] == "应用":
                call(client, "followup", a, command(q, action="hint"))
                assert data(a)["next"]["hint"]
                value = "affect"
            else:
                value = "influence"
        else:
            value = "影响" if q["skill"] == "识别" else "effect"
        body = command(q, value)
        key = "answer" + str(i)
        call(client, "followup", a, body, key=key)
        call(client, "followup", a, body, key=key)
        call(client, "followup", a, body, status=409)
    assert data(a)["next"] is None
    now = start + timedelta(days=9, seconds=-1)
    for value in ("efect", "affect"):
        q = data(c)["next"]
        assert not q["options"]
        call(client, "followup", c, command(q, value))
    late = data(b)["next"]
    now += timedelta(seconds=1)
    call(client, "followup", b, command(late, "affect"), status=409)
    assert data(b)["next"] is None
    call(client, "followup", a, {"action": "feedback", "value": "难度合适"})
    r = export()
    total = r["closed"]["all"]
    assert len(r["queue"]) == 4 and r["participants"] == 3
    assert r["first_review"]["of"] == 4
    assert total["original_correct"] == {"n": 2, "of": 3, "pct": 66.67}
    assert total["coverage"] == {"n": 3, "of": 4, "pct": 75}
    assert total["transfer_independent"] == {"n": 1, "of": 3, "pct": 33.33}
    assert total["people"] == {"due": 3, "tested": 2, "independent": 1, "original": 2}
    assert total["hinted_correct"] == 1 and r["first_review"]["n"] == 1
    assert r["closed"]["spell"]["coverage"]["n"] == 1
    assert r["closed"]["apply"]["coverage"]["of"] == 2
    assert r["feedback"] == {"难度合适": 1}
    print("SYNTHETIC ONLY", json.dumps(total))

    def event(version, action, done):
        modules = [
            {"title": str(i), "task": "T", "evidence": "E", "minutes": 20 // version}
            for i in range(5)
        ]
        return {
            "owner": "X",
            "command": {"action": action},
            "state": {
                "active": modules,
                "completed": list(range(done)),
                "plan_version": version,
            },
        }

    assert plans([event(1, "complete", 1)])["original"]["of"] == 0
    result = plans(
        [
            event(1, "confirm", 0),
            event(1, "complete", 1),
            event(2, "confirm", 1),
            event(2, "complete", 2),
        ]
    )
    assert [result[k]["n"] for k in ("original", "1", "2")] == [2, 1, 2]
    print(
        "D03 OK: consent, isolation, first-only, boundaries, no-show, hints, skills, replan"
    )


if __name__ == "__main__":
    server = pgserver.get_server(
        ROOT / (".pg-test-" + uuid4().hex), cleanup_mode="delete"
    )
    try:
        verify(server.get_uri())
    finally:
        server.cleanup()
