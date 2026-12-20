"""Extractive maps and grounded self-explanation. No model or network required."""

import re
from typing import Literal

import library
from english import absolute_noun_claim
from psycopg.types.json import Jsonb
from pydantic import Field


class Change(library.Scope):
    kind: Literal["auto", "recall"]
    revision: int = Field(ge=0)
    action: Literal["start", "edit", "accept", "undo"]
    text: str = Field(default="", max_length=6000, pattern=r"^[^\x00]*$")
    index: int = Field(default=0, ge=0)


def node(title, passage=None, tip="", replacement=""):
    return {
        "title": title,
        "chapter": passage["chapter"] if passage else "待核对",
        "position": passage["position"] if passage else None,
        "page": passage["page"] if passage else None,
        "paragraph": passage["paragraph"] if passage else None,
        "tip": tip,
        "replacement": replacement,
    }


def explain(flow):
    passages, lines = flow["outline"]
    if not lines:
        # Sample across the whole document, including its last passage.
        n = len(passages)
        chosen = (
            passages if n <= 48 else [passages[i * (n - 1) // 47] for i in range(48)]
        )
        nodes = [node(p["body"], p) for p in chosen]
    else:
        indexed = [(p, library.tokens(p["body"])) for p in passages]
        nodes = []
        for line in lines:
            words = library.tokens(line)
            p, match = max(indexed, key=lambda entry: len(words & entry[1]))
            if not words & match:
                nodes.append(node(line))
                continue
            tip = "请对照原段核实条件和措辞，词语重合不能证明复述正确。"
            suggestion = p["body"]
            if absolute_noun_claim(line):
                evidence = next(
                    (
                        r
                        for r, _ in indexed
                        if re.search(
                            r"\beffect\b.{0,30}(?:as a noun|作名词|是名词)",
                            r["body"],
                            re.IGNORECASE,
                        )
                    ),
                    None,
                )
                if evidence:
                    p = evidence
                    tip = (
                        "「永远」超出了原文范围。这里只说明当前语境，不能推断所有用法。"
                    )
                    suggestion = "在本段语境中，effect 用作名词。"
            nodes.append(node(line, p, tip, suggestion))
    return {"state": {"nodes": nodes}}


def read(db, owner, id, version, kind):
    source = db.execute(
        """SELECT s.name FROM source s JOIN source_job j ON s.id=j.source_id
        WHERE s.owner=%s AND s.id=%s AND s.version=%s AND j.state='ready'""",
        (owner, id, version),
    ).fetchone()
    if not source:
        raise LookupError
    rows = db.execute(
        """SELECT revision,previous,nodes FROM map_revision
        WHERE owner=%s AND source_id=%s AND version=%s AND kind=%s
        ORDER BY revision DESC LIMIT 1""",
        (owner, id, version, kind),
    ).fetchone()
    result = {
        "id": id,
        "version": version,
        "kind": kind,
        "name": source["name"],
        "revision": 0,
        "previous": 0,
        "nodes": [],
        "original": [],
    }
    if rows:
        result.update(rows)
        result["original"] = db.execute(
            """SELECT nodes FROM map_revision
          WHERE owner=%s AND source_id=%s AND version=%s AND kind=%s AND revision=1""",
            (owner, id, version, kind),
        ).fetchone()["nodes"]
    return result


def change(db, owner, c, graph):
    key = (owner, c.id, c.version, c.kind)
    current = read(db, *key)
    if current["revision"] != c.revision:
        raise LookupError
    prev = c.revision
    nodes = current["nodes"]
    if c.action == "start" and not prev:
        lines = [s.strip() for s in c.text.splitlines() if s.strip()]
        if (
            (c.kind == "recall") != bool(lines)
            or len(lines) > 32
            or any(len(s) > 420 for s in lines)
        ):
            raise ValueError
        passages = db.execute(
            """SELECT chapter,body,position,page,paragraph FROM passage
          WHERE owner=%s AND source_id=%s AND version=%s ORDER BY position""",
            key[:3],
        ).fetchall()
        if not passages:
            raise LookupError
        nodes = graph.invoke({"outline": (passages, lines)})["state"]["nodes"]
    elif c.action == "undo" and current["previous"]:
        row = db.execute(
            """SELECT previous,nodes FROM map_revision WHERE owner=%s AND source_id=%s
          AND version=%s AND kind=%s AND revision=%s""",
            (*key, current["previous"]),
        ).fetchone()
        nodes, prev = row["nodes"], row["previous"]
    elif c.action in ("edit", "accept") and c.index < len(nodes):
        target = nodes[c.index]
        title = target["replacement"] if c.action == "accept" else c.text.strip()
        if not title or len(title) > 420 or "\n" in title or "\r" in title:
            raise ValueError
        target.update(title=title, tip="", replacement="")
    else:
        raise LookupError
    db.execute(
        "INSERT INTO map_revision VALUES (%s,%s,%s,%s,%s,%s,%s)",
        (*key, c.revision + 1, prev, Jsonb(nodes)),
    )
    return {"revision": c.revision + 1}
