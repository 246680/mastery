import base64
import json
import os
import secrets
from datetime import UTC, datetime, timedelta
from hashlib import scrypt, sha256
from pathlib import Path
from typing import Annotated, Literal
from uuid import uuid4

import psycopg
import yaml
from fastapi import APIRouter, Depends, FastAPI, Header, Request
from fastapi.exceptions import RequestValidationError
from fastapi.responses import JSONResponse, StreamingResponse
from psycopg.rows import dict_row
from psycopg.types.json import Jsonb
from pydantic import BaseModel, ConfigDict, Field

import campus
import courses
import english
import followup
import handwriting
import learner
import lexicon
import library
import login_guard
import memory
import mindmaps
import quizzes
import wordcards
from advisor import Models, Turn, graph_for, stream_turn
from advisor import latest as advisor_state

ROOT = Path(__file__).resolve().parent
Text = Annotated[str, Field(min_length=1)]


class Input(BaseModel):
    model_config = ConfigDict(extra="forbid", strict=True)


class PhotoUpload(handwriting.Request):
    source: Literal["chat", "lesson"]


class PhotoRemoval(Input):
    id: str = Field(pattern="^[a-f0-9]{32}$")


class Credentials(Input):
    username: str = Field(min_length=1, max_length=64, pattern=r"^[^\x00-\x1f\x7f]+$")
    password: str = Field(min_length=8, max_length=256)


def validate_password(value):
    if len(value) > 256 or sum(not ch.isspace() for ch in value) < 8:
        raise Problem("PASSWORD_POLICY", 422)


class PasswordChange(Input):
    current: str = Field(min_length=1)
    new: str


class Goal(Input):
    title: Text
    daily_minutes: int = Field(ge=1, le=1440)


class Practice(Input):
    goal_id: Text
    mode: Literal["practice"]


class Review(Input):
    goal_id: Text
    mode: Literal["review"]
    card_id: Text


class Hint(Input):
    attempt_token: Text
    expected_version: int = Field(ge=1)


class Submission(Hint):
    option_id: Text


class Problem(Exception):
    def __init__(self, code, status=409):
        self.status = status
        self.code = code


def required(row):
    if not row:
        raise Problem("NOT_FOUND", 404)
    return row


def migrate(url):
    with psycopg.connect(url) as db:
        db.execute("SELECT pg_advisory_xact_lock(736018)")
        db.execute("CREATE TABLE IF NOT EXISTS schema_version (name text PRIMARY KEY)")
        for path in sorted((ROOT / "migrations").glob("*.sql")):
            if db.execute(
                "SELECT 1 FROM schema_version WHERE name=%s", (path.name,)
            ).fetchone():
                continue
            db.execute(path.read_text(encoding="utf8"))
            if path.name == "007_memory.sql":
                memory.backfill(db)
            db.execute("INSERT INTO schema_version VALUES (%s)", (path.name,))


def uid():
    return uuid4().hex


def password_hash(password, salt):
    return scrypt(
        password.encode(), salt=salt, n=32768, r=8, p=3, maxmem=64 * 1024 * 1024
    )


def utcnow():
    return datetime.now(UTC)


def stamp(dt):
    return dt.astimezone(UTC).isoformat().replace("+00:00", "Z")


def snapshot(db, owner, sid):
    return required(
        db.execute(
            """
        SELECT s.id AS session_id, s.goal_id, s.version, s.last_attempt_id,
               CASE WHEN r.token IS NULL THEN 'finished' ELSE 'waiting' END AS state,
               coalesce(r.hint_level,0) AS hint_level
        FROM study_session s JOIN goal g ON g.id=s.goal_id
        LEFT JOIN round r ON r.session_id=s.id AND NOT r.closed
        WHERE s.id=%s AND g.owner=%s""",
            (sid, owner),
        ).fetchone()
    )


