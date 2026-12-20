"""P06: deterministic, evidence-based English turns in the teaching graph."""

import re
from datetime import UTC
from typing import Literal

import followup
import memory
from psycopg.types.json import Jsonb
from pydantic import BaseModel, ConfigDict, Field

RULE = "english-2"
SKILLS = {
    "recognize": "识词",
    "spell": "拼写",
    "apply": "语境",
    "syntax": "句法",
    "meaning": "辨义",
}
CAUSES = {"syntax": "情态动词后结构", "meaning": "近形词混淆", "uncertain": "待辨因"}
LEVELS = {"recognize": 1, "spell": 1.2, "apply": 1.4, "syntax": 1, "meaning": 1}
TASKS = {
    "recognize2": (
        "在 affect turnout 中，affect 表示什么？",
        ["统计", "影响", "登记"],
        "影响",
        "这里指影响到场人数。",
    ),
    "recognize3": (
        "Which word is closest to affect in 'affect travel'?",
        ["cancel", "influence", "allow"],
        "influence",
        "这里 affect 与 influence 近义。",
    ),
    "spell2": (
        "请拼出本课表示影响的动词：Delays often ___ our plans.",
        [],
        "affect",
        "复数主语后用原形 affect。",
    ),
    "spell3": (
        "写出本课表示影响的动词：Will rain ___ the event?",
        [],
        "affect",
        "will 引导的疑问句用原形 affect。",
    ),
    "guide": (
        "The delay may ___ attendance. 要表达延期可能影响出席人数，你会怎样填？",
        ["affect", "effect"],
        "affect",
        "may 后接动词原形，本句用 affect 表示影响。",
    ),
    "transfer": (
        "The weather may ___ our journey.",
        ["effect", "affect"],
        "affect",
        "may 后用动词原形 affect。",
    ),
    "syntax": (
        "The meeting may ___ late.",
        ["starts", "start"],
        "start",
        "情态动词 may 后接原形 start。",
    ),
    "meaning": (
        "The change had an immediate ___ on sales.",
        ["effect", "affect"],
        "effect",
        "此处需要表示结果的名词 effect。",
    ),
    "syntax_drill": (
        "We may ___ the date.",
        ["changed", "change"],
        "change",
        "may 后接原形 change。",
    ),
    "meaning_drill": (
        "The new rule had little ___ on costs.",
        ["affect", "effect"],
        "effect",
        "little 修饰表示影响的名词 effect。",
    ),
    "context": (
        "Noise can ___ sleep.",
        ["effect", "affect"],
        "affect",
        "can 后接动词原形 affect。",
    ),
    "context2": (
        "The new schedule could ___ attendance.",
        ["affect", "effect"],
        "affect",
        "could 后用动词原形 affect。",
    ),
    "context3": (
        "The delay had a serious ___ on costs.",
        ["affect", "effect"],
        "effect",
        "形容词 serious 修饰表示影响的名词 effect。",
    ),
}

CONTEXTS = {
    "cancel": (
        "The match is off. Please ___ our booking.",
        ["confirm", "cancel"],
        "比赛已取消，需要取消预订。",
    ),
    "colour": ("Blue is my favourite ___.", ["colour", "delay"], "blue 是一种颜色。"),
    "effect": (
        "The new rule had no ___ on prices.",
        ["effect", "affect"],
        "no 后需要名词 effect。",
    ),
    "notice": (
        "Read the ___ on the board before you enter.",
        ["colour", "notice"],
        "此处指公告板上的通知。",
    ),
    "delay": (
        "Due to a two-hour ___, we missed the train.",
        ["delay", "colour"],
        "这里指两小时的延误。",
    ),
}


class Command(BaseModel):
    model_config = ConfigDict(extra="forbid", strict=True)
    action: Literal[
        "tutor",
        "exam",
        "retest",
        "answer",
        "hint",
        "explain",
        "retell",
        "next",
        "correct",
        "menu",
    ]
    version: int = Field(ge=0)
    value: str = Field(default="", max_length=500)


def normalize(value):
    return " ".join(value.casefold().split())


