"""Import the pinned Qwerty Learner dictionaries into the local study database."""

import hashlib
import json
import re
from pathlib import Path

import httpx
import psycopg

REVISION = "06dcad0c3dfc25e709dfe0413483c03d4277f8da"
BLOBS = {
    "CET4": "29016d5020b35c831fd7483a7ee1aabe9d944ff7",
    "CET6": "79f1b2c4eb12791e57d8eb17e9dbc136a079081a",
}
FOLDER = Path(__file__).parent / ".dicts"
SAMPLE = [
    {"name": "affect", "trans": ["v. 影响"]},
    {"name": "effect", "trans": ["n. 结果"]},
    {"name": "colour", "trans": ["n. 颜色"], "variants": ["color"]},
    {"name": "delay", "trans": ["n. 延误", "v. 推迟"]},
    {"name": "notice", "trans": ["n. 通知"]},
]


def checked(book, raw):
    if hashlib.sha1(f"blob {len(raw)}\0".encode() + raw).hexdigest() != BLOBS[book]:
        raise ValueError(f"{book} 文件与固定提交不符")
    return json.loads(raw)


def entries(data):
    for index, row in enumerate(data):
        if not isinstance(row, dict) or not isinstance(row.get("name"), str):
            continue
        word = str(row.get("name") or "").strip().casefold()
        if not word or not isinstance(row.get("trans"), list):
            continue
        for definition in row["trans"]:
            if not isinstance(definition, str):
                continue
            sense = definition.strip()
            match = re.search(r"^(?:[a-z]{1,6}\.)|\([a-z]{1,6}\.\)$", sense)
            pos = match.group().strip("()") if match else "未标注"
            if match:
                sense = (sense[: match.start()] + sense[match.end() :]).strip()
            if sense:
                variants = row.get("variants")
                allowed = (
                    [
                        v.strip().casefold()
                        for v in variants
                        if isinstance(v, str) and v.strip()
                    ]
                    if isinstance(variants, list)
                    else []
                )
                yield index // 20 + 1, word, pos, sense, allowed


def seed(url):
    with psycopg.connect(url) as db:
        for book in ["示例", *BLOBS]:
            if book == "示例":
                data, revision, source, rights = SAMPLE, "1", "学有所成", "自编"
            else:
                file = FOLDER / f"{book}_T.json"
                if not file.exists():
                    continue
                data = checked(book, file.read_bytes())
                revision = REVISION
                source = f"https://github.com/RealKai42/qwerty-learner/blob/{REVISION}/public/dicts/{file.name}"
                rights = "上游代码 GPL-3.0，词库授权待核，仅本地验证"
            if db.execute(
                "SELECT 1 FROM vocabulary WHERE book=%s AND revision=%s LIMIT 1",
                (book, revision),
            ).fetchone():
                continue
            with db.cursor() as cursor:
                cursor.executemany(
                    """INSERT INTO vocabulary(book,revision,source,rights,chapter,word,pos,sense,variants)
                    VALUES (%s,%s,%s,%s,%s,%s,%s,%s,%s) ON CONFLICT DO NOTHING""",
                    [
                        (book, revision, source, rights, *entry)
                        for entry in entries(data)
                    ],
                )


if __name__ == "__main__":
    FOLDER.mkdir(exist_ok=True)
    for book in BLOBS:
        name = f"{book}_T.json"
        data = (
            httpx.get(
                f"https://raw.githubusercontent.com/RealKai42/qwerty-learner/{REVISION}/public/dicts/{name}",
                timeout=40,
            )
            .raise_for_status()
            .content
        )
        checked(book, data)
        (FOLDER / name).write_bytes(data)
        print(book, len(json.loads(data)))
