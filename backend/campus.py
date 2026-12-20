"""Local simulated correspondence. No delivery or external model calls."""

import re
from typing import Literal

from psycopg.types.json import Jsonb
from pydantic import BaseModel, ConfigDict, Field

RULE = "campus-mail-2"
CASE = "campus"
BRIEF = "你是校园活动负责人。活动由周三改到周五，地点不变。请通知志愿者在周四前确认能否参加。"
CHANGE = "部分志愿者周四不能上网。"
DIMENSIONS = ("事实完整性", "语言依据", "判断与迁移")
FACTS = {
    "date": ("活动从周三改到周五", "我原来安排了周三值班，现在应改到哪天？"),
    "place": ("地点不变", "我还去原来的活动地点吗？"),
    "deadline": ("志愿者须在周四前确认", "我最迟什么时候要确认能否参加？"),
}
PROBE = "如果我周五不能参加，需要怎样回复你？"
OFFLINE = CHANGE + " 我是其中一员，怎样才能按时确认？"
HINT = "先核对截止时间，再给出无需上网的联系方式。不要把确认期限推迟到周四。"


class Turn(BaseModel):
    model_config = ConfigDict(extra="forbid", strict=True)
    version: int = Field(ge=0)
    action: Literal["draft", "reply", "hint", "revise", "challenge"]
    text: str = Field(default="", max_length=4000)
    dimension: Literal["", "事实完整性", "语言依据", "判断与迁移"] = ""
    edition: int = Field(default=0, ge=0)


def facts(text):
    lines = [s.strip() for s in re.split(r"(?<=[.!?])\s+|\n+", text) if s.strip()]

    def find(pattern):
        return next((s for s in lines if re.search(pattern, s, re.IGNORECASE)), "")

    # Match meaning-bearing phrases, retaining the exact source sentence for review.
    wed = r"\bwed(?:nesday)?\b"
    fri = r"\bfri(?:day)?\b"
    date = find(
        wed
        + r".{0,90}"
        + fri
        + "|"
        + fri
        + r".{0,50}(?:instead of|rather than|not|originally|previously|from).{0,25}"
        + wed
    )
    if re.search(
        r"wed(?:nesday)?\s*,?\s*(?:rather than|instead of|not)\s+fri",
        date,
        re.IGNORECASE,
    ):
        date = ""
    if re.search(
        r"before|by|until|no later than", date, re.IGNORECASE
    ) and not re.search(
        r"from .{0,15}wed|instead of|original|rather than", date, re.IGNORECASE
    ):
        date = ""
    place = find(
        r"\b(?:same|original|usual|unchanged|previous)\s+(?:venue|place|location|room|hall|site|spot|building)|(?:venue|place|location|room|site).{0,32}(?:unchanged|same|as before|not change|n't chang|no change)|no change.{0,20}(?:venue|location|place)|where we (?:originally|usually)|as (?:originally )?planned.{0,12}at"
    )
    if re.search(
        r"not (?:at )?(?:the )?(?:same|unchanged|original)|different (?:venue|location|place)",
        place,
        re.IGNORECASE,
    ):
        place = ""
    deadline = next(
        (
            s
            for s in lines
            if not re.search(
                r"\b(?:do not|don't|cannot|can't|must not|should not|never)\s+(?:reply|confirm|rsvp|respond|call|text|let|notify|report|tell)\b",
                s,
                re.IGNORECASE,
            )
            and re.search(
                r"\b(?:confirm\w*|rsvp|reply|respond|let (?:me|us) know|tell (?:me|us)|notify|report|call|text|sign up|answer|get back)",
                s,
                re.IGNORECASE,
            )
            and re.search(
                r"\b(?:(?:before|prior to|ahead of)\s+(?:this )?thu(?:rs(?:day)?)?(?!\s+(?:evening|night|afternoon|noon|morning))|(?:by|on|no later than|before|until|end of)\s+(?:the (?:end|close) of |this )?wed(?:nesday)?|wednesday (?:night|evening))\b",
                s,
                re.IGNORECASE,
            )
        ),
        "",
    )
    return lines, {"date": date, "place": place, "deadline": deadline}


