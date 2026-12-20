"""C03 map revisions on real P09 passages."""

import base64
from datetime import UTC, datetime
from uuid import uuid4

import jsonschema
import library
import pgserver
import psycopg
from advisor import MapData
from fastapi.testclient import TestClient
from main import ROOT, create_app
from verify import spec, student


def verify(url):
    modules = [
        {
            "title": str(i),
            "purpose": "learn",
            "prerequisite": i,
            "minutes": 5,
            "task": "write",
            "pitfall": "scope",
            "evidence": "draft",
        }
        for i in range(5)
    ]
    modules[2]["extra_prerequisites"] = [1]
    plan = MapData(modules=modules)
    assert plan.model_dump()["modules"][2]["extra_prerequisites"] == [1]
    for invalid in ([2], [3], [1, 1]):
        modules[2]["extra_prerequisites"] = invalid
        try:
            MapData(modules=modules)
        except ValueError:
            continue
        raise AssertionError("invalid dependency accepted")
    # No ASGI lifespan: run the real material indexer explicitly.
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
        if status < 300 and path.startswith("maps"):
            schema = spec["paths"][
                "/maps" if body is not None else "/maps/{id}/{version}/{kind}"
            ]["post" if body is not None else "get"]["responses"][str(status)][
                "content"
            ]["application/json"]["schema"]
            jsonschema.validate(r.json(), {**schema, "components": spec["components"]})
        if body is not None and status < 300:
            assert client.post(path, headers=h, json=body).json() == r.json()
        return r.json()

    goal = call(session)["goal_id"]
    text = "Chapter 1\nUse effect as a noun for a result.\nChapter 2\nA second topic."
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
    path = f"maps/{ref['id']}/1/recall"

    def write(action, rev, text="", status=200, kind="recall", token=a):
        return call(
            "maps",
            {**ref, "action": action, "revision": rev, "kind": kind, "text": text},
            token,
            status,
        )

    assert not call(path)["nodes"]
    call(path, token=b, status=409)
    write("start", 0, "effect 永远是名词", 409, token=b)
    write("start", 0, "", 422)
    write(
        "start",
        0,
        "effect 永远是名词\n未涉及的内容\neffect is not always a noun\neffect 并不总是名词",
    )
    draft = call(path)
    assert "当前语境" in draft["nodes"][0]["tip"]
    assert all(
        "超出" not in row["tip"] and row["position"] == 1 for row in draft["nodes"][2:]
    )
    assert draft["nodes"][0]["position"] == 1 and draft["nodes"][1]["position"] is None
    write("accept", 1)
    write("edit", 1, "old", 409)
    write("edit", 2, "new")
    assert call(path)["nodes"][0]["title"] == "new"
    write("undo", 3)
    assert "本段语境" in call(path)["nodes"][0]["title"]
    write("undo", 4)
    assert call(path)["nodes"] == draft["original"] == call(path)["original"]
    write("undo", 5, status=409)
    write("start", 0, kind="auto")
    assert len(call(path.replace("recall", "auto"))["nodes"]) == 4
    call(
        "sources",
        {
            **ref,
            "action": "replace",
            "name": "new.txt",
            "data": base64.b64encode(b"New document").decode(),
        },
    )
    call(path, status=409)
    with psycopg.connect(url) as db:
        assert db.execute("SELECT count(*) FROM map_revision").fetchone()[0] == 0
    print(
        "C03 original, edit, accept, undo, isolation, replay, stale and replacement OK"
    )


if __name__ == "__main__":
    server = pgserver.get_server(
        ROOT / (".pg-test-" + uuid4().hex), cleanup_mode="delete"
    )
    try:
        verify(server.get_uri())
    finally:
        server.cleanup()
