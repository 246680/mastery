"""Account-scoped retrieval practice. Self ratings never update objective skill scores."""

import csv
import io
from datetime import timedelta
from typing import Literal

from psycopg.types.json import Jsonb
from pydantic import BaseModel, ConfigDict, Field

DAYS = (1, 3, 7, 14, 30)
TEN = timedelta(minutes=10)


class Command(BaseModel):
    model_config = ConfigDict(strict=True, extra="forbid")
    id: str
    version: int = Field(ge=1)
    action: Literal[
        "edit",
        "pause",
        "resume",
        "anki",
        "return",
        "check",
        "known",
        "hint",
        "forgot",
        "learn",
        "answer",
    ]
    value: str = Field(default="", max_length=1000)
    back: str = Field(default="", max_length=1000)


def english_error(db, owner, v, at, o, s):
    if not o or o["correct"]:
        return
    skill = o["skill"]
    entry = s.get("_word", {})
    word = entry.get("word", "affect")
    sense = entry.get("sense", "影响")
    quiz, answers = {
        "syntax": ("The team may ___ early. 填 leave 的正确形式。", ["leave"]),
        "meaning": ("The news had a lasting ___ on me. 填表示影响的名词。", ["effect"]),
        "spell": (
            f"不看词形，写出与「{sense}」对应的英语词或短语。",
            [word, *entry.get("variants", [])],
        ),
        "recognize": (
            f"反向回忆：哪个英语词表示「{sense}」？",
            [word, *entry.get("variants", [])],
        ),
        "apply": ("Changes might ___ our budget. 填表示影响的动词。", ["affect"])
        if word == "affect"
        else (f"从语境回忆表示「{sense}」的英语词。", [word]),
    }[skill]
    key = " / ".join(s["_keys"])
    if skill == "apply" and key == "effect":
        quiz, answers = (
            "The medicine had no ___ on pain. 填表示效果的名词。",
            ["effect"],
        )
    topic = f"{o['concept']}:{skill}:" + (s["_keys"][0] if skill == "apply" else "")
    source = f"{s.get('book', '改期通知')} · {skill} · {o['item']}"
    card = db.execute(
        """INSERT INTO memory(owner,topic,front,back,source,quiz,answers,due_at)
    VALUES (%s,%s,%s,%s,%s,%s,%s,%s) ON CONFLICT(owner,topic) DO UPDATE SET
    due_at=least(memory.due_at,excluded.due_at), level=0, version=memory.version+1
    RETURNING id""",
        (
            owner,
            topic,
            s["prompt"],
            key + "。" + s["_why"],
            source,
            quiz,
            answers,
            at + TEN,
        ),
    ).fetchone()["id"]
    db.execute(
        "INSERT INTO memory_evidence VALUES (%s,%s,%s)",
        (card, "english:" + str(v), o["answer"]),
    )
    return card


def backfill(db):
    from psycopg.rows import dict_row

    with db.cursor(row_factory=dict_row) as cur:
        rows = cur.execute(
            "SELECT * FROM english_turn WHERE observation->>'correct'='false' ORDER BY owner,version"
        ).fetchall()
        for r in rows:
            english_error(
                cur,
                r["owner"],
                r["version"],
                r["at"],
                r["observation"],
                r["checkpoint"],
            )


def fixed(db, owner, card, item, aid, result, due):
    first = item == "q1-v1"
    if not result["correct"]:
        db.execute(
            """INSERT INTO memory(id,owner,topic,front,back,source,quiz,answers,due_at)
        SELECT %s,%s,id,prompt,%s||explanation,%s,%s,%s,%s FROM item_version WHERE id=%s
        ON CONFLICT(id) DO UPDATE SET level=0,version=memory.version+1,due_at=excluded.due_at""",
            (
                card,
                owner,
                "影响。" if first else "affect。",
                "固定题 " + item,
                "Rain affects traffic. affects 在这里表示什么？"
                if first
                else "Costs can ___ demand. 填表示影响的动词。",
                ["影响", "影响到"] if first else ["affect"],
                due,
                item,
            ),
        )
        db.execute(
            "INSERT INTO memory_evidence VALUES (%s,%s,%s)",
            (card, aid, result["submitted_text"]),
        )
    else:
        db.execute(
            "UPDATE memory SET due_at=%s,version=version+1 WHERE id=%s", (due, card)
        )


def cards(db, owner, now):
    rows = db.execute(
        """SELECT m.*, coalesce(cc.goal_id,s.goal_id) AS goal_id,cc.module,ARRAY(SELECT origin||' · '||answer FROM memory_evidence WHERE card_id=m.id ORDER BY origin) AS evidence
    FROM memory m LEFT JOIN course_card cc ON cc.card=m.id
    LEFT JOIN quiz_attempt qa ON qa.memory_id=m.id LEFT JOIN quiz_draft qd ON qd.id=qa.draft
    LEFT JOIN quiz_job j ON j.id=qd.job LEFT JOIN source s ON s.id=j.source_id
    WHERE m.owner=%s AND m.mode<>'retired' ORDER BY due_at,id""",
        (owner,),
    ).fetchall()
    for c in rows:
        c.pop("answers")
        c["due"] = c["mode"] == "app" and c["due_at"] <= now
        c["due_at"] = c["due_at"].isoformat()
    return rows


