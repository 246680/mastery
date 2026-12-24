"""Private, version-scoped library. Only source bytes are parsed, never executed."""

import base64
import hashlib
import io
import logging
import os
import re
import threading
import zipfile
from contextlib import asynccontextmanager
from functools import lru_cache
from pathlib import Path
from typing import Literal

import psycopg
from psycopg.rows import dict_row
from pydantic import BaseModel, ConfigDict, Field

import originals
import quizzes
from fetch_encoder import REV, ROOT
from office_text import ParseError, office_paragraphs

LIMIT = 10 * 1024 * 1024
logger = logging.getLogger(__name__)


class Input(BaseModel):
    model_config = ConfigDict(strict=True, extra="forbid")


class Change(Input):
    action: Literal["upload", "replace", "retry", "delete"]
    id: str = ""
    version: int = 0
    goal_id: str = ""
    name: str = Field(default="", max_length=220)
    data: str = Field(default="", max_length=13981016)


class Scope(Input):
    id: str
    version: int


class Query(Input):
    sources: list[Scope] = Field(min_length=1, max_length=20)
    question: str = Field(min_length=1, max_length=400, pattern=r"\S")


def sources(db, owner):
    return db.execute(
        """SELECT s.id,s.goal_id,s.name,s.version,j.state,j.error,j.attempt
    FROM source s JOIN source_job j ON s.id=j.source_id WHERE s.owner=%s ORDER BY s.name,s.id""",
        (owner,),
    ).fetchall()


def change(db, owner, c):
    originals.lock(db)
    if c.action != "upload":
        old = db.execute(
            "SELECT goal_id FROM source WHERE owner=%s AND id=%s AND version=%s FOR UPDATE",
            (owner, c.id, c.version),
        ).fetchone()
        if not old:
            raise LookupError
        if c.action == "delete":
            db.execute("DELETE FROM source WHERE id=%s", (c.id,))
            return {"id": c.id, "version": c.version}
        if c.action == "retry":
            if not db.execute(
                "UPDATE source_job SET state='queued',error='' WHERE source_id=%s AND state='failed'",
                (c.id,),
            ).rowcount:
                raise LookupError
            return {"id": c.id, "version": c.version}
        goal = old["goal_id"]
    else:
        goal = c.goal_id
        if not db.execute(
            "SELECT 1 FROM goal WHERE owner=%s AND id=%s", (owner, goal)
        ).fetchone():
            raise LookupError
    raw = base64.b64decode(c.data, validate=True)
    if (
        not raw
        or len(raw) > LIMIT
        or Path(c.name).suffix.lower()
        not in (".pdf", ".docx", ".txt", ".ppt", ".pptx", ".md", ".csv", ".xlsx")
        or "\0" in c.name
    ):
        raise ValueError
    digest = hashlib.sha256(raw).hexdigest()
    dup = db.execute(
        "SELECT id,version FROM source WHERE owner=%s AND goal_id=%s AND digest=%s",
        (owner, goal, digest),
    ).fetchone()
    if dup:
        if c.action == "replace" and c.id != dup["id"]:
            raise LookupError
        return dup
    if c.action == "replace":
        db.execute(
            "DELETE FROM map_revision WHERE owner=%s AND source_id=%s", (owner, c.id)
        )
        db.execute("DELETE FROM passage WHERE source_id=%s", (c.id,))
        db.execute("DELETE FROM source_job WHERE source_id=%s", (c.id,))
        ref = db.execute(
            "UPDATE source SET version=version+1,name=%s,digest=%s,content=%s WHERE id=%s RETURNING id,version",
            (c.name, digest, raw, c.id),
        ).fetchone()
    else:
        ref = db.execute(
            "INSERT INTO source(owner,goal_id,name,digest,content) VALUES (%s,%s,%s,%s,%s) RETURNING id,version",
            (owner, goal, c.name, digest, raw),
        ).fetchone()
    originals.put(digest, raw)
    db.execute(
        "INSERT INTO source_job(owner,source_id,version) VALUES (%s,%s,%s)",
        (owner, ref["id"], ref["version"]),
    )
    return ref


