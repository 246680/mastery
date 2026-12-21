"""Profile, privacy and password lifecycle against disposable PostgreSQL."""

import base64
from datetime import UTC, datetime, timedelta
from io import BytesIO
from uuid import uuid4

import pgserver
import psycopg
from fastapi.testclient import TestClient
from main import ROOT, create_app
from PIL import Image
from verify import call, student


def verify(url):
    now = datetime(2026, 1, 2, 15, 55, tzinfo=UTC)
    client = TestClient(
        create_app(url, clock=lambda: now), base_url="http://testserver/api/v1/"
    )
    credentials = {"username": "tester", "password": uuid4().hex}
    owner = call(client, "auth/register", body=credentials, status=201)["user_id"]

    def login():
        return call(client, "auth/login", body=credentials)["access_token"]

    a = login()
    old = login()
    _, b, _ = student(client, "otherUser")
    assert call(client, "study", a)["activity"]["days"] == 0
    call(client, "profile", body={"nickname": "bad"}, status=401)
    for edit in (
        {"nickname": "  "},
        {"nickname": "x", "avatar": "bad"},
        {"nickname": "x", "owner": owner},
    ):
        call(client, "profile", a, edit, status=422)
    buf = BytesIO()
    Image.new("RGB", (80, 80), "green").save(buf, format="JPEG")
    profile = call(
        client,
        "profile",
        a,
        {"nickname": "小禾", "avatar": base64.b64encode(buf.getvalue()).decode()},
    )
    assert (
        profile["avatar"]
        and call(client, "profile", a, {"nickname": "禾苗"})["avatar"]
        == profile["avatar"]
    )
    assert call(client, "study", a)["profile"]["nickname"] == "禾苗"
    assert not call(client, "study", b)["profile"]["avatar"]
    assert call(client, "profile", b, {"nickname": None})["nickname"] is None
    assert (
        call(client, "profile", a, {"nickname": "禾苗", "avatar": None})["avatar"]
        is None
    )
    gid = call(
        client, "goals", a, {"title": "英语邮件", "daily_minutes": 20}, status=201
    )["goal_id"]
    call(client, "sessions", a, {"goal_id": gid, "mode": "practice"}, status=201)
    card = call(client, "study", a)["word_decks"][gid]["card"]
    for i in range(2):
        call(
            client,
            "word-reviews",
            a,
            {"goal_id": gid, "word": card["word"], "version": i, "rating": "again"},
        )
        now += timedelta(minutes=10)
    data = call(client, "study", a)
    assert data["streak"] == 2 and data["activity"]["days"] == 2
    assert (
        data["activity"]["events"] == 2 and data["activity"]["week"][-1]["count"] == 1
    )
    assert call(client, "profile/history", a)["items"][0]["label"] == "单词复习"
    assert not call(client, "profile/history", b)["items"]
    with psycopg.connect(url) as db:
        db.execute(
            """INSERT INTO case_turn SELECT %s,'demo',n,%s,'v1','{}' FROM generate_series(1,21)n""",
            (owner, now),
        )
    assert call(client, "profile/history", a)["more"]
    assert len(call(client, "profile/history?offset=20", a)["items"]) == 3
    call(client, "profile/history?offset=-1", a, status=422)
    new = uuid4().hex
    call(client, "auth/password", a, {"current": "incorrect", "new": new}, status=403)
    call(
        client,
        "auth/password",
        a,
        {"current": credentials["password"], "new": "bad"},
        status=422,
    )
    call(client, "auth/password", a, {"current": credentials["password"], "new": new})
    call(client, "auth/login", body=credentials, status=401)
    call(client, "study", old, status=401)
    assert call(client, "study", a)["profile"]["nickname"] == "禾苗"
    credentials["password"] = new
    second = login()
    call(client, "auth/logout", a, {})
    call(client, "study", a, status=401)
    assert call(client, "study", second)["activity"]["events"] == 23
    call(client, "study", b)
    print(
        "PASS profile, isolated history, day boundary, paging, password rotation and logout"
    )


if __name__ == "__main__":
    server = pgserver.get_server(
        ROOT / (".pg-test-" + uuid4().hex), cleanup_mode="delete"
    )
    try:
        verify(server.get_uri())
    finally:
        server.cleanup()
