"""Only run against the disposable P13 rehearsal projects, never a user database."""

import base64
import json
import sys
import time
from pathlib import Path
from uuid import uuid4

import httpx

root = Path(__file__).resolve().parents[1]
proof = root / "deploy/local/expected.json"
port = int(sys.argv[1])
assert port in (18013, 18014, 18015, 18016)
client = httpx.Client(
    base_url=f"http://127.0.0.1:{port}/api/v1/", trust_env=False, timeout=60
)


def call(path, body=None):
    r = (
        client.get(path)
        if body is None
        else client.post(path, json=body, headers={"Idempotency-Key": uuid4().hex})
    )
    r.raise_for_status()
    return r.json()


client.headers["Authorization"] = (
    "Bearer "
    + call("auth/login", {"username": "studentA", "password": "local-test-1234"})[
        "access_token"
    ]
)
study = call("study")
goal = call("sessions/" + study["session_id"])["goal_id"]
if sys.argv[2] in ("seed", "worker"):
    sample = "Guide.txt" if sys.argv[2] == "seed" else "Note.txt"
    path = root / ("docs/P11/sample" if sample == "Guide.txt" else "docs/P09") / sample
    ref = call(
        "sources",
        {
            "action": "upload",
            "goal_id": goal,
            "name": sample,
            "data": base64.b64encode(path.read_bytes()).decode(),
        },
    )
    for _ in range(90):
        row = next(x for x in call("sources")["items"] if x["id"] == ref["id"])
        if row["state"] == "ready":
            break
        assert row["state"] != "failed", row["error"]
        time.sleep(1)
    else:
        raise TimeoutError
    print(sample, "indexed")
    if sys.argv[2] == "seed":
        sys.exit(0)
source = next(x for x in call("sources")["items"] if x["name"] == "Guide.txt")
ref = {"id": source["id"], "version": source["version"]}
hit = call(
    "sources/search", {"sources": [ref], "question": "Where is orientation held?"}
)["hits"][0]
pos = hit["position"]
line = next(
    x
    for x in call(f"sources/{ref['id']}/{ref['version']}/{pos}")["lines"]
    if x["position"] == pos
)
assert line["body"] == hit["body"] == "The orientation meeting takes place in Room 305."
mistake = study["mistakes"][0]
feedback = mistake["feedback"]
assert feedback["submitted_text"] == "effect" and not feedback["correct"]
record = {
    "attempt": feedback["attempt_id"],
    "answer": feedback["submitted_text"],
    "due": mistake["due_at"],
    "source": ref,
    "line": line,
}
if sys.argv[2] == "worker":
    proof.write_text(json.dumps(record), encoding="utf8")
    print("Saved reference", mistake["due_at"], line["paragraph"])
else:
    assert record == json.loads(proof.read_text(encoding="utf8"))
    print(
        "Verified same attempt, answer, due_at and source/version/position/text",
        mistake["due_at"],
        line["paragraph"],
    )
