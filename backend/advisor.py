"""One graph invocation per learner action. The database commits only complete turns."""

import json
import os
from datetime import datetime
from typing import Annotated, Literal, TypedDict

import campus
import httpx
import library
import memory
import mindmaps
import psycopg
import quizzes
from english import Command, teach
from langgraph.graph import END, START, StateGraph
from psycopg.rows import dict_row
from psycopg.types.json import Jsonb
from pydantic import BaseModel, ConfigDict, Field, StringConstraints, model_validator

PROMPT_VERSION = "cet-coach-1"
QUESTIONS = {
    "goal": "学完英语后，你最希望独立完成哪件事？",
    "level": "你目前能独立完成到哪一步？",
    "minutes": "每天能稳定安排多少分钟？",
    "constraint": "有哪些截止日期或学习条件需要考虑？",
    "baseline": "小测：The new rule may ___ travel plans. 应填 change 还是 changes？",
}
Text = Annotated[
    str, StringConstraints(strip_whitespace=True, min_length=1, max_length=500)
]


class Module(BaseModel):
    model_config = ConfigDict(extra="forbid", strict=True)
    title: Text
    purpose: Text
    extra_prerequisites: list[int] = Field(default_factory=list, max_length=6)
    prerequisite: int = Field(ge=0)
    pitfall: Text
    minutes: int = Field(ge=1, le=1440)
    task: Text
    evidence: Text


class MapData(BaseModel):
    model_config = ConfigDict(extra="forbid")
    modules: list[Module] = Field(min_length=5, max_length=7)

    @model_validator(mode="after")
    def ordered(self):
        if any(
            m.prerequisite > i
            or any(x < 1 or x > i or x == m.prerequisite for x in m.extra_prerequisites)
            or len(set(m.extra_prerequisites)) != len(m.extra_prerequisites)
            for i, m in enumerate(self.modules)
        ):
            raise ValueError("前置模块须排在本模块之前")
        return self


class Turn(BaseModel):
    model_config = ConfigDict(extra="forbid", strict=True)
    version: int = Field(ge=0)
    action: Literal[
        "answer", "skip", "revise", "edit", "confirm", "complete", "budget", "role"
    ]
    value: str = Field(default="", max_length=500)
    module: Module | None = None
    index: int = Field(default=0, ge=0, le=6)


def fallback(profile):
    goal = profile.get("goal") or "写一封英文通知"
    weak = profile.get("baseline") != "change"
    rows = [
        (
            "读懂任务",
            "明确读者与目的",
            "只看单词，遗漏时间",
            "圈出通知的对象、日期和行动",
            "复述三项事实",
        ),
        (
            "补齐情态动词基础" if weak else "辨认句子骨架",
            "用结构确定词性",
            "may 后误用第三人称单数",
            "用 may 改写两句话",
            "两句动词原形都用对",
        ),
        (
            "辨析 affect 和 effect",
            "区分动作与结果",
            "按中文释义机械选词",
            "完成两道语境选择",
            "解释两处选词依据",
        ),
        (
            "说明原因与影响",
            "把句子组织成因果关系",
            "颠倒原因和结果",
            "画出原因、变化、影响三节点",
            "不看材料复述因果",
        ),
        (
            "完成目标初稿",
            "把词汇用于个人目标",
            "遗漏读者下一步动作",
            "用英语完成三句初稿，目标为 " + goal[:120],
            "核对目的、事实与行动",
        ),
        (
            "变式复测",
            "检查换场景后的独立表达",
            "照搬原句",
            "更换时间和收件人后重写",
            "无提示完成新情境表达",
        ),
    ]
    return MapData(
        modules=[
            Module(
                title=t,
                purpose=p,
                prerequisite=i,
                pitfall=e,
                minutes=min(8 + i * 2, profile.get("minutes") or 20),
                task=a,
                evidence=b,
            )
            for i, (t, p, e, a, b) in enumerate(rows)
        ]
    )