def replay(events):
    """One row per initial attempt. Repeat exposures and self-reports are excluded."""
    groups = {}
    seen = set()
    for row in events:
        item = row["observation"]
        identity = (item["skill"], item["item"])
        if identity in seen or item["item"] == "spell_drill":
            continue
        seen.add(identity)
        groups.setdefault(item["skill"], []).append(row)
    scores = []
    for skill, rows in groups.items():
        window = rows[-10:]
        last = window[-1]["at"]
        total = earned = 0
        dates = set()
        independent = False
        for row in window:
            obs = row["observation"]
            day = row["at"].astimezone(UTC).date()
            weight = obs["difficulty"] * 2 ** (
                -((last - row["at"]).total_seconds() / 86400) / 14
            )
            total += weight
            if obs["correct"]:
                earned += weight * (0.5 if obs["hints"] else 1)
                if not obs["hints"] and any(d < day for d in dates):
                    independent = True
            dates.add(day)
        score = 100 * earned / total
        status = (
            "证据不足"
            if len(window) < 3
            else ("可推进" if score >= 80 and independent else "待巩固")
        )
        scores.append(
            {
                "skill": SKILLS[skill],
                "count": len(window),
                "score": round(score, 1),
                "status": status,
                "events": [row["version"] for row in window],
            }
        )
    return scores


def load(db, owner):
    last = db.execute(
        "SELECT checkpoint FROM english_turn WHERE owner=%s ORDER BY version DESC LIMIT 1",
        (owner,),
    ).fetchone()
    return (
        last["checkpoint"]
        if last
        else {"version": 0, "stage": "menu", "concept": "affect"}
    )


def history(db, owner, concept):
    return db.execute(
        """SELECT version,at,observation FROM english_turn WHERE owner=%s
        AND observation IS NOT NULL AND observation->>'concept'=%s ORDER BY version""",
        (owner, concept),
    ).fetchall()


def view(db, owner, state=None):
    state = state or load(db, owner)
    visible = {
        k: v for k, v in state.items() if not k.startswith("_") and k != "concept"
    }
    if state["stage"] == "question":
        visible.pop("records", None)
    if state["stage"] == "probe":
        visible.pop("first_correct", None)
    visible["books"] = db.execute(
        "SELECT book,count(*) AS size FROM vocabulary GROUP BY book ORDER BY book"
    ).fetchall()
    visible["scores"] = (
        replay(history(db, owner, state["concept"]))
        if state["stage"] in ("feedback", "done")
        else []
    )
    return visible


def word_for(db, owner, book):
    # Resume the least practised sense, beginning CET4 with the shared example.
    row = db.execute(
        """SELECT v.* FROM vocabulary v LEFT JOIN (
        SELECT checkpoint->>'_entry' AS entry,count(*) AS uses FROM english_turn
        WHERE owner=%s AND command->>'action'='exam' GROUP BY 1
    ) used ON used.entry=v.id::text WHERE v.book=%s
    ORDER BY coalesce(used.uses,0), (v.word='affect') DESC,v.id LIMIT 1""",
        (owner, book),
    ).fetchone()
    if not row:
        raise ValueError("unknown book")
    distractors = db.execute(
        """SELECT sense FROM vocabulary WHERE book=%s AND word<>%s
        AND sense NOT IN (SELECT sense FROM vocabulary WHERE word=%s)
        GROUP BY sense ORDER BY min(abs(id-%s)),sense LIMIT 3""",
        (book, row["word"], row["word"], row["id"]),
    ).fetchall()
    return {**row, "distractors": [r["sense"] for r in distractors]}


def ask(s, item):
    s.update(stage="question", item=item, hints=[], options=[])
    if item in TASKS:
        prompt, options, key, why = TASKS[item]
        s.update(prompt=prompt, options=options, _keys=[key], _why=why)
        return
    entry = s["_word"]
    word, sense = entry["word"], entry["sense"]
    if item == "recognize":
        options = list(entry["distractors"])
        options.insert(entry["id"] % (len(options) + 1), sense)
        s.update(
            prompt=f"请选择 {word} 的一个正确义项。",
            options=options,
            _keys=[sense],
            _why=f"{word} 表示{sense}。",
        )
    else:
        if item == "apply":
            prompt, options, why = CONTEXTS[word]
            s.update(prompt=prompt, options=options, _keys=[word], _why=why)
            return
        elif item == "spell_drill":
            prompt = f"不看原词再拼一次：{sense}（{len(word)} 个字符）"
        else:
            prompt = f"独立拼写本轮学过的词：{sense}"
        s.update(
            prompt=prompt,
            _keys=[word, *entry["variants"]],
            _why=f"本义项的词形为 {word}。",
        )


def feedback(s, stage, notice):
    s.update(stage=stage, notice=notice, options=[], hints=[])


def absolute_noun_claim(text):
    # "Not always a noun" is a valid qualification.
    return bool(
        re.search(
            r"(?<![a-z])effect(?![a-z])\s*(?:(?:is\s+)?always\s+(?:a\s+)?noun\b|(?:永远|总是|只能|一定)\s*(?:都)?(?:是|作|为)?\s*名词)",
            text,
            re.IGNORECASE,
        )
    )


