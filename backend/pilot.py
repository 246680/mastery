"""Compose-only processes. Local development retains its embedded workers."""

import os
import sys
import time
from pathlib import Path

import library
import main
import originals
import psycopg
import quizzes
import uvicorn


def readiness(url):
    with psycopg.connect(url, connect_timeout=3) as db:
        # Resolve critical columns even on an empty database.
        db.execute("SELECT due_at,owner_mode FROM review_state LIMIT 0")
        db.execute("SELECT feedback FROM attempt LIMIT 0")
        db.execute("SELECT source_id,version,position FROM passage LIMIT 0")
        db.execute("SELECT digest,content FROM source LIMIT 0")
        db.execute("SELECT owner FROM learner_profile LIMIT 0")
        db.execute("SELECT submitted_at, hinted_at FROM week_item LIMIT 0")
    if not os.access(originals.folder, os.W_OK):
        raise RuntimeError("Private volume unavailable")


def api(url, clock=main.utcnow):
    app = main.create_app(url, clock=clock, embedded_workers=False)
    originals.reconcile(url, repair=True)

    @app.get("/health")
    def health():
        readiness(url)
        return {"status": "ok", "version": "0.19.0"}

    uvicorn.run(app, host="0.0.0.0", port=8000, access_log=False)


def worker(url):
    cleanup = 0
    while True:
        if time.monotonic() >= cleanup:
            originals.reconcile(url)
            cleanup = time.monotonic() + 60
        indexed = library.work(url)
        Path("/tmp/alive").touch()
        generated = quizzes.work(url)
        Path("/tmp/alive").touch()
        if not (indexed or generated):
            time.sleep(1)


if __name__ == "__main__":
    os.umask(0o077)
    url = os.environ["DATABASE_URL"]
    if sys.argv[1] == "check":
        print("Verified files:", originals.reconcile(url, check=True))
    elif sys.argv[1] == "prune":
        originals.reconcile(url)
    else:
        {"worker": worker, "api": api}[sys.argv[1]](url)
