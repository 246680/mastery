"""Regression coverage for the feedback release using a disposable PostgreSQL."""

import os
from datetime import UTC, datetime, timedelta
from unittest.mock import patch
from uuid import uuid4

import pgserver
import psycopg
from fastapi.testclient import TestClient
from psycopg.types.json import Jsonb

import courses
from main import ROOT, create_app
from verify import call, student
from verify_courses import fake


def legacy(url):
    # Seed a version 016 snapshot where the starter and a custom task shared an ID.
    with psycopg.connect(url) as db:
        db.execute("CREATE TABLE schema_version (name text PRIMARY KEY)")
        for path in sorted((ROOT / "migrations").glob("*.sql")):
            if path.name.startswith("017"):
                break
            db.execute(path.read_text(encoding="utf8"))
            db.execute("INSERT INTO schema_version VALUES (%s)", (path.name,))
        db.execute(
            "INSERT INTO account(id,username,salt,password_hash) VALUES ('old','old','','')"
        )
        db.execute("INSERT INTO goal VALUES ('eng','old','宿舍评比',20)")
        db.execute("INSERT INTO study_session(id,goal_id) VALUES ('old-session','eng')")
        state = {"profile": {"goal": "宿舍评比"}, "stage": "map", "version": 1}
        db.execute("INSERT INTO course VALUES ('eng',%s,now())", (Jsonb(state),))
        db.execute(
            "INSERT INTO course_turn VALUES ('eng',1,'start','宿舍评比','规划','goal',now())"
        )
        db.execute(
            "INSERT INTO source(owner,goal_id,name,digest,content) VALUES ('old','eng','file.xlsx','dummy','')"
        )


def test(url):
    legacy(url)
    now = datetime(2026, 1, 2, tzinfo=UTC)
    client = TestClient(
        create_app(url, clock=lambda: now), base_url="http://testserver/api/v1/"
    )
    with psycopg.connect(url) as db:
        assert (
            db.execute(
                "SELECT c.goal_id FROM course c JOIN source s USING(goal_id)"
            ).fetchone()[0]
            != "eng"
        )
        assert not db.execute(
            "SELECT 1 FROM learner_activity WHERE owner='old'"
        ).fetchone()
    valid = {"username": "sample", "password": uuid4().hex}
    for password in (" " * 8, "1234567  ", "1" * 257):
        call(
            client,
            "auth/register",
            body=dict(valid, password=password),
            status=422,
            error="PASSWORD_POLICY",
        )
    call(client, "auth/register", body=dict(valid, username="a" * 65), status=422)
    with patch.dict(os.environ, {"MASTERY_INVITE": "sample"}):
        call(client, "auth/register", body=valid, status=403)
        assert (
            client.post(
                "auth/register", headers={"X-Invite": "a" * 129}, json=valid
            ).status_code
            == 422
        )
    call(client, "auth/register", body=valid, status=201)
    # Simulate failures against a local synthetic account with a fixed clock.
    with patch("main.password_hash", return_value=b"mismatch"):
        for i, delay in enumerate([0, 0, 0, 0, 5, 10, 20, 40, 80, 900]):
            response = client.post(
                "auth/login", json=valid, headers={"X-Device-Id": "local-test"}
            )
            assert response.status_code == (429 if delay else 401), i
            if delay:
                assert int(response.headers["Retry-After"]) == delay
                assert client.post("auth/login", json=valid).status_code == 429
                now += timedelta(seconds=delay)
    token = call(client, "auth/login", body=valid)["access_token"]
    call(
        client,
        "auth/password",
        token,
        {"current": valid["password"], "new": "1234567 "},
        status=422,
        error="PASSWORD_POLICY",
    )
    _, other, _ = student(client, "another")

    def study():
        return call(client, "study", token)

    def turn(id, action, version, value=""):
        return call(
            client,
            "courses/turns",
            token,
            {"id": id, "action": action, "version": version, "value": value},
        )

    def organize(id, version, action, target="", status=200, user=token):
        return call(
            client,
            "courses/organize",
            user,
            {"id": id, "action": action, "version": version, "target": target},
            status=status,
        )

    with patch(
        "courses._generate", side_effect=[{"text": "learner确认"}, {"text": "你确认"}]
    ):
        assert courses.text("test", {}) == "你确认"
    with patch("courses.generate", side_effect=fake):
        turn("demo", "start", 0, "Learn Excel")
        assert (
            len(study()["drafts"]) == 1
            and not study()["courses"]
            and not study()["activity"]["events"]
        )
        turn("demo", "plan", 1)
        assert not study()["activity"]["events"]
        organize("demo", 2, "delete", user=other, status=409)
        organize("demo", 2, "delete")
        assert not study()["drafts"]
        organize("demo", 3, "restore")
        turn("demo", "confirm", 4, "practice")
        assert study()["activity"]["events"] == 1
        for version, msg in enumerate(["我不知道你可以告诉我吗", "怎么做"], 5):
            turn("demo", "answer", version, msg)
            c = study()["courses"][0]
            assert (
                c["stage"] == "coach"
                and c["messages"][-1]["action"] == "ask"
                and not c["errors"]
            )
        turn("demo", "summary", 7)
        assert "样本不足" in study()["courses"][0]["messages"][-1]["reply"]
        turn("demo", "answer", 8, "no")
        turn("demo", "answer", 9, "yes")
        turn("demo", "summary", 10)
        result = study()["courses"][0]["messages"][-1]["reply"]
        assert (
            "第9轮" in result
            and "需补强" in result
            and "第10轮" in result
            and "达标" in result
        )
        turn("second", "start", 0, "Excel")
        turn("second", "confirm", 1, "practice")
        organize("second", 2, "merge", "demo")
        assert (
            len(study()["courses"]) == 1
            and study()["shelved"][0]["merged_into"] == "demo"
        )
        organize("demo", 11, "delete", status=422)
        organize("second", 3, "restore")
        organize("demo", 11, "archive")
        organize("demo", 12, "restore")
        assert len(study()["courses"]) == 2
        plan = fake("5至7", {})
        plan["blueprint"]["outcome"] = "行数不少于1000"
        plan["modules"][0]["evidence"] = "至少1000行"
        with patch(
            "courses.generate",
            side_effect=[{"goal": "Excel", "brief": "不少于1000行"}, plan],
        ):
            turn("limits", "start", 0, "一份虚拟数据")
        entry = study()["drafts"][0]
        assert (
            "1000"
            not in entry["profile"]["brief"]
            + entry["blueprint"]["outcome"]
            + entry["modules"][0]["evidence"]
        )
        assert len(entry["suggestions"]) == 2
        call(
            client,
            "courses/turns",
            token,
            {
                "id": "child",
                "action": "start",
                "version": 0,
                "value": "Excel",
                "merge_into": "demo",
            },
        )
        assert study()["shelved"][0]["merged_into"] == "demo"
        turn("repeat1", "start", 0, "重复实验")
        turn("repeat2", "start", 0, "重复实验")
        turn("repeat2", "confirm", 1, "practice")
        assert any(
            r["id"] == "repeat1" and r["merged_into"] == "repeat2"
            for r in study()["shelved"]
        )
    print(
        "PASS upgrade, draft isolation, recovery, merge, grounded summary, help, grading, constraints and auth"
    )


if __name__ == "__main__":
    server = pgserver.get_server(
        ROOT / (".pg-test-" + uuid4().hex), cleanup_mode="delete"
    )
    try:
        test(server.get_uri())
    finally:
        server.cleanup()
