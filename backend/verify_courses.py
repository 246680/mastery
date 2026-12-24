"""Real temporary PostgreSQL with deterministic teaching replies."""

import base64
from datetime import UTC, datetime, timedelta
from unittest.mock import patch
from uuid import uuid4

import jsonschema
import pgserver
from fastapi.testclient import TestClient

import courses
from main import ROOT, create_app
from verify import call, spec, student


def fake(instruction, ctx):
    if "课程顾问" in instruction:
        q = {
            "Learn Excel": "报表需要比较哪些指标？",
            "英语": "你最想用英语和谁交流？",
        }.get(ctx["new_input"])
        if ctx["new_input"].startswith("只看"):
            assert (
                ctx["pending_question"] == "报表需要比较哪些指标？"
                and ctx["original"] == "Learn Excel"
            )
        return {
            "goal": ctx["original"],
            "brief": ctx["new_input"],
            "question": q,
            "minutes": 10 if "十分钟" in ctx["new_input"] else None,
        }
    if "主动回忆" in instruction:
        return {"correct": ctx["submission"] == "A", "feedback": "核对"}
    if "5至7" in instruction:
        return {
            "blueprint": dict.fromkeys(
                [
                    "outcome",
                    "scope",
                    "schedule",
                    "milestones",
                    "daily",
                    "methods",
                    "resources",
                    "prerequisites",
                ],
                "具体验收",
            ),
            "references": [1] if ctx.get("materials") else [],
            "modules": [
                {
                    "title": f"任务{i}",
                    "purpose": "why",
                    "pitfall": "wrong",
                    "prerequisite": i,
                    "minutes": 10,
                    "task": "apply",
                    "evidence": "done",
                }
                for i in range(5)
            ],
        }
    if "判断回答逻辑" in instruction:
        return {
            "correct": ctx["submission"] == "yes",
            "feedback": "评价",
            "probe": "证据呢？",
        }
    if "反馈标准" in instruction or "达标标准评价" in instruction:
        if ctx["submission"] == "yes":
            return {"correct": True, "feedback": "达标"}
        return {
            "correct": False,
            "feedback": "缺少边界",
            "root": "边界",
            "card": {"question": "选择哪个？", "answer": "A", "why": "有边界"},
        }
    return {"material": "邀请信原文 Please come on Sunday.", "text": "如何验证？"}


