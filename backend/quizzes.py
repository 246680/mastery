"""Private source quizzes. The provider never receives an account or DB handle."""

import json
import re
import subprocess
import sys
import time
from pathlib import Path
from typing import Literal

import psycopg
from psycopg.rows import dict_row
from psycopg.types.json import Jsonb
from pydantic import BaseModel, ConfigDict, Field

from tutor_provider import MODEL, REV


class Job(BaseModel):
    model_config = ConfigDict(extra="forbid", strict=True)
    source_id: str
    version: int = Field(ge=1)
    position: int = Field(ge=0)
    skill: Literal["detail", "application"]
    difficulty: Literal["basic", "advanced"]


class Answer(BaseModel):
    model_config = ConfigDict(extra="forbid", strict=True)
    item: str
    picked: int = Field(ge=0, le=3)


class QuizProvider:
    def generate(self, payload):
        root = Path(__file__).resolve().parent
        r = subprocess.run(
            [sys.executable, str(root / "tutor_provider.py")],
            cwd=root / ".deps",
            input=json.dumps(payload),
            text=True,
            encoding="utf8",
            capture_output=True,
            timeout=145,
            check=True,
        )
        return json.loads(r.stdout.splitlines()[-1])


def enqueue(db, owner, cmd):
    key = (owner, cmd.source_id, cmd.version, cmd.position, cmd.skill, cmd.difficulty)
    if not db.execute(
        "SELECT 1 FROM passage WHERE owner=%s AND source_id=%s AND version=%s AND position=%s AND length(body)>=8 FOR SHARE",
        key[:4],
    ).fetchone():
        raise LookupError
    old = db.execute(
        """SELECT id FROM quiz_job WHERE owner=%s AND source_id=%s AND version=%s AND position=%s AND skill=%s AND difficulty=%s
    AND state IN ('queued','running','review','published')""",
        key,
    ).fetchone()
    if old:
        return old
    if (
        db.execute(
            "SELECT count(*) n FROM quiz_job WHERE owner=%s AND created>now()-interval '24 hours'",
            (owner,),
        ).fetchone()["n"]
        >= 20
    ):
        raise OverflowError
    return db.execute(
        """INSERT INTO quiz_job(owner,source_id,version,position,skill,difficulty,provider,model)
    VALUES (%s,%s,%s,%s,%s,%s,%s,%s) RETURNING id""",
        (*key, REV, MODEL),
    ).fetchone()


def normalize(text):
    return re.sub(r"[\W_]+", "", text.casefold())


def check(q, body):
    choices = q["choices"]
    key = q["correct_choice_index"]
    if (
        not q["evidence"].strip()
        or q["evidence"] not in body
        or not q["reason"].strip()
    ):
        raise ValueError("citation")
    if (
        len(choices) != 4
        or len({normalize(x) for x in choices}) != 4
        or not 0 <= key < 4
        or not all(normalize(x) for x in choices)
    ):
        raise ValueError("choices")
    matches = [
        i
        for i, x in enumerate(choices)
        if re.search(
            r"(?<![a-z0-9])" + re.escape(x.strip()) + r"(?![a-z0-9])",
            q["evidence"],
            re.IGNORECASE,
        )
    ]
    if matches != [key]:
        raise ValueError("answer conflicts with evidence")
    if len(q["prompt"].strip()) < 12:
        raise ValueError("prompt")
    return q