def paragraphs(name, raw):
    stream = io.BytesIO(raw)
    extension = Path(name).suffix.lower()
    if extension in (".ppt", ".pptx", ".xlsx"):
        yield from office_paragraphs(extension, raw)
    elif extension == ".pdf":
        from pypdf import PdfReader

        pdf = PdfReader(stream)
        if len(pdf.pages) > 300:
            raise ParseError("请拆分至每份 300 页以内")
        for page_no, page in enumerate(pdf.pages, 1):
            text = page.extract_text()
            if not text.strip():
                if page.get("/Resources") and "/XObject" in page["/Resources"]:
                    raise ParseError(f"第 {page_no} 页无文字层，请先 OCR 转文字")
                continue
            for line in text.splitlines():
                yield page_no, line, False
    elif name.lower().endswith(".docx"):
        from docx import Document

        with zipfile.ZipFile(stream) as z:
            if sum(i.file_size for i in z.infolist()) > 50 * 1024 * 1024:
                raise ParseError("解压后超过 50 MB，请拆分")
        doc = Document(stream)
        for block in doc.iter_inner_content():
            if hasattr(block, "rows"):
                for row in block.rows:
                    yield None, " | ".join(c.text for c in row.cells), False
            else:
                yield (
                    None,
                    block.text,
                    bool(block.style and block.style.name.startswith("Heading")),
                )
    else:
        for line in raw.decode("utf-8-sig").splitlines():
            yield None, line, False


def chunks(name, raw):
    chapter = name
    result = []
    for n, (page, line, heading) in enumerate(paragraphs(name, raw), 1):
        line = line.strip().replace("\x00", "")
        if not line:
            continue
        if name.lower().endswith(".csv") and not result:
            chapter = line[:120]
        if heading or re.match(
            r"^(#{1,6}\s|第.{1,8}[章节]|chapter\s+\d+)", line, re.IGNORECASE
        ):
            chapter = line[:120]
        while line:
            end = len(line)
            if end > 420:
                end = max(line.rfind(p, 180, 420) for p in "。！？；.?! ") + 1 or 420
            result.append((chapter, page, n, line[:end]))
            line = line[end:]
            if len(result) > 3000:
                raise ParseError("段落超过 3000，请拆分后导入")
    if not result:
        raise ParseError("未读到文字，扫描件请先 OCR 转文字")
    return result


@lru_cache(maxsize=1)
def encoder():
    import onnxruntime as ort
    from tokenizers import Tokenizer

    tok = Tokenizer.from_file(str(ROOT / "tokenizer.json"))
    tok.enable_truncation(max_length=512)
    tok.enable_padding(pad_id=1, pad_token="<pad>")
    opts = ort.SessionOptions()

    opts.intra_op_num_threads = 1 if os.getenv("MASTERY_SMALL") else 2
    if os.getenv("MASTERY_SMALL"):
        opts.enable_cpu_mem_arena = False
        opts.enable_mem_pattern = False
    return tok, ort.InferenceSession(
        str(ROOT / "model_quantized.onnx"), opts, providers=["CPUExecutionProvider"]
    )


def vectors(texts, query=False):

    if os.getenv("MASTERY_SHARED_ENCODER"):
        import httpx

        with httpx.Client(timeout=90, trust_env=False) as client:
            return [
                v
                for i in range(0, len(texts), 8)
                for v in client.post(
                    "http://encoder:8090/vectors",
                    json={"texts": texts[i : i + 8], "query": query},
                )
                .raise_for_status()
                .json()
            ]
    import numpy as np

    if os.getenv("MASTERY_SMALL") and len(texts) > 1:
        return [vectors([text], query)[0] for text in texts]
    tok, model = encoder()
    prefix = "query: " if query else "passage: "
    items = tok.encode_batch([prefix + x for x in texts])
    ids = np.array([i.ids for i in items], dtype=np.int64)
    mask = np.array([i.attention_mask for i in items], dtype=np.int64)
    h = model.run(
        None,
        {
            "input_ids": ids,
            "attention_mask": mask,
            "token_type_ids": np.zeros_like(ids),
        },
    )[0]
    pooled = (h * mask[:, :, None]).sum(1) / mask.sum(1)[:, None]
    return [
        str(v.tolist()) for v in pooled / np.linalg.norm(pooled, axis=1, keepdims=True)
    ]