def retell_check(text):
    lower = normalize(text)
    if absolute_noun_claim(lower):
        return "请修正绝对化说法。effect 也可作动词，请限定在本句的常见义。"
    if (
        "may" not in lower
        or not any(k in lower for k in ("动词原形", "原形动词", "原形", "base form"))
        or re.search(r"(不接|不用|不能|不需要).{0,4}原形", lower)
    ):
        return "还缺少结构依据，请说明 may 后需要哪种动词形式。"
    if re.search(r"affect.{0,4}(不表示|没有|不是|does not)|应选\s*effect\b", lower):
        return "请重新核对本句表示影响的动词，注意两个词的首字母。"
    if not re.search(r"(?<![a-z])affect(?![a-z])", lower) or not any(
        k in lower for k in ("影响", "influence", "impact")
    ):
        return "结构已经说明，再写出本句选用的动词及其含义。"
    return ""


def begin(s, cmd, entry):
    version = s["version"]
    s.clear()
    s.update(
        version=version,
        concept="affect",
        errors=[],
        records=[],
        cause="",
        retellings=[],
    )
    if cmd.action == "tutor":
        s["role"] = "导师"
        ask(s, "guide")
    else:
        s.update(
            role="考官",
            _word=entry,
            _entry=entry["id"],
            book=entry["book"],
            chapter=entry["chapter"],
            pos=entry["pos"],
            source=entry["revision"],
            concept="affect" if entry["word"] == "affect" else str(entry["id"]),
        )
        ask(s, "recognize")


def respond(s, value):
    item = s["item"]
    if not value.strip() or (s["options"] and value not in s["options"]):
        raise ValueError("invalid answer")
    correct = normalize(value) in [normalize(x) for x in s["_keys"]]
    if item == "guide" and s["stage"] == "question":
        s["first"] = value
        s["first_correct"] = correct
        s["stage"] = "probe"
        s["notice"] = "想一想：这里要描述一个动作，还是给一个结果命名？请再选一次。"
    elif item == "guide":
        s["revision"] = value
        s["used_hints"] = len(s["hints"])
        feedback(s, "retell", s["_why"] + " 请用自己的话复述句法和词义依据。")
        return None
    skill = {
        "guide": "apply",
        "transfer": "apply",
        "context": "apply",
        "context2": "apply",
        "context3": "apply",
    }.get(item, item.removesuffix("_drill").rstrip("23"))
    obs = {
        "item": item,
        "skill": skill,
        "concept": s["concept"],
        "answer": value,
        "correct": correct,
        "difficulty": LEVELS[skill],
        "hints": len(s["hints"]),
    }
    if item == "guide":
        return obs
    s["records"].append(
        {
            "answer": value,
            "correct": correct,
            "why": s["_why"],
            "skill": SKILLS[skill],
            "hints": len(s["hints"]),
        }
    )
    if not correct and skill not in s["errors"]:
        s["errors"].append(skill)
    notice = ("回答正确。" if correct else "再核对一下。") + s["_why"]
    next_item = None
    if item.startswith("recognize"):
        next_item = "spell" + item[len("recognize") :]
    elif item in ("spell2", "spell3"):
        next_item = "context" + item[-1]
    elif item == "spell":
        word = s["_word"]["word"]
        if word == "affect":
            next_item = "context"
        elif word in CONTEXTS and (word != "delay" or s["pos"] == "n."):
            next_item = "apply"
        else:
            notice += " 该义项暂无配套语境题，本轮只统计识词与拼写。"
            if not correct:
                next_item = "spell_drill"
    elif item in ("transfer", "context", "context2", "context3") and (
        not correct or not s.get("first_correct", True)
    ):
        s["cause"] = "uncertain"
        notice += " 可能混淆了词性或词义，先做两道辨别题。"
        next_item = "syntax"
    elif item == "syntax":
        s["_syntax"] = correct
        next_item = "meaning"
    elif item == "meaning":
        cause = (
            "syntax"
            if not s["_syntax"]
            else ("meaning" if not correct else "uncertain")
        )
        s["cause"] = cause
        s["diagnosis"] = (
            "句法"
            + ("通过" if s["_syntax"] else "未通过")
            + "，辨义"
            + ("通过" if correct else "未通过")
        )
        next_item = None if cause == "uncertain" else cause + "_drill"
    if (
        item
        in (
            "apply",
            "context",
            "context2",
            "context3",
            "meaning",
            "meaning_drill",
            "syntax_drill",
        )
        and not next_item
        and "spell" in s["errors"]
    ):
        next_item = "spell_drill"
        notice += " 拼写需要加练，请独立再拼一次。"
    if item.startswith("spell") and item != "spell_drill" and not correct:
        notice += " 候选错因：词形记忆或输入失误，稍后复测拼写。"
    if item == "spell_drill":
        notice += (
            " 换提示后拼写通过，保留首次失误。"
            if correct
            else " 再次拼错，优先补词形。"
        )
    s["next"] = next_item
    feedback(s, "feedback" if next_item else "done", notice)
    return obs


