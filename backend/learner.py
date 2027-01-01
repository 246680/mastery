"""Account-scoped profile, activity summary and history."""

import base64
from datetime import timedelta, timezone
from io import BytesIO

from PIL import Image
from pydantic import BaseModel, ConfigDict, Field

ZONE = timezone(timedelta(hours=8))


class ProfileEdit(BaseModel):
    model_config = ConfigDict(strict=True, extra="forbid", str_strip_whitespace=True)
    nickname: str | None = Field(
        min_length=1, max_length=24, pattern=r"^[^\x00-\x1f\x7f]+$"
    )
    avatar: str | None = Field(default=None, max_length=131072)


def save(db, owner, changes):
    avatar = None
    if changes.avatar:
        try:
            raw = base64.b64decode(changes.avatar, validate=True)
            with Image.open(BytesIO(raw), formats=["JPEG"]) as image:
                if image.width != image.height or image.width > 384:
                    raise ValueError
                # Re-encode rather than retaining metadata or trailing bytes.
                dst = BytesIO()
                image.convert("RGB").save(dst, format="JPEG", quality=88)
                avatar = dst.getvalue()
                if len(avatar) > 98304:
                    raise ValueError
        except (ValueError, OSError, Image.DecompressionBombError) as exc:
            raise ValueError from exc
    db.execute(
        """INSERT INTO learner_profile(owner,nickname,avatar) VALUES (%s,%s,%s)
        ON CONFLICT(owner) DO UPDATE SET nickname=excluded.nickname,
        avatar=CASE WHEN %s THEN excluded.avatar ELSE learner_profile.avatar END""",
        (owner, changes.nickname, avatar, "avatar" in changes.model_fields_set),
    )
    return profile(db, owner)


def profile(db, owner):
    row = db.execute(
        """SELECT p.nickname,p.avatar FROM learner_profile p WHERE p.owner=%s""",
        (owner,),
    ).fetchone()
    return {
        "nickname": row and row["nickname"],
        "avatar": base64.b64encode(row["avatar"]).decode()
        if row and row["avatar"]
        else None,
    }


def history(db, owner, offset, size):
    rows = db.execute(
        """WITH page AS (
             SELECT at,label,event_key,left(title,140) AS title FROM learner_activity
             WHERE owner=%s ORDER BY at DESC,event_key DESC LIMIT %s OFFSET %s
           )
           SELECT p.at, CASE t.action WHEN 'lesson' THEN '专项微课'
                 WHEN 'check' THEN '专项作答' WHEN 'defer' THEN '推迟专项'
                 WHEN 'explain' THEN '专项追问'
                 ELSE p.label END AS label, p.title
           FROM page p LEFT JOIN course_turn t ON p.event_key LIKE 'course:%%'
             AND t.goal_id=split_part(p.event_key,':',2)
             AND t.version::text=split_part(p.event_key,':',3)
           ORDER BY p.at DESC,p.event_key DESC""",
        (owner, size + 1, offset),
    ).fetchall()
    return {"items": rows[:size], "more": len(rows) > size}


def summary(db, owner, now):
    days = db.execute(
        """SELECT (at AT TIME ZONE INTERVAL '+08:00')::date AS day,count(*) AS total
        FROM learner_activity WHERE owner=%s GROUP BY day ORDER BY day DESC""",
        (owner,),
    ).fetchall()
    today = now.astimezone(ZONE).date()
    counts = {r["day"]: r["total"] for r in days}
    streak = 0
    while today - timedelta(days=streak) in counts:
        streak += 1
    return {
        "days": len(days),
        "streak": streak,
        "events": sum(counts.values()),
        "week": [
            {"day": day.isoformat(), "count": counts.get(day, 0)}
            for day in (today - timedelta(days=n) for n in reversed(range(7)))
        ],
        **history(db, owner, 0, 3),
    }