def work(url):
    with psycopg.connect(url, row_factory=dict_row) as db:
        job = db.execute("""UPDATE source_job j SET state='parsing',attempt=attempt+1,lease_until=now()+interval '5 minutes'
        WHERE source_id=(SELECT source_id FROM source_job WHERE state='queued' OR
        (state IN ('parsing','indexing') AND lease_until<now()) ORDER BY attempt,source_id LIMIT 1 FOR UPDATE SKIP LOCKED)
        RETURNING *""").fetchone()
        if not job:
            return False
        key = (job["source_id"], job["version"], job["attempt"])
        src = db.execute(
            "SELECT name,content,digest FROM source WHERE id=%s AND version=%s", key[:2]
        ).fetchone()
    guard = " WHERE source_id=%s AND version=%s AND attempt=%s"
    try:
        parts = chunks(src["name"], originals.read(src))
        rows = []
        for start in range(0, len(parts), 12):
            with psycopg.connect(url) as db:
                if not db.execute(
                    "UPDATE source_job SET state='indexing',lease_until=now()+interval '5 minutes'"
                    + guard,
                    key,
                ).rowcount:
                    return True
            batch = parts[start : start + 12]
            vec = vectors([p[0] + " " + p[3] for p in batch])
            rows.extend(
                (job["owner"], *key[:2], i, *part, REV, v)
                for i, (part, v) in enumerate(zip(batch, vec, strict=True), start)
            )
        with psycopg.connect(url) as db:
            if db.execute(
                "UPDATE source_job SET state='ready',lease_until=NULL" + guard, key
            ).rowcount:
                db.cursor().executemany(
                    "INSERT INTO passage VALUES (%s,%s,%s,%s,%s,%s,%s,%s,%s,%s::vector)",
                    rows,
                )
    except Exception as exc:  # noqa: BLE001 - isolate third-party decoder failures per job
        message = (
            str(exc)
            if isinstance(exc, ParseError)
            else "解析或索引失败，请检查文件格式、UTF-8 编码和本地模型"
        )
        logger.warning("Source job failed: %s", type(exc).__name__)
        with psycopg.connect(url) as db:
            db.execute(
                "UPDATE source_job SET state='failed',error=%s,lease_until=NULL"
                + guard,
                (message, *key),
            )
    return True


def lifespan(url):
    @asynccontextmanager
    async def manage(app):
        stop = threading.Event()

        def loop(run):
            while not stop.is_set():
                try:
                    if run(url):
                        continue
                except psycopg.Error:
                    logger.warning("Library worker waiting for database")
                stop.wait(1)

        threads = [
            threading.Thread(target=loop, args=(run,), daemon=True)
            for run in (work, quizzes.work)
        ]
        for thread in threads:
            thread.start()
        try:
            yield
        finally:
            stop.set()
            for thread in threads:
                thread.join(timeout=3)

    return manage


def tokens(text):
    text = text.casefold()
    words = set(re.findall("[a-z0-9]+", text)) - {
        "is",
        "are",
        "the",
        "a",
        "of",
        "for",
        "on",
        "to",
        "what",
        "when",
        "how",
        "do",
        "does",
        "in",
        "at",
        "can",
        "i",
    }
    words.update(
        w[:-1]
        for w in list(words)
        if len(w) > 4 and w.endswith("s") and not w.endswith("ss")
    )
    for run in re.findall("[一-鿿]+", text):
        words.update(run[i : i + 2] for i in range(len(run) - 1))
    return words - {
        "什么",
        "如何",
        "多少",
        "哪里",
        "哪些",
        "需要",
        "是否",
        "可以",
        "为什么",
    }


def explain(flow):
    rows = flow["state"]["hits"]
    if not rows:
        message = "所选资料中没有找到足够依据，请换个关键词或扩大范围。"
    else:
        message = "根据原文，" + rows[0]["body"]
        if not rows[0]["lexical"]:
            message = "以下是语义相近的原文，请核对是否回答了你的问题。"
        if len({r["source_id"] for r in rows}) > 1:
            message = (
                "命中多份资料，请核对版本及可能的冲突。以下分别列出原文，不合并结论。"
            )
    return {"message": message}


