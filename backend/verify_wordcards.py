"""Exercise word selection and the real scheduler with an isolated clock."""

from datetime import UTC, datetime, timedelta
from unittest.mock import patch
from uuid import uuid4

import pgserver
from fastapi.testclient import TestClient

from main import ROOT, create_app
from verify import call, student
from verify_courses import fake
from wordcards import candidates


def test(url):
    now = datetime(2026, 1, 1, 12, tzinfo=UTC)
    client = TestClient(
        create_app(url, clock=lambda: now), base_url="http://testserver/api/v1/"
    )
    credentials = {"username": "wordlearner", "password": uuid4().hex}
    call(client, "auth/register", body=credentials, status=201)

    def login():
        return call(client, "auth/login", body=credentials)["access_token"]

    a = login()
    _, b, _ = student(client, "otherlearner")
    starter = call(
        client, "goals", a, {"title": "改期通知", "daily_minutes": 20}, status=201
    )["goal_id"]
    call(client, "sessions", a, {"goal_id": starter, "mode": "practice"}, status=201)

    def decks(token=None):
        return call(client, "study", token or a)["word_decks"]

    def grade(gid, card, rating="good", token=None, status=200, key=None):
        return call(
            client,
            "word-reviews",
            token or a,
            {
                "goal_id": gid,
                "word": card["word"],
                "version": card["version"],
                "rating": rating,
            },
            status=status,
            key=key,
        )

    def goal(title):
        gid = uuid4().hex
        with patch("courses.generate", side_effect=fake):
            call(
                client,
                "courses/turns",
                a,
                {"action": "start", "value": title, "id": gid, "version": 0},
            )
            assert gid not in decks()
            call(
                client,
                "courses/turns",
                a,
                {"action": "confirm", "value": "practice", "id": gid, "version": 1},
            )
        return gid

    airport = goal("机场英语")
    physics = goal("物理")
    assert physics not in decks() and airport not in decks(b)
    assert decks()[starter]["card"]["word"] == "notice"
    card = decks()[airport]["card"]
    assert card["word"] == "flight" and decks()[airport]["fresh"] == 5
    grade(airport, card, token=b, status=409)
    first = grade(airport, card, "again", key="once")
    assert first == grade(airport, card, "again", key="once")
    assert datetime.fromisoformat(first["due_at"]) == now + timedelta(minutes=10)
    grade(airport, card, status=409)
    for _ in range(4):
        grade(airport, decks()[airport]["card"])
    assert decks()[airport]["card"] is None
    now += timedelta(minutes=10)
    deck = decks()[airport]
    assert deck["due"] == 1 and deck["card"]["word"] == "flight"
    grade(airport, deck["card"])
    now += timedelta(days=1)
    a = login()
    assert decks()[airport]["due"] == 5 and decks()[airport]["fresh"] == 5
    for _ in range(5):
        card = decks()[airport]["card"]
        second = grade(airport, card)
        assert datetime.fromisoformat(second["due_at"]) == now + timedelta(days=3)
    assert decks()[airport]["due"] == 0 and decks()[airport]["card"]["version"] == 0
    assert decks()[starter]["learned"] == 0
    state = {
        "profile": {"goal": "旅游英语"},
        "index": 1,
        "modules": [{}, {}],
        "word_groups": [["airport"], ["reservation"]],
    }
    assert candidates(state, False)[1][0] == "reservation"
    print(
        "PASS goal vocabulary, ownership, replay, quota, due priority, 10 minutes / 1 day / 3 days"
    )


if __name__ == "__main__":
    server = pgserver.get_server(
        ROOT / (".pg-test-" + uuid4().hex), cleanup_mode="delete"
    )
    try:
        test(server.get_uri())
    finally:
        server.cleanup()