class Models:
    """Ordered OpenAI-compatible endpoints. Keep credentials outside the graph state."""

    def __init__(self, providers=None):
        if providers is None:
            try:
                providers = json.loads(os.getenv("MASTERY_MODELS", "[]"))
            except ValueError:
                providers = []
        self.providers = providers if isinstance(providers, list) else []

    def plan(self, profile):
        prompt = (
            "你是大学英语课程顾问。按用户的目标、自评、约束和基线结果生成由易到难的5到7个模块。"
            "基线正确答案为 change。每模块用时不超过每日分钟。prerequisite 为从1开始的前置序号，0表示无。"
            "只返回匹配以下结构的JSON，不要代码围栏。"
            + json.dumps(MapData.model_json_schema(), ensure_ascii=False)
        )
        for provider in (
            self.providers if len(self.providers) > 1 else self.providers * 2
        )[:3]:
            try:
                url = provider["base_url"].rstrip("/") + "/chat/completions"
                key = os.environ[provider["key_env"]]
                name = provider["model"]
                response = httpx.post(
                    url,
                    headers={"Authorization": f"Bearer {key}"},
                    timeout=32
                    if provider["base_url"] == "https://api.deepseek.com"
                    else 6,
                    json={
                        "model": name,
                        **(
                            {
                                "response_format": {"type": "json_object"},
                                "thinking": {"type": "disabled"},
                            }
                            if provider["base_url"] == "https://api.deepseek.com"
                            else {}
                        ),
                        "messages": [
                            {"role": "system", "content": prompt},
                            {
                                "role": "user",
                                "content": json.dumps(profile, ensure_ascii=False),
                            },
                        ],
                    },
                )
                response.raise_for_status()
                plan = MapData.model_validate_json(
                    response.json()["choices"][0]["message"]["content"]
                )
                if any(
                    m.minutes > (profile.get("minutes") or 20) for m in plan.modules
                ):
                    continue
                return plan, name
            except (
                httpx.HTTPError,
                ValueError,
                TypeError,
                KeyError,
                IndexError,
                AttributeError,
            ):
                continue
        return fallback(profile), "本地规划（模型未配置或不可用）"


def initial():
    return {
        "version": 0,
        "role": "顾问",
        "field": "goal",
        "question": QUESTIONS["goal"],
        "profile": {},
        "draft": [],
        "active": [],
        "completed": [],
        "plan_version": 0,
        "source": "",
        "diagnosis": "",
        "prompt_version": PROMPT_VERSION,
    }


def latest(db, owner):
    row = db.execute(
        "SELECT state FROM advisor_checkpoint WHERE owner=%s ORDER BY version DESC LIMIT 1",
        (owner,),
    ).fetchone()
    return row["state"] if row else initial()


class Flow(TypedDict, total=False):
    outline: tuple
    quiz: bool
    library: bool
    review: memory.Command
    reviewed_at: datetime
    mail: campus.Turn
    mail_event: dict
    transfer: str
    english: Command
    entry: dict | None
    observation: dict | None
    state: dict
    turn: Turn
    route: str
    message: str