def current(db, owner, sid, command=None):
    if command:
        previous = required(
            db.execute(
                """
            SELECT r.closed FROM round r JOIN study_session s ON s.id=r.session_id
            JOIN goal g ON g.id=s.goal_id
            WHERE r.token=%s AND s.id=%s AND g.owner=%s""",
                (command.attempt_token, sid, owner),
            ).fetchone()
        )
        if previous["closed"]:
            raise Problem("ALREADY_SUBMITTED")
    session = snapshot(db, owner, sid)
    if session["state"] == "finished" or (
        command and session["version"] != command.expected_version
    ):
        raise Problem("STALE_VERSION")
    row = db.execute(
        """
        SELECT s.id AS session_id,s.version,s.card_id,s.card_version,s.goal_id,
               r.token AS attempt_token,r.hint_level,i.id AS item_version_id,
               i.prompt,i.options,i.hints,i.answer,i.explanation,i.skill,i.concept,i.active
        FROM study_session s JOIN round r ON r.session_id=s.id
        JOIN item_version i ON i.id=r.item_id WHERE s.id=%s AND NOT r.closed""",
        (sid,),
    ).fetchone()
    if not row:
        raise Problem("STALE_VERSION")
    if not row["active"]:
        raise Problem("ITEM_RETIRED")
    return row


def public_question(row):
    fields = (
        "session_id",
        "version",
        "attempt_token",
        "hint_level",
        "item_version_id",
        "prompt",
        "options",
        "skill",
    )
    return {**{k: row[k] for k in fields}, "hints": row["hints"][: row["hint_level"]]}


def open_round(db, sid, item):
    db.execute(
        "INSERT INTO round(token,session_id,item_id) VALUES (%s,%s,%s)",
        (uid(), sid, item),
    )


def event(db, owner, token, now, kind, payload, attempt=None):
    seq = db.execute(
        "UPDATE account SET event_seq=event_seq+1 WHERE id=%s RETURNING event_seq",
        (owner,),
    ).fetchone()["event_seq"]
    db.execute(
        "INSERT INTO learning_event VALUES (%s,%s,%s,%s,%s,%s,%s,%s)",
        (owner, seq, uid(), kind, now, token, attempt, Jsonb(payload)),
    )
    return seq


def grade(db, owner, answer, now):
    sid = required(
        db.execute(
            """
        SELECT r.session_id FROM round r JOIN study_session s ON s.id=r.session_id
        JOIN goal g ON g.id=s.goal_id WHERE r.token=%s AND g.owner=%s""",
            (answer.attempt_token, owner),
        ).fetchone()
    )["session_id"]
    q = current(db, owner, sid, answer)
    selected = next((x for x in q["options"] if x["id"] == answer.option_id), None)
    if not selected:
        raise Problem("INVALID_INPUT", 422)
    item = q["item_version_id"]
    aid = uid()
    correct = answer.option_id == q["answer"]
    seen = db.execute(
        """
        SELECT 1 FROM attempt a JOIN round r ON r.token=a.token
        WHERE a.owner=%s AND r.item_id=%s LIMIT 1""",
        (owner, item),
    ).fetchone()
    credit = (
        "practice_only" if seen else ("assisted" if q["hint_level"] else "independent")
    )
    card = q["card_id"]
    if (
        card
        and not db.execute(
            """
        SELECT 1 FROM review_state WHERE card_id=%s AND owner=%s AND version=%s
        AND owner_mode='app' AND due_at<=%s FOR UPDATE""",
            (card, owner, q["card_version"], now),
        ).fetchone()
    ):
        raise Problem("STALE_VERSION")
    if not correct:
        card = db.execute(
            """
            INSERT INTO card VALUES (%s,%s,%s,%s,%s)
            ON CONFLICT (owner,item_id) DO UPDATE SET source_attempt_id=excluded.source_attempt_id
            RETURNING id""",
            (uid(), owner, q["goal_id"], item, aid),
        ).fetchone()["id"]
    due = None
    if card:
        due = now + (timedelta(days=1) if correct else timedelta(minutes=10))
        db.execute(
            """
            INSERT INTO review_state(card_id,owner,due_at) VALUES (%s,%s,%s)
            ON CONFLICT (card_id) DO UPDATE SET due_at=excluded.due_at,version=review_state.version+1""",
            (card, owner, due),
        )
    advance = not q["card_id"] and item == "q1-v1"
    result = {
        "attempt_id": aid,
        "session_id": sid,
        "version": q["version"] + 1,
        "item_version_id": item,
        "submitted_option_id": answer.option_id,
        "submitted_text": selected["text"],
        "correct": correct,
        "correct_option_id": q["answer"],
        "explanation": q["explanation"],
        "hint_level": q["hint_level"],
        "credit": credit,
        "next_action": "next" if advance else "finish",
        "due_at": stamp(due) if due else None,
    }
    db.execute(
        "INSERT INTO attempt VALUES (%s,%s,%s,%s,'fixed-v1',%s)",
        (aid, answer.attempt_token, owner, now, Jsonb(result)),
    )
    if not correct:
        db.execute("INSERT INTO evidence VALUES (%s,%s)", (card, aid))
    if card:
        memory.fixed(db, owner, card, item, aid, result, due)
        if not correct and not seen and item in ("q1-v1", "q2-v1"):
            followup.assign(
                db,
                owner,
                now,
                "recognize" if item == "q1-v1" else "apply",
                item,
                q["prompt"],
                [x["text"] for x in q["options"]],
                [x["text"] for x in q["options"] if x["id"] == q["answer"]],
                q["hint_level"],
                card,
            )
    seq = event(
        db,
        owner,
        answer.attempt_token,
        now,
        "correct" if correct else "wrong",
        dict(result, skill=q["skill"], card_id=card, rule="fixed-v1"),
        aid,
    )
    if not seen:
        db.execute(
            """
            INSERT INTO skill_state VALUES (%s,%s,%s,1,%s,%s)
            ON CONFLICT (owner,concept,skill) DO UPDATE SET samples=skill_state.samples+1,
            independent_correct=skill_state.independent_correct+excluded.independent_correct,
            last_seq=excluded.last_seq""",
            (
                owner,
                q["concept"],
                q["skill"],
                int(correct and credit == "independent"),
                seq,
            ),
        )
    db.execute("UPDATE round SET closed=true WHERE token=%s", (answer.attempt_token,))
    db.execute(
        "UPDATE study_session SET version=version+1,last_attempt_id=%s WHERE id=%s",
        (aid, sid),
    )
    if advance:
        open_round(db, sid, "q2-v1")
    return result


