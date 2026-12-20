"""Private trial file volume. Keep SQL bytes for v10 rollback and repair."""

import hashlib
import os
import re
from pathlib import Path
from uuid import uuid4

import psycopg

folder = Path(os.environ["MASTERY_FILES"]) if os.getenv("MASTERY_FILES") else None


def lock(db):
    if folder:
        db.execute("SELECT pg_advisory_xact_lock(736019)")


def path(digest):
    if not re.fullmatch("[a-f0-9]{64}", digest):
        raise ValueError("Invalid digest")
    return folder / digest


def put(digest, raw):
    if not folder:
        return
    if hashlib.sha256(raw).hexdigest() != digest:
        raise ValueError("File checksum mismatch")
    tmp = folder / (uuid4().hex + ".tmp")
    with tmp.open("xb") as stream:
        stream.write(raw)
        stream.flush()
        os.fsync(stream.fileno())
    tmp.replace(path(digest))


def read(src):
    if not folder:
        return src["content"]
    raw = path(src["digest"]).read_bytes()
    if hashlib.sha256(raw).hexdigest() != src["digest"]:
        raise ValueError("File checksum mismatch")
    return raw


def reconcile(url, *, repair=False, check=False):
    with psycopg.connect(url) as db:
        lock(db)
        needed = {r[0] for r in db.execute("SELECT DISTINCT digest FROM source")}
        for digest in needed:
            f = path(digest)
            if not f.exists() and repair:
                put(
                    digest,
                    db.execute(
                        "SELECT content FROM source WHERE digest=%s LIMIT 1", (digest,)
                    ).fetchone()[0],
                )
            if check:
                read({"digest": digest})
        for f in folder.iterdir():
            if f.name not in needed and re.fullmatch(
                r"[a-f0-9]{64}|[a-f0-9]{32}\.tmp", f.name
            ):
                if check:
                    raise ValueError("Unexpected file in snapshot")
                f.unlink()
        return len(needed)
