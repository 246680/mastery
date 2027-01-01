"""Real temporary PostgreSQL with deterministic teaching replies."""

import base64
import os
from datetime import UTC, datetime, timedelta
from io import BytesIO
from unittest.mock import patch
from uuid import uuid4

import jsonschema
import pgserver
from fastapi.testclient import TestClient
from PIL import Image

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
        previous_goal, goal = goal, uuid4().hex
        act("start", "英语")
        point = {
            "module": 1,
            "title": "实验条件",
            "criterion": "描述小车质量",
            "ref": 1,
        }
        with patch(
            "courses.generate",
            return_value=dict(fake("5至7", {}), references=[1], points=[point]),
        ):
            act("plan", sources=[src])
        act("confirm", "practice")
        with patch(
            "courses.generate",
            return_value={
                "concept": "质量",
                "example": "克和千克",
                "question": "质量是多少？",
            },
        ) as generate:
            sample = act("lesson", "basic")
            assert "321" in generate.call_args.args[1]["material"]
            assert "_excerpt" not in sample and sample["points"][0]["ref"] == 1
        goal = previous_goal
        call(client, "sources", a, {"action": "delete", **src})
        act("confirm", "practice", 409)
        assert not act("plan", sources=[])["references"]

        def daily_model(instruction, ctx):
            if "5至7" in instruction:
                return dict(
                    fake(instruction, ctx),
                    points=[
                        {"module": 1, "title": "选择指标", "criterion": "解释指标含义"},
                        {"module": 1, "title": "选择范围", "criterion": "说明统计范围"},
                    ],
                )
            if "专项微课" in instruction:
                return {
                    "concept": "指标口径",
                    "example": "比较两年销售额",
                    "question": "在新情境下怎样选择指标？"
                    if "更换题目情境" in instruction
                    else f"练习{ctx['point']['attempts']}：如何选择指标？",
                }
            if "专项验收" in instruction:
                return fake("达标标准评价", ctx)
            return fake(instruction, ctx)

        with patch("courses.generate", side_effect=daily_model):
            act("lesson", "basic", 422)
            plan = act("plan")
            assert len(plan["points"]) == 6
            course = act("confirm", "practice")
            assert course["agenda"] == ["K001", "K002"]
            act("check", "no", 422)
            with patch("courses.generate", return_value={}):
                act("lesson", "review", 503)
            lesson = act("lesson", "basic")
            assert lesson["lesson"]["point"] == "K001"
            prompted = act("explain", "请提示一个思路")
            assert prompted["lesson"] == lesson["lesson"]
            assert (
                prompted["points"] == lesson["points"]
                and prompted["hints"] == lesson["hints"]
            )
            lesson = prompted
            image = BytesIO()
            Image.new("RGB", (100, 100), "white").save(
                image, "JPEG", comment=b"private-test"
            )
            photo = base64.b64encode(image.getvalue()).decode()
            data = {"id": goal, "version": lesson["version"], "images": [photo, photo]}
            route = "courses/transcribe"
            call(client, route, None, data, status=401)
            _, outsider, _ = student(client, "photoOther")
            upload = "courses/photos"
            batch = dict(data, source="lesson")
            call(client, upload, None, batch, status=401)
            call(client, upload, outsider, batch, status=409)
            call(client, upload, a, dict(batch, version=0), status=409)
            call(client, upload, a, dict(batch, images=[photo, "bad"]), status=422)
            call(client, upload, a, dict(batch, images=[photo] * 4), status=422)
            key = uuid4().hex
            with (
                patch.dict(os.environ, MASTERY_VISION_KEY=""),
                patch("handwriting.transcribe", side_effect=AssertionError),
                patch("courses.generate", side_effect=AssertionError),
            ):
                sent = call(client, upload, a, batch, key=key, status=201)
                assert sent == call(client, upload, a, batch, key=key, status=201)
            assert len(sent["photos"]) == 2
            current = next(r for r in read()["courses"] if r["id"] == goal)
            assert current["photos"] == sent["photos"]
            assert current["version"] == lesson["version"]
            assert current["messages"] == lesson["messages"]
            assert current["lesson"] == lesson["lesson"]
            assert photo not in str(current)
            for item in sent["photos"]:
                path = upload + "/" + item["id"]
                call(client, path, outsider, status=404)
                saved = base64.b64decode(call(client, path, a)["image"])
                assert b"private-test" not in saved
                assert Image.open(BytesIO(saved)).size == (100, 100)
                remove = {"id": item["id"]}
                call(client, upload + "/remove", outsider, remove, status=404)
                call(client, upload + "/remove", a, remove)
                call(client, path, a, status=404)
            assert not next(r for r in read()["courses"] if r["id"] == goal)["photos"]
            call(client, route, outsider, data, status=409)
            call(client, route, a, dict(data, version=0), status=409)
            call(client, route, a, dict(data, images=[photo] * 4), status=422)
            with patch.dict(os.environ, MASTERY_VISION_KEY=""):
                call(client, route, a, data, status=503, error="VISION_UNCONFIGURED")
            with (
                patch.dict(
                    os.environ,
                    MASTERY_VISION_URL="https://vision.invalid/v1",
                    MASTERY_VISION_KEY=uuid4().hex,
                    MASTERY_VISION_MODEL="test",
                ),
                patch("handwriting.httpx.post") as post,
            ):
                call(client, route, a, dict(data, images=["abcd"]), status=422)
                post.assert_not_called()
                message = {"content": '{"text":"x = [?]", "uncertain":true}'}
                post.return_value.raise_for_status.return_value.json.return_value = {
                    "choices": [{"message": message}]
                }
                assert call(client, route, a, data) == {
                    "text": "x = [?]",
                    "uncertain": True,
                }
                parts = post.call_args.kwargs["json"]["messages"][1]["content"]
                assert len(parts) == 3
                assert b"private-test" not in base64.b64decode(
                    parts[1]["image_url"]["url"].split(",")[1]
                )
                message["content"] = "{}"
                call(client, route, a, data, status=503, error="VISION_UNAVAILABLE")
            assert next(r for r in read()["courses"] if r["id"] == goal) == lesson
            act("check", "x = [?]", 422)
            act("lesson", "target", 422)
            act("check", "我不会", 422)
            assert act("summary")["points"][0]["attempts"] == 0
            bad = act("check", "no")
            assert not bad["assessment"]["correct"] and bad["assessment"]["mistake"]
            batch["version"] = bad["version"]
            call(client, upload, a, batch, status=409)
            batch.update(source="chat", images=[photo])
            attached = call(client, upload, a, batch, status=201)["photos"]
            assert attached[0]["source"] == "chat"
            assert (
                next(r for r in read()["courses"] if r["id"] == goal)["photos"]
                == attached
            )
            call(client, upload + "/remove", a, {"id": attached[0]["id"]})
            again = act("explain", "哪里需要修正？")
            assert again["assessment"] == bad["assessment"]
            assert again["practice_log"] == bad["practice_log"]
            assert bad["points"][0]["status"] == "需补强"
            assert bad["agenda"][0] == "K001" and "lesson" not in bad
            assert any(m["goal_id"] == goal for m in read()["memory"])
            act("check", "yes", 422)
            act("lesson", "review")
            first = act("check", "yes")
            assert (
                first["agenda"] == ["K002"] and first["points"][0]["status"] == "待复测"
            )
            now += timedelta(days=1)
            a = login()
            assert act("lesson", "target")["lesson"]["point"] == "K001"
            second = act("check", "yes")
            assert second["points"][0]["status"] == "已掌握"
            assert second["prompt"] == course["prompt"] and second["index"] == 0
            _, fresh, _ = student(client, "dailyOther")
            assert not read(fresh)["courses"]
            call(
                client,
                "courses/turns",
                fresh,
                {
                    "id": goal,
                    "action": "lesson",
                    "value": "basic",
                    "version": second["version"],
                },
                status=409,
            )
            assert "今日专项" in act("summary")["messages"][-1]["reply"]
            act("lesson", "basic")
            skipped = act("defer")
            assert skipped["points"][1]["attempts"] == 0 and not skipped["agenda"]
            act("lesson", "basic", 422)
            now += timedelta(days=1)
            a = login()
            resumed = act("lesson", "review")["lesson"]
            assert resumed["point"] == "K002" and "新情境" in resumed["question"]
            labels = {r["label"] for r in call(client, "profile/history", a)["items"]}
            assert {"专项微课", "专项作答", "推迟专项"} <= labels
        act("defer")
        now += timedelta(days=1)
        a = login()

        def exercise(kind, question, **fields):
            mock = dict(
                concept="检验计算",
                example="完整例题",
                question=question,
                kind=kind,
                **fields,
            )
            with patch("courses.generate", return_value=mock):
                current = act("lesson", "review")
                assert "lesson_key" not in current
                assert not {"answer", "solution", "tolerance"}.intersection(
                    current["lesson"]
                )
                if kind == "choice":
                    assert "私有解析" not in str(current)
                    assert "B. 月球" in current["messages"][-1]["reply"]
                return current["lesson"]

        exercise(
            "choice",
            "下列哪项正确？",
            options=["地球", "月球"],
            answer="A",
            solution=["私有解析"],
        )
        act("check", "C", 422)
        with patch(
            "courses.generate", side_effect=AssertionError("objective grader called AI")
        ):
            wrong = act("check", "B")
            assert "已加入错卡" in wrong["messages"][-1]["reply"]
        exercise(
            "numeric",
            "请估算重力加速度。",
            unit="m/s²",
            answer="9.8",
            tolerance="0.01",
            solution=["列式", "计算"],
        )
        act("check", "NaN", 422)
        with patch(
            "courses.generate", side_effect=AssertionError("objective grader called AI")
        ):
            right = act("check", "9.81")
            assert "下次复测" in right["messages"][-1]["reply"]
        now += timedelta(days=1)
        a = login()
        exercise("work", "请逐步证明结论。")
        with patch(
            "courses.generate", return_value={"correct": True, "feedback": "达标"}
        ):
            act("check", "证明如下", 503)
        with patch(
            "courses.generate",
            return_value={
                "correct": True,
                "feedback": "达标",
                "steps": [{"correct": True, "comment": "代入正确"}],
            },
        ):
            scored = act("check", "证明如下")
            assert "第1步 · 正确" in scored["messages"][-1]["reply"]
            assert scored["assessment"]["steps"] == [
                {"correct": True, "comment": "代入正确"}
            ]
    print(
        "PASS interviews, separate goals, owner, ask, map edit, 2 tracks, hints, retry, evidence, cards, relearning, daily lessons, spaced checks, deferral, photo transcription, choice, numeric and step feedback"
    )


if __name__ == "__main__":
    server = pgserver.get_server(
        ROOT / (".pg-test-" + uuid4().hex), cleanup_mode="delete"
    )
    try:
        test(server.get_uri())
    finally:
        server.cleanup()