def work(url, provider=None):
    def connect():
        return psycopg.connect(url, row_factory=dict_row)

    with connect() as db:
        db.execute(
            "UPDATE quiz_job SET state='failed',error='lease' WHERE state='running' AND lease<now() AND tries>=2"
        )
        j = db.execute("""UPDATE quiz_job SET tries=tries+1,state='running',lease=now()+interval '3 minutes'
         WHERE id=(SELECT id FROM quiz_job WHERE tries<2 AND (state='queued' OR (state='running' AND lease<now())) ORDER BY created LIMIT 1 FOR UPDATE SKIP LOCKED)
         RETURNING *""").fetchone()
        if not j:
            return False
        passage = db.execute(
            "SELECT body FROM passage WHERE source_id=%s AND version=%s AND position=%s",
            (j["source_id"], j["version"], j["position"]),
        ).fetchone()
    if not passage:
        return True
    body = passage["body"]
    payload = {
        k: j[k] for k in ("source_id", "position", "skill", "difficulty", "tries")
    }
    payload.update(body=body, locale="zh" if re.search("[一-鿿]", body) else "en")
    started = time.monotonic()
    error = ""
    tokens = 0
    drafts = []
    try:
        response = (provider or QuizProvider()).generate(payload)
        tokens = int(response["tokens"])
        for q in response["questions"][:3]:
            try:
                drafts.append(check(q, body))
            except ValueError:
                continue
        if not drafts:
            error = "invalid"
    except (subprocess.TimeoutExpired, TimeoutError):
        error = "timeout"
    except (
        ValueError,
        KeyError,
        TypeError,
        IndexError,
        OSError,
        subprocess.CalledProcessError,
    ):
        error = "provider"
    ms = int((time.monotonic() - started) * 1000)
    with connect() as db:
        if not db.execute(
            "SELECT 1 FROM quiz_job WHERE id=%s AND tries=%s AND state='running' FOR UPDATE",
            (j["id"], j["tries"]),
        ).fetchone():
            return True
        existing = {
            normalize(r["prompt"])
            for r in db.execute(
                "SELECT prompt FROM quiz_draft d JOIN quiz_job j ON j.id=d.job WHERE owner=%s AND status IN ('pending','approved')",
                (j["owner"],),
            )
        }
        count = 0
        facts = set()
        for q in drafts if not error else []:
            prompt = normalize(q["prompt"])
            fact = (
                normalize(q["evidence"]),
                normalize(q["choices"][q["correct_choice_index"]]),
            )
            if prompt in existing or fact in facts:
                continue
            facts.add(fact)
            existing.add(prompt)
            db.execute(
                "INSERT INTO quiz_draft(job,prompt,choices,answer,evidence,reason) VALUES (%s,%s,%s,%s,%s,%s)",
                (
                    j["id"],
                    q["prompt"],
                    Jsonb(q["choices"]),
                    q["correct_choice_index"],
                    q["evidence"],
                    q["reason"],
                ),
            )
            count += 1
        state = (
            "review" if count else "queued" if error and j["tries"] < 2 else "failed"
        )
        db.execute(
            "UPDATE quiz_job SET state=%s,error=%s,elapsed_ms=elapsed_ms+%s,tokens=tokens+%s,cost_usd=%s WHERE id=%s",
            (
                state,
                "" if count else error or "duplicate",
                ms,
                tokens,
                None if MODEL == "deepseek-flash" else 0,
                j["id"],
            ),
        )
    return True


JOIN = """ FROM quiz_draft d JOIN quiz_job j ON j.id=d.job
 JOIN passage p ON (p.owner,p.source_id,p.version,p.position)=(j.owner,j.source_id,j.version,j.position)
 JOIN source s ON s.id=j.source_id """


def review(db, id, action, reviewer, reason):
    if not reviewer.strip() or not reason.strip():
        raise ValueError("填写审核人和依据")
    r = db.execute(
        "SELECT d.*,j.owner,j.source_id,j.position,j.version,j.skill,p.body"
        + JOIN
        + "WHERE d.id=%s FOR UPDATE OF j,d FOR SHARE OF p",
        (id,),
    ).fetchone()
    if not r or r["status"] != ("approved" if action == "withdraw" else "pending"):
        raise ValueError("来源已失效或状态不允许")
    item = r["item"]
    if action == "approve":
        check({**r, "correct_choice_index": r["answer"]}, r["body"])
        db.execute("SELECT id FROM account WHERE id=%s FOR UPDATE", (r["owner"],))
        if any(
            normalize(x["prompt"]) == normalize(r["prompt"])
            for x in db.execute(
                "SELECT prompt FROM quiz_draft d JOIN quiz_job j ON j.id=d.job WHERE owner=%s AND status='approved'",
                (r["owner"],),
            )
        ):
            raise ValueError("重复题")
        item = "dt-" + id
        opts = [{"id": str(i), "text": o} for i, o in enumerate(r["choices"])]
        db.execute(
            "INSERT INTO item_version VALUES (%s,%s,%s,%s,%s,%s,%s,'{}',true)",
            (
                item,
                r["source_id"],
                r["skill"],
                r["prompt"],
                Jsonb(opts),
                str(r["answer"]),
                r["reason"],
            ),
        )
        db.execute(
            "INSERT INTO item_basis VALUES (%s,%s,%s,%s)",
            (item, r["source_id"], r["version"], r["position"]),
        )
    elif action == "withdraw":
        db.execute("UPDATE item_version SET active=false WHERE id=%s", (item,))
        db.execute(
            "UPDATE memory SET mode='retired',version=version+1 WHERE topic=%s",
            ("quiz:" + id,),
        )
    db.execute(
        "INSERT INTO quiz_review(draft,action,reviewer,reason) VALUES (%s,%s,%s,%s)",
        (id, action, reviewer, reason),
    )
    status = {"approve": "approved", "reject": "rejected", "withdraw": "withdrawn"}[
        action
    ]
    db.execute(
        "UPDATE quiz_draft SET status=%s,item=%s,reviewer=%s,decision=%s,reviewed_at=now() WHERE id=%s",
        (status, item, reviewer, reason, id),
    )
    db.execute(
        """UPDATE quiz_job SET state=(SELECT CASE WHEN bool_or(status='approved') THEN 'published'
    WHEN bool_or(status='pending') THEN 'review' ELSE 'closed' END FROM quiz_draft WHERE job=%s) WHERE id=%s""",
        (r["job"], r["job"]),
    )


