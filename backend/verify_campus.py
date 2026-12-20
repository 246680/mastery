"""B04 acceptance with an isolated PostgreSQL cluster."""

from uuid import uuid4

import campus
import jsonschema
import pgserver
import psycopg
from advisor import Models
from fastapi.testclient import TestClient
from main import ROOT, create_app
from verify import spec, student

SAMPLES = [
    "Dear volunteers, our event has moved from Wednesday to Friday. The venue remains unchanged. Please confirm whether you can attend before Thursday.",
    "Hello volunteers, the event moved from Wednesday to Friday at the same venue. This may effect your plans. Please reply.",
    "Dear team, we will meet on Friday instead of Wednesday. We will use the original room. Kindly RSVP by Wednesday evening.",
]
FINAL = "Dear volunteers, we moved from Wednesday to Friday at the same venue. This may affect your plans. Please call me before Thursday to confirm whether you can attend."


def verify(url):
    def connect():
        return TestClient(
            create_app(url, models=Models([])), base_url="http://testserver/api/v1/"
        )

    path = "cases/campus/submissions"

    def run_sample(i, sample):
        client = connect()
        owner, token, _ = student(client, f"writer{i}")
        headers = {"Authorization": "Bearer " + token}

        def study():
            return client.get("study", headers=headers).json()

        def send(action, text="", status=200, **extra):
            payload = dict(
                version=study()["campus"]["version"], action=action, text=text, **extra
            )
            h = {**headers, "Idempotency-Key": uuid4().hex}

            def post():
                return client.post(path, json=payload, headers=h)

            r = post()
            assert r.status_code == status, r.text
            if status == 200:
                state = r.json()
                jsonschema.validate(state, spec["components"]["schemas"]["Campus"])
                assert state == study()["campus"] == post().json()
                payload["text"] = "Changed for conflict test"
                assert post().status_code == 409
                return state

        before = study()
        assert before["campus"]["editions"] == [] and not before["campus"]["dialogue"]
        send("hint", status=422)
        send("draft", "too short", 422)
        send("reply", "premature", 422)
        draft = send("draft", sample)
        assert "notes" not in draft["editions"][0] and campus.CHANGE not in str(draft)
        assert draft["dialogue"] == [
            {"question": campus.FACTS["deadline"][1] if i == 1 else campus.PROBE}
        ]
        send("revise", FINAL, 422)
        second = send("reply", "I will confirm before Thursday.")
        assert second["dialogue"][-1]["question"] == campus.OFFLINE
        if i == 1:
            client = connect()
            assert study()["campus"] == second
        send("hint")
        send("hint", status=422)
        assert send("reply", "I will call.")["stage"] == "revise"
        send("revise", sample, 422)
        review = send("revise", FINAL)
        first, last = review["editions"]
        assert first["text"] == sample and last["text"] == FINAL and review["hint"]
        assert all(n["met"] for n in last["notes"])
        assert [n["met"] for n in first["notes"][:4]] == [True, True, i != 1, i != 1]
        for edition in review["editions"]:
            assert all(
                n["quote"] in edition["text"] and (n["quote"] or not n["met"])
                for n in edition["notes"]
            )
            print(
                "quotes",
                i + 1,
                sum(bool(n["quote"]) for n in edition["notes"]),
                len(edition["notes"]),
            )
            assert {n["dimension"] for n in edition["notes"]} == set(campus.DIMENSIONS)
        send("challenge", "Missing edition", 422, dimension="事实完整性", edition=9)
        disputed = send(
            "challenge",
            "Please review.",
            dimension="语言依据",
            edition=1 if i == 1 else 0,
        )
        assert disputed["challenges"][0]["edition"] == (1 if i == 1 else 2)
        end = send("revise", FINAL + " Thank you.")
        assert (
            end["editions"][:2] == review["editions"]
            and end["challenges"] == disputed["challenges"]
        )
        assert study()["english"] == before["english"]
        with psycopg.connect(url) as db:
            assert db.execute(
                "SELECT count(*) FROM case_turn WHERE owner=%s", (owner,)
            ).fetchone() == (7,)
            for table in ("attempt", "learning_event", "skill_state", "english_turn"):
                assert db.execute("SELECT count(*) FROM " + table).fetchone() == (0,)
        print("sample", i + 1, "OK", [n["met"] for n in first["notes"]])

    for i, sample in enumerate(SAMPLES):
        run_sample(i, sample)
    for sentence in ("Do not reply before Thursday.", "Don't confirm by Wednesday."):
        assert not campus.evaluate(sentence, True)[2]["met"]
    assert not campus.evaluate(FINAL.replace("call me", "email me"), True)[-1]["met"]
    assert not campus.evaluate(
        FINAL.replace("before Thursday", "by Thursday afternoon"), True
    )[2]["met"]
    assert not campus.evaluate(
        FINAL.replace("from Wednesday to Friday", "on Wednesday instead of Friday"),
        True,
    )[0]["met"]
    assert not campus.evaluate(FINAL.replace("before Thursday", "on Thursday"), True)[
        2
    ]["met"]


if __name__ == "__main__":
    server = pgserver.get_server(
        ROOT / (".pg-test-" + uuid4().hex), cleanup_mode="delete"
    )
    try:
        verify(server.get_uri())
        print("B04 OK")
    finally:
        server.cleanup()
