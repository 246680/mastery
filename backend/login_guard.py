"""Persistent, transaction-scoped backoff shared by API workers."""

import logging
import math
import os
from datetime import timedelta
from hashlib import sha256

from fastapi.responses import JSONResponse


def buckets(request, username):
    ip = request.client.host if request.client else "unknown"
    if os.getenv("MASTERY_TRUST_PROXY") == "1":
        ip = request.headers.get("x-real-ip", ip)
    device = request.headers.get("x-device-id", "")[:64]
    keys = {"account": (username, 5), "ip": (ip, 30)}
    if device:
        keys["device"] = (device, 10)
    return {
        kind + ":" + sha256(value.encode()).hexdigest(): threshold
        for kind, (value, threshold) in keys.items()
    }


def lock(db, limits, now):
    db.execute(
        "DELETE FROM login_limit WHERE updated < %s", (now - timedelta(hours=1),)
    )
    for key in sorted(limits):
        db.execute(
            "INSERT INTO login_limit VALUES (%s,0,%s,%s) ON CONFLICT DO NOTHING",
            (key, now, now),
        )
    return db.execute(
        "SELECT * FROM login_limit WHERE bucket=ANY(%s) ORDER BY bucket FOR UPDATE",
        (list(limits),),
    ).fetchall()


def wait_response(seconds):
    return JSONResponse(
        {"code": "LOGIN_DELAY", "message": "请稍后再试"},
        429,
        headers={"Retry-After": str(math.ceil(seconds))},
    )


def failed(db, rows, limits, now):
    wait = 0
    for row in rows:
        key = row["bucket"]
        failures = (
            1 if now - row["updated"] >= timedelta(minutes=15) else row["failures"] + 1
        )
        excess = failures - limits[key]
        delay = 0 if excess < 0 else 900 if excess >= 5 else 5 * 2**excess
        db.execute(
            "UPDATE login_limit SET failures=%s,updated=%s,until_at=%s WHERE bucket=%s",
            (failures, now, now + timedelta(seconds=delay), key),
        )
        wait = max(wait, delay)
    logging.getLogger(__name__).warning(
        "login failure account=%s delay=%d", next(iter(limits))[:20], wait
    )
    # Return a response so failed attempts commit along with the counters.
    if wait:
        return wait_response(wait)
    return JSONResponse({"code": "UNAUTHENTICATED", "message": "UNAUTHENTICATED"}, 401)