def export(rows):
    buf = io.StringIO()
    writer = csv.writer(buf, delimiter="\t", lineterminator="\n")
    for c in rows:
        writer.writerow(
            [
                " ".join(v.split())
                for v in (c["id"], c["front"], c["back"], c["source"], "学有所成 错题")
            ]
        )
    return buf.getvalue()


def advance(c, cmd, now):
    a = cmd.action
    if a == "check":
        from courses import Unavailable, generate

        if (
            not c["topic"].startswith("course:")
            or not cmd.value.strip()
            or c["phase"] == "learn"
        ):
            raise ValueError
        if c["mode"] != "app" or c["due_at"] > now:
            raise TimeoutError
        verdict = generate(
            '只核对本次主动回忆与卡片参考答案的含义。接受等义表达，缺关键点则判错。只返回 {"correct":true,"feedback":"一句核对理由"}。',
            {"question": c["front"], "reference": c["back"], "submission": cmd.value},
        )
        if (
            type(verdict.get("correct")) != bool
            or not isinstance(verdict.get("feedback"), str)
            or not verdict["feedback"].strip()
        ):
            raise Unavailable
        ok = verdict["correct"]
        testing = c["phase"] != "recall"
        c["phase"] = "recall"
        advance(c, cmd.model_copy(update={"action": "known" if ok else "forgot"}), now)
        if testing and not ok:
            c.update(phase="learn", due_at=now)
        c["result"] = (
            ("AI 核对通过" if ok else "AI 核对未通过")
            + " · "
            + verdict["feedback"][:200]
        )
    elif a == "edit":
        if not cmd.value.strip() or not cmd.back.strip():
            raise ValueError
        c.update(front=cmd.value.strip(), back=cmd.back.strip())
    elif a == "anki" and c["mode"] != "anki":
        c["mode"] = "anki"
    elif a == "return" and c["mode"] == "anki":
        c.update(mode="app", phase="baseline", level=0, misses=0, due_at=now, result="")
    elif a == "pause" and c["mode"] == "app":
        c["mode"] = "paused"
    elif a == "resume" and c["mode"] == "paused":
        c["mode"] = "app"
    elif c["mode"] != "app" or c["due_at"] > now:
        raise TimeoutError
    elif a == "learn" and c["phase"] == "learn":
        c.update(phase="test", result="")
    elif a == "answer" and c["phase"] in ("baseline", "test") and cmd.value.strip():
        ok = cmd.value.strip().casefold() in [x.casefold() for x in c["answers"]]
        c.update(
            result="实测正确" if ok else "实测未通过，请重学",
            phase="recall" if ok else "learn",
            misses=0,
            level=int(ok),
            due_at=now + (timedelta(days=1) if ok else TEN),
        )
    elif c["phase"] == "recall" and a in ("known", "hint", "forgot"):
        c["result"] = "卡片自评"
        if a == "forgot":
            c.update(misses=c["misses"] + 1, level=0, due_at=now + TEN)
            if c["misses"] >= 2:
                c.update(phase="learn", due_at=now)
        elif a == "hint":
            c.update(misses=0, level=0, due_at=now + timedelta(days=1))
        else:
            c.update(
                misses=0,
                due_at=now + timedelta(days=DAYS[min(c["level"], 4)]),
                level=min(5, c["level"] + 1),
            )
    else:
        raise ValueError


def review_node(flow):
    card = flow["state"]
    advance(card, flow["review"], flow["reviewed_at"])
    return {"state": card}


def apply(db, owner, cmd, now, graph):
    c = db.execute(
        "SELECT * FROM memory WHERE owner=%s AND id=%s AND version=%s AND mode<>'retired' FOR UPDATE",
        (owner, cmd.id, cmd.version),
    ).fetchone()
    if not c:
        raise LookupError
    c = graph.invoke({"state": c, "review": cmd, "reviewed_at": now})["state"]
    c["version"] += 1
    db.execute(
        """UPDATE memory SET front=%(front)s,back=%(back)s,version=%(version)s,level=%(level)s,
    misses=%(misses)s,mode=%(mode)s,phase=%(phase)s,due_at=%(due_at)s,result=%(result)s WHERE id=%(id)s""",
        c,
    )
    db.execute(
        """UPDATE review_state SET owner_mode=%s,due_at=%s,version=version+1 WHERE card_id=%s""",
        (c["mode"] if c["phase"] == "recall" else "memory", c["due_at"], cmd.id),
    )
    db.execute(
        "INSERT INTO memory_event(card_id,version,at,action,detail) VALUES (%s,%s,%s,%s,%s)",
        (
            cmd.id,
            c["version"],
            now,
            cmd.action,
            Jsonb(
                {
                    **cmd.model_dump(),
                    "result": c["result"],
                    "due": c["due_at"].isoformat(),
                }
            ),
        ),
    )
    return {"version": c["version"]}