def graph_for(models):
    def route(flow):
        if "outline" in flow:
            return {"route": "导图"}
        if "quiz" in flow:
            return {"route": "材料测验"}
        if "library" in flow:
            return {"route": "资料"}
        if "review" in flow:
            return {"route": "复习"}
        if "mail" in flow:
            return {"route": "案例"}
        if "english" in flow:
            return {"route": "英语"}
        turn = flow["turn"]
        state = flow["state"]
        if turn.action in ("answer", "skip", "revise"):
            node = "访谈"
        elif turn.action == "role":
            node = turn.value
            if node not in ("导师", "考官", "案例") or not state["active"]:
                raise ValueError("请先确认学习地图")
        else:
            node = "地图"
        return {"route": node, "message": "正在核对本轮学习进度…"}

    def interview(flow):
        state = flow["state"]
        turn = flow["turn"]
        profile = state["profile"]
        if turn.action == "revise":
            field = turn.value
            if field not in profile:
                raise ValueError("请选择已回答的项目")
            del profile[field]
        else:
            field = state["field"]
            if field not in QUESTIONS:
                raise ValueError("当前没有待答问题")
            value = turn.value.strip() if turn.action == "answer" else None
            if value == "":
                raise ValueError("请填写回答或选择跳过")
            if field == "goal" and value in ("英语", "学英语", "学好英语", "提高英语"):
                state["question"] = (
                    "你希望用英语独立完成哪项任务，例如写邮件、阅读或准备考试？"
                )
                return {"state": state, "route": "结束", "message": "正在细化学习目标…"}
            if field == "minutes" and value is not None:
                value = minutes(value)
            if field == "baseline" and value is not None:
                value = value.lower()
                if value not in ("change", "changes"):
                    raise ValueError("请选择一个选项")
            profile[field] = value
        next_field = next((f for f in QUESTIONS if f not in profile), None)
        question = QUESTIONS.get(next_field)
        if next_field == "level" and profile.get("goal"):
            topic = profile["goal"][:36].replace("？", "").replace("?", "")
            question = f"针对「{topic}」，你目前能独立完成到哪一步？"
        if next_field == "constraint" and profile.get("minutes"):
            question = (
                f"每天安排 {profile['minutes']} 分钟时，需要考虑哪些时间或设备限制？"
            )
        state.update(role="顾问", field=next_field, question=question, draft=[])
        return {
            "state": state,
            "route": "规划" if not next_field else "结束",
            "message": "正在整理下一项…"
            if next_field
            else "正在根据基线与时间预算安排模块…",
        }

    def plan(flow):
        state = flow["state"]
        profile = state["profile"]
        baseline = profile["baseline"]
        state["diagnosis"] = (
            "基线未测，先验证句法基础。"
            if not baseline
            else "基线答对，可进入语境辨析。"
            if baseline == "change"
            else "may 后接原形 change，优先补句法。"
        )
        plan, source = models.plan(profile)
        modules = plan.model_dump()["modules"]
        if state["completed"]:
            # Completed modules form a prefix. Preserve their wording and evidence.
            n = len(state["completed"])
            modules = state["active"][:n] + modules[n:]
        state.update(draft=modules, source=source)
        return {"state": state, "message": "地图已生成，请核对后确认。"}

    def edit(flow):
        state = flow["state"]
        t = flow["turn"]
        draft = state["draft"]
        done = state["completed"]
        if state["field"]:
            raise ValueError("请先完成本轮访谈")
        if t.action == "budget":
            limit = minutes(t.value)
            state["profile"]["minutes"] = limit
            state["draft"] = [
                dict(m, minutes=min(limit, m["minutes"])) if i not in done else m
                for i, m in enumerate(draft or state["active"])
            ]
        elif t.action == "edit":
            modules = list(draft or state["active"])
            if t.index in done or t.index >= len(modules) or not t.module:
                raise ValueError("该模块无法修改")
            modules[t.index] = t.module.model_dump()
            state["draft"] = MapData(modules=modules).model_dump()["modules"]
        elif t.action == "confirm" and draft:
            state.update(
                active=draft,
                draft=[],
                plan_version=state["plan_version"] + 1,
                active_profile=dict(state["profile"]),
            )
        elif (
            t.action == "complete"
            and not draft
            and t.index == len(done)
            and t.index < len(state["active"])
        ):
            done.append(t.index)
        else:
            raise ValueError("请按顺序确认或完成模块")
        for i, m in enumerate(state["draft"] or state["active"]):
            if i not in done and m["minutes"] > (state["profile"].get("minutes") or 20):
                raise ValueError("模块用时超出每日预算")
        state.update(role="顾问", question=None)
        return {"state": state, "message": "学习地图已更新。"}

    def coach(flow):
        if "mail" in flow:
            return campus.step(flow)
        state = flow["state"]
        if state["field"] or state["draft"]:
            raise ValueError("请先完成访谈并确认地图")
        index = len(state["completed"])
        module = state["active"][min(index, len(state["active"]) - 1)]
        role = flow["route"]
        questions = {
            "导师": f"围绕「{module['title']}」，你打算从哪一步开始？",
            "考官": f"不看提示，你怎样证明自己能做到「{module['evidence']}」？",
            "案例": f"如果收件人临时变更，你会怎样调整「{module['task']}」？",
        }
        state.update(role=role, question=questions[role])
        return {"state": state, "message": questions[role]}

    graph = StateGraph(Flow)
    graph.add_node("分流", route)
    graph.add_edge(START, "分流")
    graph.add_conditional_edges(
        "分流",
        lambda f: f["route"],
        {
            k: k
            for k in [
                "访谈",
                "地图",
                "导师",
                "考官",
                "案例",
                "英语",
                "复习",
                "资料",
                "导图",
                "材料测验",
            ]
        },
    )
    graph.add_node("访谈", interview)
    graph.add_conditional_edges(
        "访谈", lambda f: f["route"], {"规划": "规划", "结束": END}
    )
    for name, fn in [
        ("英语", teach),
        ("资料", library.explain),
        ("导图", mindmaps.explain),
        ("材料测验", quizzes.diagnose),
        ("复习", memory.review_node),
        ("规划", plan),
        ("地图", edit),
        ("导师", coach),
        ("考官", coach),
        ("案例", coach),
    ]:
        graph.add_node(name, fn)
        graph.add_edge(name, END)
    return graph.compile()


