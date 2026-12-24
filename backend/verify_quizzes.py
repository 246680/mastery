"""C02 isolated verification. Model calls are real except explicit failure injection."""

import base64
import os
import subprocess
import sys
from datetime import UTC, datetime, timedelta
from uuid import uuid4

import jsonschema
import pgserver
import psycopg
from fastapi.testclient import TestClient
from psycopg.rows import dict_row

import library
import quizzes
from main import ROOT, create_app
from verify import spec, student


class Timeout:
    def generate(self, _):
        raise TimeoutError


def verify(url):
    # No ASGI lifespan: drive both real workers directly for deterministic lease tests.
    now = datetime.now(UTC)
    client = TestClient(
        create_app(url, clock=lambda: now), base_url="http://testserver/api/v1/"
    )
    _, a, session = student(client, "reader")
    _, b, _ = student(client, "other")

    def call(path, body=None, token=a, status=200):
        h = {"Authorization": "Bearer " + token, "Idempotency-Key": uuid4().hex}
        r = (
            client.get(path, headers=h)
            if body is None
            else client.post(path, headers=h, json=body)
        )
        assert r.status_code == status, r.text
        if status < 300 and path.startswith("quiz-"):
            schema = spec["paths"]["/" + path]["post" if body is not None else "get"][
                "responses"
            ][str(status)]["content"]["application/json"]["schema"]
            jsonschema.validate(r.json(), {**schema, "components": spec["components"]})
        if body is not None and status < 300:
            assert client.post(path, headers=h, json=body).json() == r.json()
        return r.json()

    goal = call(session)["goal_id"]
    text = "The orientation meeting takes place in Room 305."
    ref = call(
        "sources",
        {
            "goal_id": goal,
            "name": "Sample.txt",
            "action": "upload",
            "data": base64.b64encode(text.encode()).decode(),
        },
    )
    assert library.work(url)
    cmd = {
        "source_id": ref["id"],
        "position": 0,
        "version": 1,
        "difficulty": "basic",
        "skill": "detail",
    }
    call("quiz-jobs", cmd, b, 409)
    job = call("quiz-jobs", cmd, status=202)
    assert call("quiz-jobs", cmd, status=202) == job
    assert quizzes.work(url)
    assert call("quiz-jobs")["next"] is None
    with psycopg.connect(url, row_factory=dict_row, autocommit=True) as db:
        row = db.execute("SELECT * FROM quiz_job").fetchone()
        assert row["state"] == "review", row
        drafts = db.execute("SELECT * FROM quiz_draft").fetchall()
        assert len(drafts) == 1, drafts
        draft = drafts[0]
        print(
            "Real draft",
            draft["prompt"],
            draft["choices"],
            draft["answer"],
            row["elapsed_ms"],
            row["tokens"],
            flush=True,
        )
        assert draft["prompt"] == "Where does the orientation meeting take place?"
        assert (
            draft["choices"] == ["Room 305", "Room 306", "Room 307", "Room 308"]
            and draft["answer"] == 0
        )
        assert draft["evidence"] == text
        for invalid in [
            {"evidence": ""},
            {"choices": ["305", "305", "306", "307"]},
            {"choices": ["Room 301", "Room 302", "Room 303", "Room 304"]},
            {"choices": ["Room 305", "305", "Room 306", "Room 307"]},
            {"choices": ["Room 30", "Room 306", "Room 307", "Room 308"]},
        ]:
            try:
                quizzes.check({**draft, "correct_choice_index": 0, **invalid}, text)
            except ValueError:
                continue
            raise AssertionError

        def operator(*args):
            return subprocess.check_output(
                [sys.executable, str(ROOT / "review_quiz.py"), *args],
                env={**os.environ, "DATABASE_URL": url, "PYTHONIOENCODING": "utf-8"},
                encoding="utf8",
            )

        assert draft["id"] in operator("list")
        operator(
            "approve",
            draft["id"],
            "--verified-unique",
            "--reviewer",
            "project-owner (P10 sample only)",
            "--reason",
            "Confirmed unique answer A Room 305 against the exact quoted source in this session",
        )
        question = call("quiz-jobs")["next"]
        assert not any(question[k] for k in ("solution", "reason", "evidence"))
        assert call("quiz-jobs", token=b) == {
            "jobs": [],
            "available": 0,
            "next": None,
            "history": [],
        }
        attempt = {"item": question["item"], "picked": 1}
        call("quiz-attempts", attempt, b, 409)
        call("quiz-jobs", {**cmd, "difficulty": "advanced"}, status=202)
        assert quizzes.work(url, Timeout()) and quizzes.work(url, Timeout())
        assert not quizzes.work(url, Timeout())
        pool = call("quiz-jobs")
        assert pool["next"] == question and pool["jobs"][0]["error"] == "timeout"
        call("quiz-attempts", attempt)
        call("quiz-attempts", attempt, status=409)
        feedback = call("quiz-jobs")["history"][0]
        assert not feedback["correct"] and feedback["evidence"] == text
        assert len(call("study")["memory"]) == 1
        card = call("study")["memory"][0]
        rating = {"action": "known", "version": card["version"], "id": card["id"]}
        now += timedelta(seconds=599)
        call("reviews", rating, status=409)
        now += timedelta(seconds=1)
        call("reviews", rating)
        after = call("study")["memory"][0]
        assert after["level"] == 1 and datetime.fromisoformat(
            after["due_at"]
        ) == now + timedelta(days=1)
        with db.transaction():
            quizzes.review(
                db, draft["id"], "withdraw", "fixture-check", "withdraw regression"
            )
        assert not call("quiz-jobs")["history"] and not call("study")["memory"]
        assert db.execute("SELECT count(*) n FROM quiz_review").fetchone()["n"] == 2
        rejected = db.execute(
            "INSERT INTO quiz_draft(job,prompt,choices,answer,evidence,reason) SELECT job,prompt,choices,answer,evidence,reason FROM quiz_draft WHERE id=%s RETURNING id",
            (draft["id"],),
        ).fetchone()
        operator(
            "reject", rejected["id"], "--reviewer", "test", "--reason", "duplicate"
        )
        assert (
            db.execute(
                "SELECT status FROM quiz_draft WHERE id=%s", (rejected["id"],)
            ).fetchone()["status"]
            == "rejected"
        )
        call("quiz-attempts", attempt, status=409)
        call("sources", {"action": "delete", **ref})
        assert not db.execute("SELECT * FROM quiz_draft").fetchall()
        call("quiz-jobs", cmd, status=409)
        print(
            "C02 engineering OK: actual provider, duplicate, isolation, timeout, inventory, citation, memory, withdrawal, source invalidation"
        )


if __name__ == "__main__":
    server = pgserver.get_server(
        ROOT / (".pg-test-" + uuid4().hex), cleanup_mode="delete"
    )
    try:
        verify(server.get_uri())
    finally:
        server.cleanup()