def evaluate(text, revision):
    lines, hits = facts(text)

    def evidence(pattern):
        return next((s for s in lines if re.search(pattern, s, re.IGNORECASE)), "")

    notes = []

    def note(d, criterion, quote, ok, message):
        notes.append(
            {
                "dimension": DIMENSIONS[d],
                "criterion": criterion,
                "quote": quote,
                "met": ok,
                "message": message,
            }
        )

    for key, (criterion, question) in FACTS.items():
        quote = hits[key]
        near = evidence(
            {
                "date": "wed|fri",
                "place": "venue|place|location|room",
                "deadline": "confirm|reply|rsvp|respond|let (me|us) know",
            }[key]
        )
        note(
            0,
            criterion,
            quote or near,
            bool(quote),
            "找到对应信息。" if quote else "未能核实，请检查或补充。" + question,
        )
    error = evidence(
        r"\b(?:may|can|will|could|might|would)\s+(?:effect(?:\s+(?:your|our|the|my|attendance|plans|travel|availability|schedule))|affects|affected|affecting)\b"
    )
    request = evidence(
        r"\b(?:please|kindly|could you|would you|let (me|us) know|rsvp|confirm|reply|respond)\b"
    )
    note(
        1,
        "向志愿者清楚表达请求或改期影响",
        error or request,
        bool(request and not error),
        "若要表达影响，情态动词后用原形 affect；effect 作动词通常表示促成。"
        if error
        else "能定位收件人要做的事。"
        if request
        else "请写出志愿者需要执行的动作。",
    )
    method = evidence(
        r"\b(?:call|phone|telephone|sms|text (?:me|us|the|message)|in person|on paper|paper (?:form|slip)|visit|drop by|stop by|speak to|tell (?:me|us) directly)\b"
    )
    if re.search(
        r"\b(?:cannot|can't|no|don't|not|unable to)\s+(?:use (?:a )?)?(?:call|phone|text|visit)",
        method,
        re.IGNORECASE,
    ):
        method = ""
    if revision:
        ok = bool(
            method
            and hits["deadline"]
            and not re.search(r"\b(?:on|after|until) thursday", method, re.IGNORECASE)
        )
        note(
            2,
            CHANGE + " 确认仍须在周四前完成",
            method or hits["deadline"] or request,
            ok,
            "找到线下或电话途径及期限，请复核两者是否一致。"
            if ok
            else "请提供周四前就可用的电话或当面确认方式。",
        )
    else:
        choice = evidence(
            r"whether|if you|can(?:not|'t)? (?:attend|come|make|join)|availability|unable to"
        )
        note(
            2,
            "志愿者需要判断能否参加",
            choice or request,
            bool(choice),
            "已考虑出席意愿。" if choice else "请考虑不能参加的人该如何回应。",
        )
    return notes


def step(flow):
    state = flow["state"]
    cmd = flow["mail"]
    action = cmd.action
    stage = state["stage"]
    text = cmd.text
    if (
        "\x00" in text
        or (action == "hint") != (not text.strip())
        or (action == "challenge") != bool(cmd.dimension)
        or (
            cmd.edition
            and (action != "challenge" or cmd.edition > len(state["editions"]))
        )
    ):
        raise ValueError
    event = {"action": action, "text": text, "stage": stage}
    if (action == "draft" and stage == "draft") or (
        action == "revise" and stage in ("revise", "review")
    ):
        if len(re.findall("[A-Za-z]+", text)) < 8 or (
            state["editions"] and text.strip() == state["editions"][-1]["text"].strip()
        ):
            raise ValueError
        revision = action == "revise"
        notes = evaluate(text, revision)
        event.update(
            edition=len(state["editions"]) + 1,
            notes=notes,
            stage="review" if revision else "probe",
        )
        if not revision:
            event["question"] = next(
                (
                    q
                    for n, (_, q) in zip(notes, FACTS.values(), strict=False)
                    if not n["met"]
                ),
                PROBE,
            )
    elif action == "reply" and stage in ("probe", "constraint"):
        if stage == "probe":
            event.update(stage="constraint", question=OFFLINE)
        else:
            event.update(stage="revise")
    elif (
        action == "hint" and stage in ("constraint", "revise") and not state.get("hint")
    ):
        event["hint"] = HINT
    elif action == "challenge" and stage == "review":
        event.update(
            edition=cmd.edition or len(state["editions"]), dimension=cmd.dimension
        )
    else:
        raise ValueError
    return {"mail_event": event}


def view(db, owner):
    rows = db.execute(
        "SELECT version,event FROM case_turn WHERE owner=%s AND case_id=%s ORDER BY version",
        (owner, CASE),
    ).fetchall()
    state = {
        "version": 0,
        "stage": "draft",
        "brief": BRIEF,
        "editions": [],
        "dialogue": [],
        "challenges": [],
    }
    for row in rows:
        e = row["event"]
        state.update(version=row["version"], stage=e["stage"])
        if e["action"] in ("draft", "revise"):
            state["editions"].append({k: e[k] for k in ("edition", "text", "notes")})
        if e["action"] == "reply":
            state["dialogue"][-1]["reply"] = e["text"]
        if "question" in e:
            state["dialogue"].append({"question": e["question"]})
        if "hint" in e:
            state["hint"] = e["hint"]
        if e["action"] == "challenge":
            state["challenges"].append(
                {k: e[k] for k in ("edition", "dimension", "text")}
            )
    if state["stage"] in ("probe", "constraint", "revise"):
        state["editions"][0].pop("notes")
    return state


def execute(db, owner, cmd, now, graph):
    state = view(db, owner)
    if state["version"] != cmd.version:
        raise LookupError
    event = graph.invoke({"state": state, "mail": cmd})["mail_event"]
    db.execute(
        "INSERT INTO case_turn VALUES (%s,%s,%s,%s,%s,%s)",
        (owner, CASE, cmd.version + 1, now, RULE, Jsonb(event)),
    )
    return view(db, owner)
