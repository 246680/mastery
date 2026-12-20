"""B05: isolated clock, real wrong answers and idempotent ratings."""

from datetime import UTC, datetime, timedelta, timezone
from uuid import uuid4

import pgserver
import psycopg
from fastapi.testclient import TestClient
from main import ROOT, create_app, migrate
from verify import student


def upgrade(url):
    # Seed a pre-P08 database without invoking the new error handler.
    with psycopg.connect(url) as db:
        db.execute("CREATE TABLE schema_version(name text PRIMARY KEY)")
        for path in sorted((ROOT / "migrations").glob("00[1-6]*.sql")):
            db.execute(path.read_text(encoding="utf8"))
            db.execute("INSERT INTO schema_version VALUES (%s)", (path.name,))
        db.execute("INSERT INTO account VALUES ('old','old','','',0)")
        db.execute("""INSERT INTO english_turn VALUES
        ('old',1,now(),'{}','{"correct":false,"skill":"syntax","concept":"affect","item":"syntax","answer":"starts"}',
        '{"prompt":"The meeting may ___ late.","_keys":["start"],"_why":"Use the base form."}','english-1')""")
    migrate(url)
    migrate(url)
    with psycopg.connect(url) as db:
        assert db.execute(
            "SELECT answer FROM memory_evidence JOIN memory ON id=card_id WHERE owner='old'"
        ).fetchall() == [("starts",)]
    print("006 -> 007 and restart OK")


def verify(url):
    upgrade(url)
    now = datetime(2026, 1, 1, 15, 55, tzinfo=UTC)
    client = TestClient(
        create_app(url, clock=lambda: now), base_url="http://testserver/api/v1/"
    )
    _, a, _ = student(client, "alpha")
    _, b, _ = student(client, "beta")

    def auth(token):
        return {"Authorization": "Bearer " + token}

    def get(path="study", token=a):
        return client.get(path, headers=auth(token)).json()

    def send(path, data, status=200, token=a):
        headers = {**auth(token), "Idempotency-Key": uuid4().hex}

        def post():
            return client.post(path, headers=headers, json=data)

        r = post()
        assert r.status_code == status, r.text
        assert post().json() == r.json()

    def current():
        cards = get()["memory"]
        assert len(cards) == 1
        return cards[0]

    def act(action, value="", back="", status=200, token=a):
        c = current()
        send(
            "reviews",
            {
                "id": c["id"],
                "version": c["version"],
                "action": action,
                "value": value,
                "back": back,
            },
            status,
            token,
        )
        return current()

    for v, (action, value) in enumerate(
        [
            ("tutor", ""),
            ("answer", "effect"),
            ("menu", ""),
            ("tutor", ""),
            ("answer", "effect"),
        ]
    ):
        send("english/turns", {"action": action, "version": v, "value": value})
    first = current()
    assert len(first["evidence"]) == 2 and not first["due"]
    assert get("study", b)["memory"] == [] and not get("cards/export", b)["tsv"]
    act("known", status=409, token=b)
    act("known", status=409)
    assert (
        datetime.fromisoformat(first["due_at"])
        .astimezone(timezone(timedelta(hours=8)))
        .day
        == 2
    )
    act("edit", "新问题", "中文答案")
    snapshot = current()
    assert get("cards/export")["tsv"].split("\t")[:3] == [
        first["id"],
        "新问题",
        "中文答案",
    ]
    assert snapshot == current()
    now += timedelta(minutes=10)
    act("pause")
    assert not current()["due"]
    act("resume")
    with psycopg.connect(url, autocommit=True) as db:
        db.execute("UPDATE login_token SET expires_at='2030-01-01'")
        for days in [1, 3, 7, 14, 30, 30]:
            previous = current()
            after = act("known")
            assert after["version"] == previous["version"] + 1
            send(
                "reviews",
                {
                    "id": previous["id"],
                    "version": previous["version"],
                    "action": "known",
                },
                409,
            )
            now += timedelta(days=days)
            assert datetime.fromisoformat(after["due_at"]) == now
        assert act("hint")["level"] == 0
        now += timedelta(days=1)
        act("forgot")
        now += timedelta(seconds=599)
        act("forgot", status=409)
        now += timedelta(seconds=1)
        assert act("forgot")["phase"] == "learn"
        assert act("learn")["quiz"] != first["front"]
        assert act("answer", "affect")["level"] == 1
        assert act("anki")["mode"] == "anki"
        now += timedelta(days=2)
        assert not current()["due"]
        assert act("return")["phase"] == "baseline"
        act("known", status=422)
        assert act("answer", "wrong")["phase"] == "learn"
        assert db.execute(
            "SELECT count(*) FROM memory_event WHERE action='known'"
        ).fetchone() == (6,)
        assert db.execute("SELECT count(*) FROM skill_state").fetchone() == (0,)
    print(
        "B05 OK: evidence, edit, midnight, 1/3/7/14/30, hint, 599/600, relearn, baseline, isolation"
    )


if __name__ == "__main__":
    server = pgserver.get_server(
        ROOT / (".pg-test-" + uuid4().hex), cleanup_mode="delete"
    )
    try:
        verify(server.get_uri())
    finally:
        server.cleanup()
