"""B01 regression with disposable PostgreSQL and a local model endpoint."""

import json
import os
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from threading import Thread
from typing import ClassVar
from unittest.mock import patch
from uuid import uuid4

import httpx
import pgserver
from advisor import Models, fallback
from fastapi.testclient import TestClient
from main import ROOT, create_app
from verify import student


class ModelStub(BaseHTTPRequestHandler):
    calls: ClassVar[list[str]] = []

    def do_POST(self):
        assert self.path == "/v1/chat/completions"
        request = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        model = request["model"]
        self.calls.append(model)
        plan = fallback({"minutes": 20}).model_dump()
        if model == "bad":
            plan["modules"][0]["prerequisite"] = 1
        else:
            plan["modules"][0]["title"] = "识别延期信号"
        self.send_response(200)
        self.end_headers()
        self.wfile.write(
            json.dumps(
                {"choices": [{"message": {"content": json.dumps(plan)}}]}
            ).encode()
        )


def verify(url, port):
    os.environ["NO_PROXY"] = "127.0.0.1,localhost"
    os.environ["TEST_COACH_KEY"] = "local-only"

    def provider(name):
        return {
            "base_url": f"http://127.0.0.1:{port}/v1",
            "model": name,
            "key_env": "TEST_COACH_KEY",
        }

    models = Models([provider("bad"), provider("ok")])
    with patch("advisor.httpx.post", side_effect=httpx.ReadTimeout("test")) as post:
        plan, name = models.plan({"minutes": 10})
        assert (
            "本地规划" in name
            and post.call_count == 2
            and max(m.minutes for m in plan.modules) <= 10
        )
    client = TestClient(
        create_app(url, models=models), base_url="http://testserver/api/v1/"
    )
    _, token, _ = student(client, "planner")
    _, other, _ = student(client, "other")
    headers = {"Authorization": "Bearer " + token}

    def snapshot():
        return client.get("study", headers=headers).json()["advisor"]

    def send(body, key, cursor=""):
        r = client.post(
            "advisor/turns",
            json=body,
            headers={**headers, "Idempotency-Key": key, "Last-Event-ID": cursor},
        )
        assert r.headers["content-type"].startswith("text/event-stream"), r.text
        return r.text.strip().split("\n\n")

    def turn(action, value="", **kwargs):
        state = snapshot()
        data = {"action": action, "value": value, "version": state["version"], **kwargs}
        key = uuid4().hex
        events = send(data, key)
        assert "event: committed" in events[-1], events[-1]
        assert send(data, key, events[0].splitlines()[0][4:]) == events[1:]
        result = snapshot()
        assert result["version"] == state["version"] + 1
        if result["field"]:
            assert result["question"].count("？") == 1
        return result

    turn("answer", "写英文邮件")
    turn("skip")
    turn("answer", "20")
    turn("answer", "工作日")
    state = turn("answer", "changes")
    assert state["source"] == "ok" and ModelStub.calls == ["bad", "ok"], (
        state["source"],
        ModelStub.calls,
    )
    assert not state["active"] and len(state["draft"]) == 6
    assert (
        client.get("study", headers={"Authorization": "Bearer " + other}).json()[
            "advisor"
        ]["version"]
        == 0
    )
    invalid = dict(state["draft"][0], prerequisite=1)
    error = send({"action": "edit", "version": 5, "module": invalid}, uuid4().hex)
    assert "event: error" in error[-1] and snapshot()["version"] == 5
    turn("confirm")
    a = turn("complete")
    b = turn("budget", "10")
    assert b["active"] == a["active"] and all(
        m["minutes"] <= 10 for m in b["draft"][1:]
    )
    c = turn("confirm")
    assert (
        c["plan_version"] == 2
        and c["completed"] == [0]
        and c["active"][0] == a["active"][0]
    )
    for role in ["导师", "考官", "案例"]:
        assert turn("role", role)["role"] == role
    assert turn("revise", "level")["field"] == "level"
    models.providers = [provider("bad")]
    state = turn("answer", "能认词")
    assert "本地规划" in state["source"] and len(ModelStub.calls) == 4
    print(
        "PASS: one question, skip/revise, SSE resume, isolation, invalid map, model switch, fallback, 20->10, roles"
    )


if __name__ == "__main__":
    server = pgserver.get_server(
        ROOT / (".pg-test-" + uuid4().hex), cleanup_mode="delete"
    )
    try:
        with ThreadingHTTPServer(("127.0.0.1", 0), ModelStub) as stub:
            Thread(target=stub.serve_forever, daemon=True).start()
            try:
                verify(server.get_uri(), stub.server_port)
            finally:
                stub.shutdown()
    finally:
        server.cleanup()
