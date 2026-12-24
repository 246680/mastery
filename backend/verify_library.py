"""P09 isolated end-to-end evaluation against a real worker and pgvector."""

import base64
import json
import time
from io import BytesIO
from pathlib import Path
from uuid import uuid4
from zipfile import ZipFile

import jsonschema
import pgserver
import psycopg
from fastapi.testclient import TestClient
from reportlab.pdfgen.canvas import Canvas

from main import ROOT, create_app
from sample_library import DIR
from verify import spec, student


def verify(client, url):
    _, a, session = student(client, "readerA")
    _, b, _ = student(client, "readerB")

    def request(path, body=None, token=a, status=200):
        headers = {"Authorization": "Bearer " + token, "Idempotency-Key": uuid4().hex}
        r = (
            client.get(path, headers=headers)
            if body is None
            else client.post(path, json=body, headers=headers)
        )
        assert r.status_code == status, r.text
        if path.startswith("sources") and status == 200:
            route = path if path.count("/") < 2 else "sources/{id}/{version}/{position}"
            schema = spec["paths"]["/" + route]["get" if body is None else "post"][
                "responses"
            ]["200"]["content"]["application/json"]["schema"]
            jsonschema.validate(r.json(), {**schema, "components": spec["components"]})
        return r.json()

    goal = request(session)["goal_id"]

    def change(action, ref=None, name="", raw=None, **kwargs):
        data = raw if raw is not None else (DIR / name).read_bytes() if name else b""
        return request(
            "sources",
            {
                "action": action,
                "goal_id": goal,
                "name": name,
                "data": base64.b64encode(data).decode(),
                **(ref or {}),
            },
            **kwargs,
        )

    def wait(ref, state="ready"):
        for _ in range(300):
            row = next(s for s in request("sources")["items"] if s["id"] == ref["id"])
            if row["state"] in ["failed", "ready"]:
                assert row["state"] == state, row
                return row
            time.sleep(0.2)
        raise TimeoutError

    def ask(query, *refs, **kwargs):
        return request("sources/search", {"question": query, "sources": refs}, **kwargs)

    def link(hit):
        return f"sources/{hit['source_id']}/{hit['version']}/{hit['position']}"

    pdf = change("upload", name="Campus.pdf")
    assert pdf == change("upload", name="Campus.pdf")
    wait(pdf)
    print("PDF ready", flush=True)
    details = []
    for gold in json.loads((DIR / "gold.json").read_text()):
        result = ask(gold["question"], pdf)
        hits = result["hits"]
        rank = next(
            (
                i
                for i, r in enumerate(hits, 1)
                if r["body"] == gold["quote"] and r["page"] == gold["page"]
            ),
            0,
        )
        top = hits[0] if hits else None
        lines = request(link(top))["lines"] if top else []
        jump = any(
            l["position"] == top["position"]
            and l["body"] == top["body"]
            and l["page"] == top["page"]
            for l in lines
        )
        support = bool(
            top
            and gold["answer"].lower() in top["body"].lower()
            and top["body"] in result["answer"]
        )
        details.append(
            {
                "question": gold["question"],
                "rank": rank,
                "jump": jump,
                "support": support,
                "top": top["body"] if top else None,
            }
        )
    (DIR / "results.json").write_text(json.dumps(details, indent=2), encoding="utf8")
    counts = [sum(bool(x[k]) for x in details) for k in ["rank", "jump", "support"]]
    print(
        "top5 jump support",
        counts,
        [d for d in details if not d["support"]],
        flush=True,
    )
    assert len(details) == 30 and counts[0] >= 27
    assert all(row["jump"] and row["support"] for row in details if row["rank"] == 1)
    assert not request("sources", token=b)["items"]
    ask("meeting", pdf, token=b, status=409)
    request(link(top), token=b, status=404)
    change("delete", pdf, token=b, status=409)
    change("upload", name="Campus.pdf", token=b, status=409)
    assert not ask("月球上的火山岩成分有哪些", pdf)["hits"]
    assert not ask("What is the shuttle ticket price?", pdf)["hits"]
    semantic = ask("哪里可以喝水", pdf)["hits"]
    assert (
        semantic
        and not semantic[0]["lexical"]
        and "Drinking water" in semantic[0]["body"]
    ), semantic
    doc = change("upload", name="Update.docx")
    txt = change("upload", name="Note.txt")
    wait(doc)
    wait(txt)
    conflict = ask("When is the Friday workshop?", pdf, doc)
    assert "冲突" in conflict["answer"] and {"09:30", "11:00"} <= set(
        " ".join(x["body"] for x in conflict["hits"])
        .strip(".")
        .replace(".", "")
        .split()
    )
    for ref, q, expected in [(txt, "签到地点", "星光礼堂"), (doc, "网络中断", "短信")]:
        h = ask(q, ref)["hits"][0]
        assert expected in h["body"] and any(
            expected in r["body"] for r in request(link(h))["lines"]
        )
    fixtures = (
        Path(__file__).resolve().parents[1] / "android/app/src/androidTest/assets"
    )
    for file in ("Lesson.ppt", "Lesson.pptx"):
        slides = change("upload", name=file.upper(), raw=(fixtures / file).read_bytes())
        wait(slides)
        for q, page, answer in [
            ("astronomy workshop", 2, "Room 518"),
            ("夜间观测集合点", 3, "星河广场"),
        ]:
            hit = ask(q, slides)["hits"][0]
            assert hit["page"] == page and answer in hit["body"]
            assert any(
                l["page"] == page and answer in l["body"]
                for l in request(link(hit))["lines"]
            )
            request(link(hit), token=b, status=404)
        change("delete", slides)
    for file in ("book.md", "table.csv"):
        source = change(
            "upload",
            name=file,
            raw=(file + ",Campus shuttle starts at station nine.").encode(),
        )
        wait(source)
        assert "station nine" in ask("Campus shuttle", source)["hits"][0]["body"]
    bad = change("upload", name="bad.pptx", raw=b"not a slide")
    assert "损坏" in wait(bad, "failed")["error"]
    change("upload", name="other.exe", raw=b"bad", status=422)
    book = BytesIO()
    with ZipFile(book, "w") as z:
        z.writestr(
            "xl/workbook.xml",
            '<workbook xmlns="urn:x" xmlns:r="urn:rel"><sheets><sheet name="Info" r:id="rId1"/></sheets></workbook>',
        )
        z.writestr(
            "xl/_rels/workbook.xml.rels",
            '<Relationships><Relationship Id="rId1" Target="worksheets/sheet1.xml"/></Relationships>',
        )
        z.writestr(
            "xl/sharedStrings.xml",
            '<sst xmlns="urn:x"><si><t>Geology lesson</t></si></sst>',
        )
        z.writestr(
            "xl/worksheets/sheet1.xml",
            '<worksheet xmlns="urn:x"><sheetData><row><c t="s"><v>0</v></c><c t="inlineStr"><is><t>Room 700</t></is></c></row><row><c t="inlineStr"><is><t>Student</t></is></c><c><v>123</v></c></row></sheetData></worksheet>',
        )
    sheet = change("replace", bad, name="table.xlsx", raw=book.getvalue())
    wait(sheet)
    for question in ("只列出表头，不要推测", "有哪些字段", "列名是什么"):
        header = ask(question, sheet)
        assert (
            len(header["hits"]) == 1 and "Geology lesson | Room 700" in header["answer"]
        )
        assert "Student" not in header["answer"] and header["hits"][0]["position"] == 0
    assert (
        ask("Geology lesson", sheet)["hits"][0]["body"] == "Geology lesson | Room 700"
    )
    print("PPT/PPTX/MD/CSV/XLSX import, search, citation, replacement and isolation OK")
    blank = BytesIO()
    canvas = Canvas(blank)
    canvas.showPage()
    canvas.save()
    scan = change("upload", name="scan.pdf", raw=blank.getvalue())
    assert "OCR" in wait(scan, "failed")["error"]
    change("retry", scan)
    assert wait(scan, "failed")["attempt"] == 2
    with psycopg.connect(url) as db:
        db.execute("INSERT INTO item_basis VALUES ('q2-v1',%s,1,0)", (pdf["id"],))
    updated = change("replace", pdf, name="Version.txt", raw=b"Updated schedule.")
    wait(updated)
    request(link(top), status=404)
    ask("meeting", pdf, status=409)
    change("delete", updated)
    ask("schedule", updated, status=409)
    stale = change("upload", name="Lease.txt", raw=b"Original class schedule.")
    wait(stale)
    with psycopg.connect(url) as db:
        db.execute("DELETE FROM passage WHERE source_id=%s", (stale["id"],))
        db.execute(
            "UPDATE source_job SET state='indexing',lease_until=now()-interval '1 minute' WHERE source_id=%s",
            (stale["id"],),
        )
    assert wait(stale)["attempt"] == 2
    assert ask("schedule", stale)["hits"]
    change("delete", stale)
    with psycopg.connect(url) as db:
        assert not db.execute(
            "SELECT active FROM item_version WHERE id='q2-v1'"
        ).fetchone()[0]
        assert db.execute(
            "SELECT count(*) FROM passage WHERE source_id=%s", (pdf["id"],)
        ).fetchone() == (0,)
    print("C01 OK")


if __name__ == "__main__":
    server = pgserver.get_server(
        ROOT / (".pg-test-" + uuid4().hex), cleanup_mode="delete"
    )
    try:
        url = server.get_uri()
        with TestClient(
            create_app(url), base_url="http://testserver/api/v1/"
        ) as client:
            verify(client, url)
    finally:
        server.cleanup()