def test(url):
    with patch(
        "courses.generate", side_effect=[{"text": "从示例中找哪一句？"}, fake("", {})]
    ) as issue:
        assert "Please come" in courses.one("引导", {}) and issue.call_count == 2
    now = datetime(2026, 1, 1, tzinfo=UTC)
    client = TestClient(
        create_app(url, clock=lambda: now), base_url="http://testserver/api/v1/"
    )
    credentials = {"username": "courseA", "password": uuid4().hex}
    call(client, "auth/register", body=credentials, status=201)

    def login():
        return call(client, "auth/login", body=credentials)["access_token"]

    a = login()
    eg = call(client, "goals", a, {"title": "英语", "daily_minutes": 20}, status=201)
    call(
        client,
        "sessions",
        a,
        {"goal_id": eg["goal_id"], "mode": "practice"},
        status=201,
    )
    _, b, _ = student(client, "courseB")

    def read(user=None):
        return call(client, "study", user or a)

    goal = uuid4().hex

    validate = jsonschema.Draft202012Validator(
        {"components": spec["components"], "$ref": "#/components/schemas/Course"}
    ).validate

    def act(action, value="", status=200, **extra):
        s = next(
            (r for r in read()["courses"] + read()["drafts"] if r["id"] == goal), {}
        )
        body = {
            "id": goal,
            "action": action,
            "version": s.get("version", 0),
            "value": value,
            **extra,
        }
        key = uuid4().hex
        call(client, "courses/turns", a, body, key=key, status=status)
        if status == 200:
            call(client, "courses/turns", a, body, key=key)
            call(client, "courses/turns", a, body, status=409)
            current = next(
                r for r in read()["courses"] + read()["drafts"] if r["id"] == goal
            )
            validate(current)
            return current

    with patch("courses.generate", side_effect=fake):
        for track in ["practice", "recall"]:
            goal = uuid4().hex
            act("start", "Learn Excel")
            assert act("ask", "pivot?")["prompt"] == "报表需要比较哪些指标？"
            with patch("courses.generate", side_effect=courses.Unavailable):
                act("answer", "只看销售额，每晚能练十分钟", 503)
            plan = act("answer", "只看销售额，每晚能练十分钟")
            assert len(plan["modules"]) == 5 and plan["profile"]["minutes"] == 10
            assert act("plan")["stage"] == "map"
            act("edit", "new task", index=1)
            act("confirm", track)
            assert act("answer", "no")["prompt"] == "证据呢？"
            act("hint")
            act("hint")
            act("hint", status=422)
            assert act("answer", "yes")["stage"] == "retell"
            act("answer", "yes")
            act("answer", "bad")
            act("notes", "wrong")
            r = act("answer", "yes")
            if track == "practice":
                assert r["stage"] == "case"
                act("answer", "yes")
                act("answer", "yes")
                r = act("answer", "yes")
            assert r["index"] == 1 and r["stage"] == "coach"
            assert act("summary")["stage"] == "coach"
            assert not read(b)["courses"]
            call(
                client,
                "courses/turns",
                b,
                {"id": goal, "action": "answer", "version": 1, "value": "x"},
                status=409,
            )
        assert len(read()["courses"]) == 2
        cards = read()["memory"]
        assert len(cards) == 2 and len({x["goal_id"] for x in cards}) == 2
        assert not read(b)["memory"]
        assert (
            len(call(client, "cards/export?goal_id=" + goal, a)["tsv"].splitlines())
            == 1
        )
        now += timedelta(minutes=10)
        for k in range(2):
            card = next(x for x in read()["memory"] if x["goal_id"] == goal)
            call(
                client,
                "reviews",
                a,
                {"action": "forgot", "id": card["id"], "version": card["version"]},
            )
            now += timedelta(minutes=10)

        def review(action, value=""):
            card = next(x for x in read()["memory"] if x["goal_id"] == goal)
            call(
                client,
                "reviews",
                a,
                {
                    "action": action,
                    "id": card["id"],
                    "version": card["version"],
                    "value": value,
                },
            )
            return next(x for x in read()["memory"] if x["id"] == card["id"])

        assert act("revisit", index=0)["stage"] == "coach"
        assert review("learn")["phase"] == "test"
        assert review("check", "B")["phase"] == "learn"
        review("learn")
        assert review("check", "A")["level"] == 1
        now += timedelta(days=1)
        a = login()
        assert review("check", "A")["level"] == 2
        act("answer", "yes")
        act("answer", "yes")
        act("answer", "no")
        assert act("answer", "no")["stage"] == "repair"
        act("hint")
        assert act("answer", "yes")["stage"] == "repair"
        assert act("answer", "yes")["index"] == 2
        for _ in range(3):
            for _turn in range(4):
                result = act("answer", "yes")
        assert result["stage"] == "done" and result["index"] == 5
        assert act("ask", "what did I learn?")["stage"] == "done"
        act("answer", "no", 422)
        goal = uuid4().hex
        with patch(
            "courses.generate",
            return_value={
                "goal": "英语会话",
                "brief": "方向待确认",
                "question": "你最想用英语和谁交流？",
            },
        ):
            initial = act("start", "英语")
            assert (
                initial["profile"]["goal"] == "英语"
                and initial["prompt"] == "你最想用英语和谁交流？"
            )
        with patch(
            "courses.generate", side_effect=[{"modules": []}, fake("5至7", {})]
        ) as retry:
            assert act("plan")["stage"] == "map" and retry.call_count == 2
        goal = uuid4().hex
        assert (
            act("start", "独立写英文邀请信，初学者，周末练一次。直接规划")["stage"]
            == "map"
        )
        goal = uuid4().hex
        assert act("start", "英语")["stage"] == "interview"
        with patch(
            "courses.generate",
            return_value={
                "goal": "英语",
                "brief": "英语",
                "question": "你最想用英语和谁交流？",
            },
        ):
            act("answer", "和国外同事", 503)
        assert act("answer", "和国外同事")["stage"] == "map"
        goal = uuid4().hex
        assert act("draft")["stage"] == "goal"
        src = call(
            client,
            "sources",
            a,
            {
                "goal_id": goal,
                "action": "upload",
                "name": "force.txt",
                "data": base64.b64encode(
                    "牛顿第二定律实验用小车质量 321 克。".encode()
                ).decode(),
            },
        )
        assert courses.library.work(url)
        assert call(client, "sources", a)["items"][0]["state"] == "ready"
        _, other, _ = student(client, "otherUser")
        foreign = uuid4().hex
        call(
            client,
            "courses/turns",
            other,
            {
                "id": foreign,
                "version": 0,
                "action": "start",
                "value": "force",
                "sources": [src],
            },
            status=409,
        )
        call(
            client,
            "courses/turns",
            a,
            {
                "id": foreign,
                "version": 0,
                "action": "start",
                "value": "force",
                "sources": [dict(src, version=9)],
            },
            status=409,
        )

        def grounded(instruction, ctx):
            assert "321" in ctx["materials"][0]["body"]
            return fake(instruction, ctx)

        with patch("courses.generate", side_effect=grounded):
            planned = act("answer", "牛顿第二定律", sources=[src])
        assert (
            planned["references"][0]["name"] == "force.txt"
            and planned["blueprint"]["daily"]
        )
        assert "_materials" not in planned and "body" not in planned["references"][0]
        with patch("courses.generate", side_effect=grounded):
            assert act("ask", "小车质量是多少？")["stage"] == "map"
        with patch(
            "courses.generate", return_value=dict(fake("5至7", {}), references=[82])
        ):
            act("plan", status=503)
        with patch(
            "courses.generate",
            return_value=dict(fake("5至7", {}), excluded="未匹配章节"),
        ):
            unused = act("plan")
            assert (
                not unused["references"]
                and "未匹配章节" in unused["blueprint"]["resources"]
            )
        call(client, "sources", a, {"action": "delete", **src})
        act("confirm", "practice", 409)
        assert not act("plan", sources=[])["references"]
    print(
        "PASS interviews, separate goals, owner, ask, map edit, 2 tracks, hints, retry, evidence, cards, relearning"
    )


if __name__ == "__main__":
    server = pgserver.get_server(
        ROOT / (".pg-test-" + uuid4().hex), cleanup_mode="delete"
    )
    try:
        test(server.get_uri())
    finally:
        server.cleanup()