def pool(db, owner, goal_id=""):
    jobs = db.execute(
        "SELECT j.id,j.state,j.skill,j.difficulty,j.error,j.tries,s.name,j.source_id,j.version,j.position FROM quiz_job j JOIN source s ON s.id=j.source_id WHERE j.owner=%s AND (%s='' OR s.goal_id=%s) ORDER BY created DESC LIMIT 30",
        (owner, goal_id, goal_id),
    ).fetchall()
    rows = db.execute(
        """SELECT d.item,i.prompt,i.options,s.name,j.source_id,j.version,j.position,j.skill,
    a.correct,a.picked,a.diagnosis,CASE WHEN a.draft IS NOT NULL THEN i.answer END AS solution,
    CASE WHEN a.draft IS NOT NULL THEN i.explanation END AS reason,
    CASE WHEN a.draft IS NOT NULL THEN d.evidence END AS evidence"""
        + JOIN
        + """
    JOIN item_version i ON i.id=d.item LEFT JOIN quiz_attempt a ON a.draft=d.id
    WHERE j.owner=%s AND (%s='' OR s.goal_id=%s) AND i.active AND d.status='approved' ORDER BY a.at DESC NULLS LAST,j.created,d.id""",
        (owner, goal_id, goal_id),
    ).fetchall()
    if jobs and jobs[0]["state"] == "failed":
        rows.sort(key=lambda r: r["picked"] is None and r["skill"] != jobs[0]["skill"])
    return {
        "jobs": jobs,
        "available": sum(x["picked"] is None for x in rows),
        "next": next((x for x in rows if x["picked"] is None), None),
        "history": [x for x in rows if x["picked"] is not None][:20],
    }


def diagnose(flow):
    r = flow["state"]
    return {
        "message": "原文依据匹配"
        if r["correct"]
        else (
            "你选择了「" + r["picked"] + "」，请与原文中的「" + r["answer"] + "」对照。"
        )
        + (
            "细节辨认偏差，核对原句中的对象、时间或地点。"
            if r["skill"] == "detail"
            else "应用条件可能遗漏，重看原句的适用范围。"
        )
    }


def submit(db, owner, c, now, graph):
    r = db.execute(
        "SELECT d.id,i.prompt,i.options,i.answer,i.explanation,j.skill,s.name,d.evidence"
        + JOIN
        + """JOIN item_version i ON i.id=d.item
    WHERE d.item=%s AND j.owner=%s AND d.status='approved' AND i.active FOR SHARE OF d,i""",
        (c.item, owner),
    ).fetchone()
    if (
        not r
        or db.execute(
            "SELECT 1 FROM quiz_attempt WHERE draft=%s", (r["id"],)
        ).fetchone()
    ):
        raise LookupError
    correct = int(r["answer"]) == c.picked
    diagnosis = graph.invoke(
        {
            "quiz": True,
            "state": {
                "skill": r["skill"],
                "correct": correct,
                "picked": r["options"][c.picked]["text"],
                "answer": r["options"][int(r["answer"])]["text"],
            },
        }
    )["message"]
    card = None
    if not correct:
        key = r["options"][int(r["answer"])]["text"]
        card = db.execute(
            """INSERT INTO memory(owner,topic,front,back,source,quiz,answers,due_at)
        VALUES (%s,%s,%s,%s,%s,%s,%s,%s+interval '10 minutes') RETURNING id""",
            (
                owner,
                "quiz:" + r["id"],
                r["prompt"],
                key + " · " + r["explanation"],
                r["name"],
                "根据材料补全或回答："
                + re.sub(re.escape(key), "___", r["evidence"], flags=re.IGNORECASE)
                if key.casefold() in r["evidence"].casefold()
                else r["prompt"],
                [key],
                now,
            ),
        ).fetchone()["id"]
        db.execute(
            "INSERT INTO memory_evidence VALUES (%s,%s,%s)",
            (card, c.item, r["options"][c.picked]["text"]),
        )
    db.execute(
        "INSERT INTO quiz_attempt VALUES (%s,%s,%s,%s,%s,%s)",
        (r["id"], c.picked, correct, diagnosis, now, card),
    )
    return {"item": c.item, "graded": True}
