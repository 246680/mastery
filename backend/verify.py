"""Run the P03 acceptance path against disposable PostgreSQL and real HTTP."""

import subprocess
import sys
import time
from concurrent.futures import ThreadPoolExecutor
from contextlib import contextmanager
from datetime import UTC, datetime
from pathlib import Path
from uuid import uuid4

import httpx
import jsonschema
import pgserver
import psycopg
import uvicorn
import yaml
from main import ROOT, create_app

spec = yaml.safe_load((ROOT.parent / "docs/openapi.yaml").read_text(encoding="utf8"))


@contextmanager
def service(url, second):
    process = subprocess.Popen(
        [sys.executable, str(Path(__file__).resolve()), url, str(second)],
        stdout=subprocess.PIPE,
        text=True,
    )
    try:
        port = process.stdout.readline().strip()
        assert port.isdigit(), port
        with httpx.Client(
            base_url=f"http://127.0.0.1:{port}/api/v1/", trust_env=False, timeout=20
        ) as client:
            for _ in range(100):
                try:
                    if client.get("reviews/due").status_code == 401:
                        break
                except httpx.ConnectError:
                    pass
                time.sleep(0.1)
            else:
                raise RuntimeError("Server failed to start")
            yield client
    finally:
        process.terminate()
        process.wait(timeout=10)
        process.stdout.close()


def call(
    client, path, token=None, body=None, schema=None, status=200, key=None, error=None
):
    headers = {}
    if token:
        headers["Authorization"] = "Bearer " + token
    if body is not None:
        headers["Idempotency-Key"] = key or uuid4().hex
        response = client.post(path, headers=headers, json=body)
    else:
        response = client.get(path, headers=headers)
    assert response.status_code == status, (
        path,
        response.status_code,
        response.text[:200],
    )
    data = response.json()
    if error:
        assert data["code"] == error, data
        schema = "Problem"
    if schema:
        validator = jsonschema.Draft202012Validator(
            {
                "components": spec["components"],
                "$ref": "#/components/schemas/" + schema,
            },
            format_checker=jsonschema.FormatChecker(),
        )
        validator.validate(data)
    return data


def student(client, name):
    credentials = {"username": name, "password": uuid4().hex}
    user = call(client, "auth/register", body=credentials, schema="Account", status=201)
    token = call(client, "auth/login", body=credentials, schema="Login")["access_token"]
    goal = call(
        client, "goals", token, {"title": "改期通知", "daily_minutes": 20}, "Goal", 201
    )
    session = call(
        client,
        "sessions",
        token,
        {"goal_id": goal["goal_id"], "mode": "practice"},
        "Session",
        201,
    )
    return user["user_id"], token, "sessions/" + session["session_id"]


def answer(question, option):
    return {
        "attempt_token": question["attempt_token"],
        "expected_version": question["version"],
        "option_id": option,
    }


