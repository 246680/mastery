"""Local-only development database and HTTP entry point."""

import os
from contextlib import contextmanager
from pathlib import Path

import uvicorn
from main import create_app


@contextmanager
def database():
    if url := os.getenv("DATABASE_URL"):
        yield url
    else:
        import pgserver

        server = pgserver.get_server(Path(__file__).with_name(".pg-dev").resolve())
        try:
            yield server.get_uri()
        finally:
            server.cleanup()


if __name__ == "__main__":
    with database() as url:
        uvicorn.run(create_app(url), host="127.0.0.1", port=8000)
