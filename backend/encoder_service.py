"""Single shared CPU encoder for the small-host Compose network only."""

import threading

import uvicorn
from fastapi import FastAPI
from library import vectors
from pydantic import BaseModel, Field

app = FastAPI(docs_url=None, redoc_url=None, openapi_url=None)
lock = threading.Lock()


class Batch(BaseModel):
    texts: list[str] = Field(min_length=1, max_length=16)
    query: bool


@app.get("/health")
def health():
    return {"ready": True}


@app.post("/vectors")
def encode(batch: Batch):
    with lock:
        return vectors(batch.texts, batch.query)


if __name__ == "__main__":
    uvicorn.run(app, host="0.0.0.0", port=8090, access_log=False)