def minutes(value):
    if not value.isdecimal() or not 1 <= int(value) <= 1440:
        raise ValueError("请输入 1 到 1440 的整数分钟")
    return int(value)


def stream_turn(url, owner, turn, key, cursor, graph):
    # Every event ID is anchored to a turn version; retries reconstruct committed output.
    version = turn.version + 1

    def frame(index, kind, body):
        return f"id: {version}.{index}\nevent: {kind}\ndata: {json.dumps(body, ensure_ascii=False)}\n\n"

    try:
        with psycopg.connect(url, row_factory=dict_row) as db:
            db.execute("SELECT id FROM account WHERE id=%s FOR UPDATE", (owner,))
            old = db.execute(
                "SELECT command,events FROM advisor_checkpoint WHERE owner=%s AND request_key=%s",
                (owner, key),
            ).fetchone()
            if old:
                if old["command"] != turn.model_dump():
                    raise ValueError("请求键冲突，请刷新")
                events = old["events"]
                start = next(
                    (
                        i + 1
                        for i, e in enumerate(events)
                        if e.startswith(f"id: {cursor}\n")
                    ),
                    0,
                )
                yield from events[start:]
                return
            state = latest(db, owner)
            if state["version"] != turn.version:
                raise ValueError("学习进度已更新，请刷新")
            events = []
            for step in graph.stream(
                {"state": state, "turn": turn}, stream_mode="updates"
            ):
                update = next(iter(step.values()))
                state = update.get("state", state)
                events.append(frame(len(events), "delta", {"text": update["message"]}))
                yield events[-1]
            state["version"] = version
            events.append(frame(len(events), "committed", state))
            db.execute(
                "INSERT INTO advisor_checkpoint(owner,version,request_key,command,state,events) VALUES (%s,%s,%s,%s,%s,%s)",
                (
                    owner,
                    version,
                    key,
                    Jsonb(turn.model_dump()),
                    Jsonb(state),
                    Jsonb(events),
                ),
            )
        yield events[-1]
    except ValueError as exc:
        yield frame(99, "error", {"text": str(exc).splitlines()[0][:120]})