def verify(url):
    with psycopg.connect(url, autocommit=True) as db:
        assert db.execute("SELECT to_regclass('account')").fetchone()[0] is None
        print("Empty PostgreSQL", db.info.server_version)
        with service(url, 0) as client:
            owner, a, sa = student(client, "A")
            _, b, sb = student(client, "B")
            for path in [sa, sa + "/next"]:
                call(client, path, b, status=404, error="NOT_FOUND")
            q1 = call(client, sa + "/next", a, schema="Question")
            assert call(client, sa + "/next", a) == q1
            call(client, "attempts", b, answer(q1, "1"), status=404, error="NOT_FOUND")
            call(client, "attempts", a, answer(q1, "1"), "Feedback", 201)
            q2 = call(client, sa + "/next", a, schema="Question")
            assert q2["version"] == 2 and q2["item_version_id"] == "q2-v1"
            wrong = answer(q2, "2")

            # Fail the final receipt insert after all domain writes.
            db.execute(
                "ALTER TABLE receipt ADD CONSTRAINT fail_final CHECK (key <> 'fail-final')"
            )
            failed = client.post(
                "attempts",
                json=wrong,
                headers={
                    "Authorization": "Bearer " + a,
                    "Idempotency-Key": "fail-final",
                },
            )
            assert failed.status_code == 500
            db.execute("ALTER TABLE receipt DROP CONSTRAINT fail_final")
            assert call(client, sa + "/next", a) == q2
            for table, n in [
                ("attempt", 1),
                ("learning_event", 1),
                ("skill_state", 1),
                ("card", 0),
                ("review_state", 0),
            ]:
                assert db.execute(f"SELECT count(*) FROM {table}").fetchone()[0] == n
            print("Rollback OK")

            def send(_):
                return call(client, "attempts", a, wrong, "Feedback", 201, "send-A2")

            with ThreadPoolExecutor(max_workers=10) as pool:
                responses = list(pool.map(send, range(10)))
            result = responses[0]
            assert all(r == result for r in responses)
            assert not result["correct"] and result["submitted_text"] == "effect"
            assert result["due_at"] == "2026-01-01T09:10:00Z"
            aid = result["attempt_id"]
            counts = db.execute(
                """
                SELECT (SELECT count(*) FROM attempt WHERE token=%s),
                       (SELECT count(*) FROM learning_event WHERE owner=%s AND kind='wrong'),
                       (SELECT count(*) FROM review_state WHERE owner=%s),
                       (SELECT samples FROM skill_state WHERE owner=%s AND skill='context_choice')
                """,
                (q2["attempt_token"], owner, owner, owner),
            ).fetchone()
            assert counts == (1, 1, 1, 1), counts
            print("10 concurrent POSTs: attempt, wrong event, due item, sample", counts)
            call(
                client,
                "attempts",
                a,
                answer(q2, "1"),
                status=409,
                key="send-A2",
                error="KEY_REUSED",
            )
            call(client, "attempts", a, wrong, status=409, error="ALREADY_SUBMITTED")
            call(client, "attempts/" + aid, b, status=404, error="NOT_FOUND")
            first = call(client, sb + "/next", b)
            call(client, "attempts", b, answer(first, "1"), status=201)
            second = call(client, sb + "/next", b)
            hinted = call(
                client,
                sb + "/hints",
                b,
                {"attempt_token": second["attempt_token"], "expected_version": 2},
                "Question",
            )
            call(
                client,
                "attempts",
                b,
                answer(second, "1"),
                status=409,
                error="STALE_VERSION",
            )
            assisted = call(
                client, "attempts", b, answer(hinted, "1"), "Feedback", 201, "send-A2"
            )
            assert assisted["credit"] == "assisted" and assisted["correct"]
            print("Account isolation, stale version and hint credit OK")
        with service(url, 599) as client:
            assert call(client, "reviews/due", a, schema="Queue")["items"] == []
            assert (
                call(client, "attempts", a, wrong, "Feedback", 201, "send-A2") == result
            )
            assert call(client, sa, a, schema="Session")["last_attempt_id"] == aid
        with service(url, 600) as client:
            assert call(client, "attempts/" + aid, a, schema="Feedback") == result
            assert not call(client, "reviews/due", b)["items"]
            (card,) = call(client, "reviews/due", a, schema="Queue")["items"]
            assert card["source_attempt_id"] == aid
            body = {
                "mode": "review",
                "goal_id": card["goal_id"],
                "card_id": card["card_id"],
            }
            call(client, "sessions", b, body, status=404, error="NOT_FOUND")
            session = call(client, "sessions", a, body, "Session", 201)
            review = call(
                client,
                "sessions/" + session["session_id"] + "/next",
                a,
                schema="Question",
            )
            again = call(client, "attempts", a, answer(review, "1"), "Feedback", 201)
            assert (
                again["credit"] == "practice_only"
                and again["due_at"] == "2026-01-02T09:10:00Z"
            )
            assert not call(client, "reviews/due", a)["items"]
            print("Restart x2, due boundary 599/600s, review OK")


if __name__ == "__main__":
    if len(sys.argv) == 3:
        import socket
        from datetime import timedelta

        now = datetime(2026, 1, 1, 9, tzinfo=UTC) + timedelta(seconds=int(sys.argv[2]))
        app = create_app(sys.argv[1], clock=lambda: now)
        with socket.socket() as sock:
            sock.bind(("127.0.0.1", 0))
            print(sock.getsockname()[1], flush=True)
            uvicorn.Server(uvicorn.Config(app, log_level="critical")).run(
                sockets=[sock]
            )
    else:
        server = pgserver.get_server(
            ROOT / (".pg-test-" + uuid4().hex), cleanup_mode="delete"
        )
        try:
            verify(server.get_uri())
        finally:
            server.cleanup()
