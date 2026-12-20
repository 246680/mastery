"""B02 / B03 against a disposable PostgreSQL instance."""

from datetime import UTC, datetime, timedelta
from uuid import uuid4

import english
import jsonschema
import lexicon
import pgserver
import psycopg
from advisor import Models
from fastapi.testclient import TestClient
from main import ROOT, create_app
from psycopg.rows import dict_row
from verify import spec, student


def verify(url):
    for clause in ("effect is not always a noun", "effect 并不总是名词"):
        assert not english.retell_check(
            clause + ". may takes the base form affect meaning influence"
        )
    assert "绝对化" in english.retell_check("effect is always a noun")
    client = TestClient(
        create_app(url, models=Models([])), base_url="http://testserver/api/v1/"
    )
    owner, token, _ = student(client, "learner")
    _, other, _ = student(client, "second")
    headers = {"Authorization": "Bearer " + token}

    def snapshot(auth=headers):
        return client.get("study", headers=auth).json()["english"]

    def turn(action, value="", status=200):
        data = {"version": snapshot()["version"], "action": action, "value": value}
        h = {**headers, "Idempotency-Key": str(uuid4())}
        response = client.post("english/turns", json=data, headers=h)
        assert response.status_code == status, response.text
        if status == 200:
            jsonschema.validate(
                response.json(), spec["components"]["schemas"]["English"]
            )
            assert response.json() == snapshot()
            assert (
                client.post("english/turns", json=data, headers=h).json()
                == response.json()
            )
        return response.json()

    def answer(value):
        return turn("answer", value)

    def retell():
        return turn("retell", "may 后面跟动词原形，affect 表示影响")

    turn("tutor")
    turn("hint", status=422)
    probe = answer("effect")
    assert not probe["scores"] and "first_correct" not in probe
    turn("hint")
    assert len(turn("hint")["hints"]) == 2
    turn("hint", status=422)
    assert answer("affect")["used_hints"] == 2
    assert turn("retell", "effect 总是名词")["stage"] == "retell"
    assert retell()["item"] == "transfer"
    turn("hint")
    assert answer("affect")["scores"][0]["score"] == 25
    turn("next")
    answer("start")
    turn("next")
    assert answer("affect")["cause"] == "meaning"
    assert turn("correct", "syntax")["next"] == "syntax_drill"
    turn("next")
    answer("change")
    turn("menu")
    turn("tutor")
    assert answer("affect")["repeat"]
    turn("explain")
    assert retell()["item"] == "context2"
    answer("effect")
    turn("next")
    answer("start")
    turn("next")
    assert answer("effect")["cause"] == "uncertain"
    turn("menu")
    turn("exam", "示例")
    assert answer("影响")["next"] == "spell"
    question = turn("next")
    assert "affect" not in str(question) and not question["options"]
    answer("efect")
    turn("next")
    assert answer("affect")["next"] == "spell_drill"
    turn("next")
    final = answer("affect")
    assert final["stage"] == "done" and final["repeat"]
    scores = {s["skill"]: s for s in final["scores"]}
    assert scores["识词"]["score"] == 100 and scores["拼写"]["score"] == 0
    assert scores["拼写"]["status"] == "证据不足"
    assert snapshot({"Authorization": "Bearer " + other})["version"] == 0
    lexicon.seed(url)
    with psycopg.connect(url, row_factory=dict_row) as db:
        rows = english.history(db, owner, "affect")
        assert english.replay(rows) == final["scores"]
        print(
            "replay", [(r["version"], r["observation"]["item"]) for r in rows], scores
        )
        print(snapshot()["books"])
        assert (
            db.execute(
                "SELECT count(*) n FROM vocabulary WHERE book='示例'"
            ).fetchone()["n"]
            == 6
        )
    turn("menu")
    turn("exam", "示例")
    turn("menu")
    turn("exam", "示例")
    answer("颜色")
    turn("next")
    assert answer(" Color ")["records"][-1]["correct"]
    turn("next")
    assert answer("colour")["stage"] == "done"
    for suffix in ("2", "3"):
        turn("menu")
        assert turn("retest")["item"] == "recognize" + suffix
        answer("影响" if suffix == "2" else "influence")
        assert turn("next")["options"] == []
        answer("affect")
        turn("next")
        end = answer("affect" if suffix == "2" else "effect")
        assert end["stage"] == "done"
    assert next(s for s in end["scores"] if s["skill"] == "识词")["status"] == "待巩固"
    assert not list(lexicon.entries([None, {"name": "a", "trans": ["", "n.", None]}]))


def check_window():
    def row(i, days, correct=True, hints=0, difficulty=1):
        return {
            "version": i,
            "at": datetime(2026, 1, 1, tzinfo=UTC) + timedelta(days=days),
            "observation": {
                "item": str(i),
                "skill": "apply",
                "correct": correct,
                "hints": hints,
                "difficulty": difficulty,
            },
        }

    events = [row(i, 0) for i in range(11)]
    assert english.replay(events)[0]["status"] == "待巩固"
    events.append(row(11, 1))
    result = english.replay(events)[0]
    assert result["status"] == "可推进" and result["events"] == list(range(2, 12))
    assert (
        english.replay([row(1, 0, False), row(2, 14, difficulty=1.4)])[0]["score"]
        == 73.7
    )


if __name__ == "__main__":
    check_window()
    server = pgserver.get_server(
        ROOT / (".pg-test-" + uuid4().hex), cleanup_mode="delete"
    )
    try:
        verify(server.get_uri())
        print("B02 B03 OK")
    finally:
        server.cleanup()
