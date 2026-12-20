"""Opt-in week-1 study. Transfer always precedes the original, without feedback between them."""

from datetime import timedelta
from typing import Literal

from psycopg.types.json import Jsonb
from pydantic import BaseModel, ConfigDict, Field

OPEN = timedelta(days=6)
CLOSE = timedelta(days=9)
SKILLS = {"recognize": "识别", "spell": "拼写", "apply": "应用"}
FEEDBACK = ("难度合适", "题目有歧义", "提示不清楚", "复测时间不便", "使用遇到问题")


class Command(BaseModel):
    model_config = ConfigDict(extra="forbid", strict=True)
    action: Literal["join", "leave", "feedback", "hint", "answer"]
    task: str = Field(default="", max_length=64)
    kind: Literal["transfer", "original"] | None = None
    value: str = Field(default="", max_length=500, pattern=r"^[^\x00]*$")


def new_question(skill, key):
    # Reserved for this protocol, never included in teaching, cards or standard practice.
    if skill == "recognize":
        return (
            "In ‘Light can affect seed growth’, what does affect mean?",
            ["measure", "influence", "record", "predict"],
            ["influence"],
            "想想光照改变生长速度时的含义。",
        )
    if skill == "spell":
        return (
            "独立拼写本课表示「影响」的六字母动词，完成句子。Storms can ___ flights.",
            [],
            ["affect"],
            "首字母是 a，注意双写。",
        )
    if key == "effect":
        return (
            "The new lamps had a noticeable ___ on sleep quality.",
            ["affect", "effect"],
            ["effect"],
            "形容词后需要表示结果的名词。",
        )
    return (
        "A small change in temperature might ___ battery life.",
        ["effect", "affect"],
        ["affect"],
        "情态动词后用表示影响的动词原形。",
    )


def assign(db, owner, now, skill, origin, prompt, options, keys, hints, card):
    if skill not in SKILLS or not keys:
        return
    concept = "effect" if skill == "apply" and keys[0] == "effect" else "affect"
    new = new_question(skill, keys[0])
    if origin == "q2-v1":
        new = (new[0], ["affected", "effect", "affect", "affecting"], new[2], new[3])
    row = db.execute(
        """INSERT INTO week_task(owner,concept,skill,origin,wrong_at,baseline_hints,card,first_due)
      SELECT m.owner,%s,%s,%s,%s,%s,c.id,c.due_at FROM pilot_member m JOIN memory c ON c.owner=m.owner
      WHERE m.owner=%s AND m.withdrawn IS NULL AND c.id=%s AND m.joined<=%s
      ON CONFLICT DO NOTHING RETURNING id""",
        (concept, skill, origin, now, hints, owner, card, now),
    ).fetchone()
    if row:
        for kind, (title, choices, answers, hint) in [
            ("transfer", new),
            (
                "original",
                (prompt, options, keys, "回忆第一次练习中的词义、词性和词形。"),
            ),
        ]:
            question = {
                "prompt": title,
                "options": choices,
                "keys": answers,
                "hint": hint,
            }
            db.execute(
                "INSERT INTO week_item(task,kind,question) VALUES(%s,%s,%s)",
                (row["id"], kind, Jsonb(question)),
            )


def phase(wrong, now):
    return (
        "pending" if now < wrong + OPEN else "open" if now < wrong + CLOSE else "closed"
    )


def view(db, owner, now):
    member = db.execute(
        "SELECT withdrawn,feedback FROM pilot_member WHERE owner=%s", (owner,)
    ).fetchone()
    if not member or member["withdrawn"]:
        return {"status": "left" if member else "invited"}
    result = {
        "status": "active",
        "feedback": member["feedback"],
        "tasks": [],
        "next": None,
    }
    rows = db.execute(
        """SELECT t.*,i.kind,i.question,i.hinted_at,i.submitted_at,i.correct FROM week_task t
       JOIN week_item i ON t.id=i.task WHERE owner=%s ORDER BY wrong_at,t.id,(kind='transfer') DESC""",
        (owner,),
    ).fetchall()
    for r in rows:
        state = phase(r["wrong_at"], now)
        if r["kind"] == "transfer":
            result["tasks"].append(
                {
                    "skill": SKILLS[r["skill"]],
                    "phase": state,
                    "opens": (r["wrong_at"] + OPEN).isoformat(),
                    "closes": (r["wrong_at"] + CLOSE).isoformat(),
                    "done": 0,
                }
            )
        task = result["tasks"][-1]
        if r["submitted_at"]:
            task["done"] += 1
        elif state == "open" and not result["next"]:
            q = r["question"]
            result["next"] = {
                "task": r["id"],
                "kind": r["kind"],
                "skill": task["skill"],
                "prompt": q["prompt"],
                "options": q["options"],
                "hint": q["hint"] if r["hinted_at"] else None,
            }
    # Do not disclose any answers while another transfer item could still be attempted.
    for t, r in zip(result["tasks"], rows[::2], strict=True):
        if t["done"] == 2 or t["phase"] == "closed":
            t["result"] = [
                {
                    "kind": i["kind"],
                    "correct": i["correct"],
                    "hinted": bool(i["hinted_at"]),
                }
                for i in rows
                if i["id"] == r["id"]
            ]
    return result


def change(db, owner, cmd, now):
    if cmd.action == "join":
        if not db.execute(
            "INSERT INTO pilot_member(owner,joined) VALUES(%s,%s) ON CONFLICT DO NOTHING",
            (owner, now),
        ).rowcount:
            raise LookupError
    elif cmd.action in ("leave", "feedback"):
        if cmd.action == "leave":
            sql = "UPDATE pilot_member SET withdrawn=%s,feedback=NULL"
            value = now
        else:
            if cmd.value not in FEEDBACK:
                raise ValueError
            sql = "UPDATE pilot_member SET feedback=%s"
            value = cmd.value
        if not db.execute(
            sql + " WHERE owner=%s AND withdrawn IS NULL", (value, owner)
        ).rowcount:
            raise LookupError
        if cmd.action == "leave":
            db.execute("DELETE FROM week_task WHERE owner=%s", (owner,))
    else:
        # main.writer locks the learner row and replays only the same request.
        current = view(db, owner, now).get("next")
        if not current or (current["task"], current["kind"]) != (cmd.task, cmd.kind):
            raise LookupError
        if cmd.action == "hint":
            if current["hint"]:
                raise LookupError
            db.execute(
                "UPDATE week_item SET hinted_at=%s WHERE task=%s AND kind=%s",
                (now, cmd.task, cmd.kind),
            )
        else:
            answer = cmd.value.strip()
            if not answer or (current["options"] and answer not in current["options"]):
                raise ValueError
            keys = db.execute(
                "SELECT question->'keys' AS keys FROM week_item WHERE task=%s AND kind=%s",
                (cmd.task, cmd.kind),
            ).fetchone()["keys"]
            correct = answer.casefold() in {k.strip().casefold() for k in keys}
            if not db.execute(
                """UPDATE week_item SET submitted_at=%s,correct=%s
               WHERE task=%s AND kind=%s AND submitted_at IS NULL""",
                (now, correct, cmd.task, cmd.kind),
            ).rowcount:
                raise LookupError
    return {"saved": True}