def teach(flow):
    s = flow["state"]
    cmd = flow["english"]
    stage = s["stage"]
    action = cmd.action
    obs = None
    if action in ("tutor", "exam", "retest") and stage in ("menu", "done"):
        begin(s, cmd, flow.get("entry"))
        if action == "retest":
            ask(s, flow["transfer"])
    elif action == "menu":
        s["stage"] = "menu"
    elif action == "answer" and stage in ("question", "probe"):
        obs = respond(s, cmd.value)
    elif (
        action == "hint"
        and stage == "question"
        and s["item"] in ("transfer", "context2", "context3")
        and len(s["hints"]) < 2
    ):
        clues = ["先判断空格处需要名词还是动词。", "留意空格前的情态动词或形容词。"]
        s["hints"].append(clues[len(s["hints"])])
    elif action == "hint" and stage == "probe" and len(s["hints"]) < 2:
        clues = ["先看 may 后面要接哪一类词。", "情态动词后接原形；找表示影响的动词。"]
        s["hints"].append(clues[len(s["hints"])])
    elif action == "explain" and stage == "probe":
        s["used_hints"] = len(s["hints"])
        feedback(s, "retell", s["_why"] + " 请说说为什么这样填。")
    elif action == "retell" and stage == "retell" and cmd.value.strip():
        issue = retell_check(cmd.value)
        s["retellings"].append({"text": cmd.value, "issue": issue})
        if issue:
            s["notice"] = issue
        else:
            s["notice"] = "已覆盖结构和词义，请在新情境中独立判断。"
            ask(s, flow.get("transfer", "transfer"))
    elif action == "next" and stage == "feedback":
        ask(s, s["next"])
        s["notice"] = ""
    elif (
        action == "correct"
        and stage in ("feedback", "done")
        and s.get("diagnosis")
        and cmd.value in CAUSES
    ):
        s["cause"] = cmd.value
        s["next"] = (
            (
                "spell_drill"
                if "spell" in s["errors"] and s["item"] != "spell_drill"
                else None
            )
            if cmd.value == "uncertain"
            else cmd.value + "_drill"
        )
        feedback(
            s, "feedback" if s["next"] else "done", "已按你的复核调整加练，原答保留。"
        )
    else:
        raise ValueError("invalid transition")
    s["version"] += 1
    return {"state": s, "observation": obs}


def execute(db, owner, cmd, now, graph):
    s = load(db, owner)
    if s["version"] != cmd.version:
        raise LookupError("stale")
    entry = word_for(db, owner, cmd.value) if cmd.action == "exam" else None
    transfer = "transfer"
    if cmd.action == "retest":
        entry = db.execute(
            "SELECT * FROM vocabulary WHERE book='示例' AND word='affect'"
        ).fetchone()
        entry["distractors"] = []
        used = {r["observation"]["item"] for r in history(db, owner, "affect")}
        transfer = "recognize3" if "recognize2" in used else "recognize2"
    if cmd.action == "retell":
        used = {r["observation"]["item"] for r in history(db, owner, "affect")}
        transfer = next(
            (key for key in ("transfer", "context2", "context3") if key not in used),
            "transfer",
        )
    original_options = list(s.get("options", []))
    result = graph.invoke(
        {"state": s, "english": cmd, "entry": entry, "transfer": transfer}
    )
    state = result["state"]
    observation = result["observation"]
    if observation and (
        observation["item"] == "spell_drill"
        or any(
            r["observation"]["item"] == observation["item"]
            for r in history(db, owner, state["concept"])
        )
    ):
        state["repeat"] = True
    else:
        state["repeat"] = False
    db.execute(
        "INSERT INTO english_turn VALUES (%s,%s,%s,%s,%s,%s,%s)",
        (
            owner,
            state["version"],
            now,
            Jsonb(cmd.model_dump()),
            Jsonb(observation) if observation else None,
            Jsonb(state),
            RULE,
        ),
    )
    card = memory.english_error(db, owner, state["version"], now, observation, state)
    if card and state["concept"] == "affect" and not state["repeat"]:
        followup.assign(
            db,
            owner,
            now,
            observation["skill"],
            observation["item"],
            state["prompt"],
            original_options,
            state["_keys"],
            observation["hints"],
            card,
        )
    return view(db, owner, state)