def create_app(url, clock=utcnow, models=None, *, embedded_workers=True):
    migrate(url)
    lexicon.seed(url)
    app = FastAPI(
        title="学有所成", lifespan=library.lifespan(url) if embedded_workers else None
    )
    contract = yaml.safe_load(
        (ROOT.parent / "docs/openapi.yaml").read_text(encoding="utf8")
    )
    app.openapi = lambda: contract
    api = APIRouter(prefix="/api/v1")

    @app.exception_handler(Problem)
    def problem(request, exc):
        return JSONResponse(
            {"code": exc.code, "message": exc.code}, status_code=exc.status
        )

    @app.exception_handler(RequestValidationError)
    def invalid(request, exc):
        if request.url.path.endswith("/auth/register") and any(
            e["loc"][-1] == "password" for e in exc.errors()
        ):
            return problem(request, Problem("PASSWORD_POLICY", 422))
        return problem(request, Problem("INVALID_INPUT", 422))

    def connection():
        with psycopg.connect(url, row_factory=dict_row) as db:
            yield db

    database = Depends(connection, scope="function")

    def identity(db=database, authorization: str = Header("")):
        scheme, _, token = authorization.partition(" ")
        login = db.execute(
            "SELECT owner FROM login_token WHERE digest=%s AND expires_at>%s",
            (sha256(token.encode()).digest(), clock()),
        ).fetchone()
        if scheme.lower() != "bearer" or not login:
            raise Problem("UNAUTHENTICATED", 401)
        return login["owner"]

    user = Depends(identity)
    graph = graph_for(models or Models())

    @api.post("/advisor/turns")
    def advise(
        body: Turn,
        owner=user,
        key: str = Header(alias="Idempotency-Key", min_length=1),
        cursor: str = Header("", alias="Last-Event-ID"),
    ):
        return StreamingResponse(
            stream_turn(url, owner, body, key, cursor, graph),
            media_type="text/event-stream",
            headers={"Cache-Control": "no-store", "X-Accel-Buffering": "no"},
        )

    def writer(
        request: Request,
        db=database,
        owner=user,
        key: str = Header(alias="Idempotency-Key", min_length=1),
    ):
        # Serialize this learner's writes before checking receipts and round versions.
        db.execute("SELECT id FROM account WHERE id=%s FOR UPDATE", (owner,))

        def perform(body, action, status=201):
            data = [request.method, request.url.path, body.model_dump()]
            digest = sha256(json.dumps(data, sort_keys=True).encode()).digest()
            old = db.execute(
                "SELECT * FROM receipt WHERE owner=%s AND key=%s", (owner, key)
            ).fetchone()
            if old:
                if old["fingerprint"] != digest:
                    raise Problem("KEY_REUSED")
                return JSONResponse(old["body"], old["status"])
            result = action(db, owner)
            db.execute(
                "INSERT INTO receipt VALUES (%s,%s,%s,%s,%s)",
                (owner, key, digest, status, Jsonb(result)),
            )
            return JSONResponse(result, status)

        return perform

    write = Depends(writer)

    @api.post("/courses/organize")
    def organize(body: courses.Organize, perform=write):
        def save(db, owner):
            try:
                return courses.organize(db, owner, body, clock())
            except LookupError as exc:
                raise Problem("STALE_VERSION") from exc
            except ValueError as exc:
                raise Problem("GROUP_NOT_EMPTY", 422) from exc

        return perform(body, save, 200)

    @api.post("/courses/photos")
    def upload_photos(body: PhotoUpload, perform=write):
        def save(db, owner):
            row = db.execute(
                """SELECT c.state ? 'lesson' AS lesson
                FROM course c JOIN goal g ON g.id=c.goal_id
                WHERE g.owner=%s AND c.goal_id=%s AND c.folder='open'
                AND c.state->>'version'=%s""",
                (owner, body.id, str(body.version)),
            ).fetchone()
            if not row or (body.source == "lesson" and not row["lesson"]):
                raise Problem("STALE_VERSION")
            try:
                pages = [handwriting.clean_jpeg(image) for image in body.images]
            except ValueError as exc:
                raise Problem("INVALID_INPUT", 422) from exc
            used = db.execute(
                """SELECT coalesce(sum(octet_length(p.jpeg)),0) AS bytes
                FROM course_photo p JOIN goal g ON p.goal_id=g.id WHERE g.owner=%s""",
                (owner,),
            ).fetchone()["bytes"]
            if used + sum(map(len, pages)) > 100 * 1024 * 1024:
                raise Problem("PHOTO_QUOTA", 413)
            items = []
            for page in pages:
                item = db.execute(
                    """INSERT INTO course_photo(id,goal_id,version,source,created,jpeg)
                    VALUES (%s,%s,%s,%s,%s,%s) RETURNING id,source,version,created""",
                    (uid(), body.id, body.version, body.source, clock(), page),
                ).fetchone()
                item["created"] = item["created"].isoformat()
                items.append(item)
            return {"photos": items}

        return perform(body, save)

    @api.get("/courses/photos/{id}")
    def view_photo(id: str, db=database, owner=user):
        row = db.execute(
            """SELECT p.jpeg FROM course_photo p JOIN goal g ON p.goal_id=g.id
            WHERE p.id=%s AND g.owner=%s""",
            (id, owner),
        ).fetchone()
        if not row:
            raise Problem("NOT_FOUND", 404)
        return JSONResponse(
            {"image": base64.b64encode(row["jpeg"]).decode()},
            headers={"Cache-Control": "private, no-store"},
        )

    @api.post("/courses/photos/remove")
    def remove_photo(body: PhotoRemoval, perform=write):
        def remove(db, owner):
            if not db.execute(
                """DELETE FROM course_photo p USING goal g
                WHERE p.goal_id=g.id AND g.owner=%s AND p.id=%s""",
                (owner, body.id),
            ).rowcount:
                raise Problem("NOT_FOUND", 404)
            return {"id": body.id}

        return perform(body, remove, 200)

    @api.post("/courses/transcribe")
    def transcribe(body: handwriting.Request, db=database, owner=user):
        active = db.execute(
            """SELECT 1 FROM course c JOIN goal g ON g.id=c.goal_id
            WHERE g.owner=%s AND c.goal_id=%s AND c.folder='open'
            AND c.state->>'version'=%s AND c.state ? 'lesson'""",
            (owner, body.id, str(body.version)),
        ).fetchone()
        if not active:
            raise Problem("STALE_VERSION")
        if not handwriting.configured():
            raise Problem("VISION_UNCONFIGURED", 503)
        if not db.execute(
            "SELECT pg_try_advisory_xact_lock(hashtext('ocr'), hashtext(%s)) AS ok",
            (owner,),
        ).fetchone()["ok"]:
            raise Problem("VISION_BUSY", 429)
        try:
            result = handwriting.transcribe(body.images)
        except ValueError as exc:
            raise Problem("INVALID_INPUT", 422) from exc
        except handwriting.Unavailable as exc:
            raise Problem("VISION_UNAVAILABLE", 503) from exc
        return JSONResponse(result.model_dump(), headers={"Cache-Control": "no-store"})

    @api.post("/courses/turns")
    def course_turn(body: courses.Command, perform=write):
        def save(db, owner):
            try:
                return courses.submit(db, owner, body, clock())
            except courses.Unavailable as exc:
                raise Problem("MODEL_UNAVAILABLE", 503) from exc
            except LookupError as exc:
                raise Problem("STALE_VERSION") from exc
            except ValueError as exc:
                raise Problem("INVALID_INPUT", 422) from exc

        return perform(body, save, 200)

    @api.post("/followup")
    def submit_week(body: followup.Command, perform=write):
        def save(db, owner):
            try:
                return followup.change(db, owner, body, clock())
            except LookupError as exc:
                raise Problem("STALE_VERSION") from exc
            except ValueError as exc:
                raise Problem("INVALID_INPUT", 422) from exc

        return perform(body, save, 200)

    @api.get("/maps/{id}/{version}/{kind}")
    def read_map(id: str, version: int, kind: str, db=database, owner=user):
        try:
            if kind not in ("auto", "recall"):
                raise LookupError
            return mindmaps.read(db, owner, id, version, kind)
        except LookupError as exc:
            raise Problem("STALE_VERSION") from exc

    @api.post("/maps")
    def write_map(body: mindmaps.Change, perform=write):
        def action(db, owner):
            try:
                return mindmaps.change(db, owner, body, graph)
            except LookupError as exc:
                raise Problem("STALE_VERSION") from exc
            except ValueError as exc:
                raise Problem("INVALID_INPUT", 422) from exc

        return perform(body, action, 200)

    @api.post("/quiz-jobs")
    def create_quiz(body: quizzes.Job, perform=write):
        def create(db, owner):
            try:
                return quizzes.enqueue(db, owner, body)
            except LookupError as exc:
                raise Problem("STALE_VERSION") from exc
            except OverflowError as exc:
                raise Problem("QUIZ_BUDGET", 429) from exc

        return perform(body, create, 202)

    @api.get("/quiz-jobs")
    def quiz_pool(goal_id: str = "", db=database, owner=user):
        return quizzes.pool(db, owner, goal_id)

    @api.post("/quiz-attempts")
    def quiz_answer(body: quizzes.Answer, perform=write):
        def submit(db, owner):
            try:
                return quizzes.submit(db, owner, body, clock(), graph)
            except LookupError as exc:
                raise Problem("STALE_VERSION") from exc

        return perform(body, submit, 200)

    @api.post("/sources")
    def source_action(body: library.Change, perform=write):
        def action(db, owner):
            try:
                return library.change(db, owner, body)
            except ValueError as exc:
                raise Problem("INVALID_INPUT", 422) from exc
            except LookupError as exc:
                raise Problem("STALE_VERSION") from exc

        return perform(body, action, 200)

    @api.get("/sources")
    def source_list(db=database, owner=user):
        return {"items": library.sources(db, owner)}

    @api.post("/sources/search")
    def retrieve(body: library.Query, db=database, owner=user):
        try:
            return library.search(db, owner, body, graph)
        except LookupError as exc:
            raise Problem("STALE_VERSION") from exc

    @api.get("/sources/{id}/{version}/{position}")
    def locate(id: str, version: int, position: int, db=database, owner=user):
        try:
            return {"lines": library.locate(db, owner, id, version, position)}
        except LookupError as exc:
            raise Problem("NOT_FOUND", 404) from exc

    @api.post("/reviews")
    def review_card(body: memory.Command, perform=write):
        def change(db, owner):
            try:
                return memory.apply(db, owner, body, clock(), graph)
            except courses.Unavailable as exc:
                raise Problem("MODEL_UNAVAILABLE", 503) from exc
            except LookupError as exc:
                raise Problem("STALE_VERSION") from exc
            except TimeoutError as exc:
                raise Problem("NOT_DUE") from exc
            except ValueError as exc:
                raise Problem("INVALID_INPUT", 422) from exc

        return perform(body, change, 200)

    @api.get("/cards/export")
    def export_cards(
        goal_id: str = "", include_legacy: bool = False, db=database, owner=user
    ):
        rows = memory.cards(db, owner, clock())
        return {
            "tsv": memory.export(
                [
                    r
                    for r in rows
                    if not goal_id
                    or r["goal_id"] == goal_id
                    or (include_legacy and not r["goal_id"])
                ]
            )
        }

    @api.post("/cases/{case_id}/submissions")
    def submit_case(case_id: Literal["campus"], body: campus.Turn, perform=write):
        def advance(db, owner):
            try:
                return campus.execute(db, owner, body, clock(), graph)
            except LookupError as exc:
                raise Problem("STALE_VERSION") from exc
            except ValueError as exc:
                raise Problem("INVALID_INPUT", 422) from exc

        return perform(body, advance, 200)

    @api.post("/english/turns")
    def english_turn(body: english.Command, perform=write):
        def advance(db, owner):
            try:
                return english.execute(db, owner, body, clock(), graph)
            except LookupError as exc:
                raise Problem("STALE_VERSION") from exc
            except ValueError as exc:
                raise Problem("INVALID_INPUT", 422) from exc

        return perform(body, advance, 200)

    @api.post("/auth/register", status_code=201)
    def register(body: Credentials, db=database, x_invite: str = Header("")):
        validate_password(body.password)
        if (
            not body.username.strip()
            or body.username.strip() != body.username
            or len(x_invite) > 128
        ):
            raise Problem("INVALID_INPUT", 422)
        invite = os.getenv("MASTERY_INVITE", "")
        if invite and (
            not x_invite.strip()
            or not secrets.compare_digest(invite.encode(), x_invite.encode())
        ):
            raise Problem("INVITE_REQUIRED", 403)
        salt = secrets.token_bytes(16)
        row = db.execute(
            """
            INSERT INTO account(id,username,salt,password_hash) VALUES (%s,%s,%s,%s)
            ON CONFLICT DO NOTHING RETURNING id AS user_id""",
            (uid(), body.username, salt, password_hash(body.password, salt)),
        ).fetchone()
        if not row:
            raise Problem("NAME_TAKEN")
        return row

    @api.post("/auth/login")
    def login(request: Request, body: Credentials, db=database):
        limits = login_guard.buckets(request, body.username)
        rows = login_guard.lock(db, limits, clock())
        now = clock()
        wait = max((r["until_at"] - now).total_seconds() for r in rows)
        if wait > 0:
            return login_guard.wait_response(wait)
        row = db.execute(
            "SELECT * FROM account WHERE username=%s FOR UPDATE", (body.username,)
        ).fetchone()
        candidate = password_hash(body.password, row["salt"] if row else bytes(16))
        if not row or not secrets.compare_digest(candidate, row["password_hash"]):
            return login_guard.failed(db, rows, limits, now)
        db.execute("DELETE FROM login_limit WHERE bucket=%s", (next(iter(limits)),))
        token = secrets.token_urlsafe(32)
        db.execute(
            "INSERT INTO login_token VALUES (%s,%s,%s)",
            (sha256(token.encode()).digest(), row["id"], clock() + timedelta(hours=1)),
        )
        return {
            "user_id": row["id"],
            "access_token": token,
            "token_type": "Bearer",
            "expires_in": 3600,
        }

    @api.post("/profile")
    def edit_profile(body: learner.ProfileEdit, db=database, owner=user):
        try:
            return learner.save(db, owner, body)
        except ValueError as exc:
            raise Problem("INVALID_AVATAR", 422) from exc

    @api.get("/profile/history")
    def activity(offset: int = 0, db=database, owner=user):
        if offset < 0 or offset > 2147483647:
            raise Problem("INVALID_INPUT", 422)
        return learner.history(db, owner, offset, 20)

    @api.post("/auth/password")
    def change_password(
        body: PasswordChange, db=database, owner=user, authorization: str = Header("")
    ):
        validate_password(body.new)
        # Keep credentials out of the study command queue and receipt table.
        row = db.execute(
            "SELECT salt,password_hash FROM account WHERE id=%s FOR UPDATE", (owner,)
        ).fetchone()
        digest = sha256(authorization.partition(" ")[2].encode()).digest()
        if not db.execute(
            "SELECT 1 FROM login_token WHERE digest=%s AND owner=%s AND expires_at>%s",
            (digest, owner, clock()),
        ).fetchone():
            raise Problem("UNAUTHENTICATED", 401)
        if not secrets.compare_digest(
            password_hash(body.current, row["salt"]), row["password_hash"]
        ):
            raise Problem("WRONG_PASSWORD", 403)
        if body.current == body.new:
            raise Problem("SAME_PASSWORD", 422)
        salt = secrets.token_bytes(16)
        db.execute(
            "UPDATE account SET salt=%s,password_hash=%s WHERE id=%s",
            (salt, password_hash(body.new, salt), owner),
        )
        db.execute(
            "DELETE FROM login_token WHERE owner=%s AND digest<>%s", (owner, digest)
        )
        return {"changed": True}

    @api.post("/auth/logout")
    def sign_out(db=database, owner=user, authorization: str = Header("")):
        digest = sha256(authorization.partition(" ")[2].encode()).digest()
        db.execute(
            "DELETE FROM login_token WHERE owner=%s AND digest=%s", (owner, digest)
        )
        return {"signed_out": True}

    @api.post("/goals")
    def goal(body: Goal, perform=write):
        def create(db, owner):
            gid = uid()
            db.execute(
                "INSERT INTO goal VALUES (%s,%s,%s,%s)",
                (gid, owner, body.title, body.daily_minutes),
            )
            return dict(goal_id=gid, **body.model_dump())

        return perform(body, create)

    @api.post("/sessions")
    def start(body: Practice | Review, perform=write):
        def create(db, owner):
            required(
                db.execute(
                    "SELECT id FROM goal WHERE id=%s AND owner=%s AND NOT EXISTS (SELECT FROM course WHERE goal_id=goal.id)",
                    (body.goal_id, owner),
                ).fetchone()
            )
            sid = uid()
            item = "q1-v1"
            card = version = None
            if isinstance(body, Review):
                card = body.card_id
                row = required(
                    db.execute(
                        """
                    SELECT c.item_id,r.version,r.due_at FROM card c JOIN review_state r ON r.card_id=c.id
                    WHERE c.id=%s AND c.owner=%s AND c.goal_id=%s AND r.owner_mode='app'""",
                        (card, owner, body.goal_id),
                    ).fetchone()
                )
                if row["due_at"] > clock():
                    raise Problem("NOT_DUE")
                item, version = row["item_id"], row["version"]
            db.execute(
                "INSERT INTO study_session(id,goal_id,card_id,card_version) VALUES (%s,%s,%s,%s)",
                (sid, body.goal_id, card, version),
            )
            open_round(db, sid, item)
            return snapshot(db, owner, sid)

        return perform(body, create)

    @api.get("/sessions/{id}")
    def resume(id: str, db=database, owner=user):
        return snapshot(db, owner, id)

    @api.get("/sessions/{id}/next")
    def question(id: str, db=database, owner=user):
        return public_question(current(db, owner, id))

    @api.post("/sessions/{id}/hints")
    def hint(id: str, body: Hint, perform=write):
        def reveal(db, owner):
            row = current(db, owner, id, body)
            if row["hint_level"] >= 2:
                raise Problem("HINT_LIMIT")
            db.execute(
                "UPDATE round SET hint_level=hint_level+1 WHERE token=%s",
                (body.attempt_token,),
            )
            db.execute("UPDATE study_session SET version=version+1 WHERE id=%s", (id,))
            event(
                db,
                owner,
                body.attempt_token,
                clock(),
                "hint",
                {"level": row["hint_level"] + 1},
            )
            return public_question(current(db, owner, id))

        return perform(body, reveal, 200)

    @api.post("/attempts")
    def attempt(body: Submission, perform=write):
        return perform(body, lambda db, owner: grade(db, owner, body, clock()))

    @api.get("/attempts/{id}")
    def feedback(id: str, db=database, owner=user):
        return required(
            db.execute(
                "SELECT feedback FROM attempt WHERE id=%s AND owner=%s", (id, owner)
            ).fetchone()
        )["feedback"]

    def active_session(db, owner):
        # Select a resumable round before a finished lesson. Ignore obsolete reviews.
        session = db.execute(
            """
            SELECT s.id, s.goal_id, s.card_id IS NOT NULL AS reviewing
            FROM study_session s JOIN goal g ON g.id=s.goal_id
            LEFT JOIN round r ON r.session_id=s.id AND NOT r.closed
            LEFT JOIN review_state rs ON rs.card_id=s.card_id
            WHERE g.owner=%s AND (s.card_id IS NULL OR
                (r.token IS NOT NULL AND rs.version=s.card_version AND rs.owner_mode='app'))
            ORDER BY (r.token IS NOT NULL) DESC, s.created_seq DESC LIMIT 1
            """,
            (owner,),
        ).fetchone()
        return session

    @api.post("/word-reviews")
    def review_word(body: wordcards.Review, perform=write):
        def submit(db, owner):
            session = active_session(db, owner)
            try:
                return wordcards.review(
                    db,
                    owner,
                    body,
                    clock(),
                    courses.snapshot(db, owner, clock()),
                    session and session["goal_id"],
                )
            except LookupError as exc:
                raise Problem("STALE_VERSION") from exc

        return perform(body, submit, 200)

    @api.get("/study")
    def study(db=database, owner=user):
        session = active_session(db, owner)
        states = courses.snapshot(db, owner, clock())
        cards = db.execute(
            """
            SELECT i.prompt, a.feedback, rs.due_at
            FROM card c JOIN review_state rs ON rs.card_id=c.id
            JOIN item_version i ON i.id=c.item_id
            JOIN attempt a ON a.id=c.source_attempt_id
            WHERE c.owner=%s AND rs.owner_mode='app' AND i.active
            ORDER BY rs.due_at,c.id
            """,
            (owner,),
        ).fetchall()
        latest = db.execute(
            "SELECT attempt_id FROM learning_event WHERE owner=%s AND attempt_id IS NOT NULL ORDER BY seq DESC LIMIT 1",
            (owner,),
        ).fetchone()
        activity_summary = learner.summary(db, owner, clock())
        return {
            "profile": learner.profile(db, owner),
            "activity": activity_summary,
            "courses": [s for s in states if s["confirmed"] and s["folder"] == "open"],
            "notes": db.execute(
                """SELECT c.goal_id,t.version,t.input FROM course c JOIN goal g ON g.id=c.goal_id
                JOIN course_task a ON a.goal_id=c.goal_id JOIN course_turn t ON t.goal_id=c.goal_id
                WHERE g.owner=%s AND c.folder='open' AND t.action='notes' ORDER BY t.at DESC""",
                (owner,),
            ).fetchall(),
            "drafts": [
                s for s in states if not s["confirmed"] and s["folder"] == "open"
            ],
            "shelved": [s for s in states if s["folder"] != "open"],
            "word_decks": wordcards.decks(
                db, owner, clock(), states, session and session["goal_id"]
            ),
            "streak": activity_summary["streak"],
            "week": followup.view(db, owner, clock()),
            "advisor": advisor_state(db, owner),
            "english": english.view(db, owner),
            "campus": campus.view(db, owner),
            "memory": memory.cards(db, owner, clock()),
            "latest_attempt_id": latest["attempt_id"] if latest else None,
            "session_id": session["id"] if session else None,
            "reviewing": bool(session and session["reviewing"]),
            "mistakes": [dict(row, due_at=stamp(row["due_at"])) for row in cards],
        }

    @api.get("/reviews/due")
    def due(db=database, owner=user):
        now = clock()
        rows = db.execute(
            """
            SELECT c.id AS card_id,c.goal_id,c.source_attempt_id,c.item_id AS item_version_id,
                   i.prompt AS front,r.due_at FROM review_state r JOIN card c ON c.id=r.card_id
            JOIN item_version i ON i.id=c.item_id
            WHERE r.owner=%s AND r.owner_mode='app' AND i.active AND r.due_at<=%s
            ORDER BY r.due_at,c.id""",
            (owner, now),
        ).fetchall()
        return {
            "as_of": stamp(now),
            "items": [dict(r, due_at=stamp(r["due_at"])) for r in rows],
        }

    app.include_router(api)
    return app