def search(db, owner, q, graph):
    selected = {s.id: s.version for s in q.sources}
    ready = db.execute(
        """SELECT s.id,s.name,s.version FROM source s JOIN source_job j ON s.id=j.source_id
    WHERE s.owner=%s AND s.id=ANY(%s) AND j.state='ready' FOR SHARE OF s""",
        (owner, list(selected)),
    ).fetchall()
    if not ready or selected != {s["id"]: s["version"] for s in ready}:
        raise LookupError
    if re.search(
        r"表头|列名|有哪些字段|字段名|字段有哪些|column names?|headers?",
        q.question,
        re.IGNORECASE,
    ):
        rows = db.execute(
            """SELECT p.source_id,p.version,p.position,s.name,p.chapter,p.page,p.paragraph,p.body
          FROM table_header h JOIN passage p ON p.source_id=h.source_id AND p.version=h.version
            AND p.paragraph=h.paragraph AND p.page IS NOT DISTINCT FROM h.page
          JOIN source s ON s.id=p.source_id AND s.version=p.version
          WHERE p.owner=%s AND p.source_id=ANY(%s) ORDER BY p.source_id,p.position""",
            (owner, list(selected)),
        ).fetchall()
        sheets = {}
        for row in rows:
            sheets.setdefault((row["name"], row["page"], row["source_id"]), []).append(
                row
            )
        hits = []
        answers = []
        for (name, page, _), parts in sheets.items():
            line = "".join(p["body"] for p in parts)
            columns = [
                c.strip()
                for c in re.split(r" \| " if page is not None else ",", line)
                if c.strip()
            ]
            if len(columns) < 2 or any(
                re.fullmatch(r"[+-]?\d+(\.\d+)?", c) for c in columns
            ):
                continue
            hits.extend(parts)
            prefix = f"{name} · 工作表 {page}  " if page is not None else f"{name}  "
            answers.append(line if len(sheets) == 1 else prefix + line)
        return {
            "scope": ready,
            "hits": hits,
            "answer": "\n".join(answers) or "所选资料的首行无法确认表头，请核对原文。",
        }
    vec = vectors([q.question], True)[0]
    rows = db.execute(
        """WITH allowed AS MATERIALIZED (SELECT p.*,s.name FROM passage p JOIN source s ON p.source_id=s.id
    WHERE p.owner=%s AND p.source_id=ANY(%s) AND p.encoder=%s)
    SELECT source_id,version,position,name,chapter,page,paragraph,body,1-(embedding <=> %s::vector) AS similarity
    FROM allowed ORDER BY similarity DESC,source_id,position""",
        (owner, list(selected), REV, vec),
    ).fetchall()
    terms = tokens(q.question)
    for rank, r in enumerate(rows, 1):
        overlap = len(tokens(r["body"]) & terms)
        r["lexical"] = overlap
        r["score"] = 1 / (20 + rank)
    rows.sort(key=lambda r: -r["lexical"])
    for rank, r in enumerate(rows, 1):
        if r["lexical"]:
            r["score"] += 1 / (20 + rank)
    # Do not turn topical matches into a price when the source has no price evidence.
    price = re.search(
        r"\b(price|cost|fee|how much)\b|费用|多少钱|价格", q.question, re.IGNORECASE
    )
    if price:
        rows = [
            r
            for r in rows
            if re.search(
                r"[$¥￥€]|元|免费|价格|费用|\b(free|costs?|price|fee|dollars?|usd)\b",
                r["body"],
                re.IGNORECASE,
            )
        ]
    floor = 0.82 if re.search("[一-鿿]", q.question) else 0.85
    hits = sorted(
        (r for r in rows if r["lexical"] or r["similarity"] >= floor),
        key=lambda r: -r["score"],
    )[:5]
    answer = graph.invoke({"state": {"hits": hits}, "library": True})["message"]
    return {"scope": ready, "hits": hits, "answer": answer}


def locate(db, owner, id, version, position):
    row = db.execute(
        """SELECT * FROM passage WHERE owner=%s AND source_id=%s AND version=%s AND position=%s""",
        (owner, id, version, position),
    ).fetchone()
    if not row:
        raise LookupError
    return db.execute(
        """SELECT position,body,page,paragraph FROM passage WHERE owner=%s AND source_id=%s AND version=%s AND
    (page=%s OR (%s::int IS NULL AND paragraph BETWEEN %s AND %s)) ORDER BY position""",
        (
            owner,
            id,
            version,
            row["page"],
            row["page"],
            row["paragraph"] - 1,
            row["paragraph"] + 1,
        ),
    ).fetchall()
