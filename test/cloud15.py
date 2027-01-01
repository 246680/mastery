"""Local TLS drill only. Use the lab certificate and an isolated database."""

import base64
import os
import socket
import ssl
import time
from unittest.mock import patch
from uuid import uuid4

import httpx

resolve = socket.getaddrinfo
ctx = ssl.create_default_context(cafile="deploy/local/cloud/lab15/server.crt")
with (
    patch("socket.getaddrinfo", lambda h, p, *a: resolve("127.0.0.1", p, *a)),
    httpx.Client(
        base_url="https://10.0.2.2:18443/api/v1/",
        verify=ctx,
        trust_env=False,
        timeout=90,
    ) as c,
):
    cred = {"username": "tls" + uuid4().hex[:8], "password": uuid4().hex}
    assert c.post("auth/register", json=cred).status_code == 403
    assert (
        c.post(
            "auth/register", headers={"X-Invite": os.environ["MASTERY_LAB_INVITE"]}, json=cred
        ).status_code
        == 201
    )
    c.headers["Authorization"] = (
        "Bearer "
        + c.post("auth/login", json=cred).raise_for_status().json()["access_token"]
    )

    def post(path, **obj):
        return (
            c.post(path, json=obj, headers={"Idempotency-Key": uuid4().hex})
            .raise_for_status()
            .json()
        )

    goal = post("goals", title="Study", daily_minutes=20)["goal_id"]
    post("followup", action="join")
    assert c.get("study").json()["week"]["status"] == "active"
    body = b"The orientation meeting takes place in Room 305. It starts at 2 pm on Friday. Please bring a notebook."
    ref = post(
        "sources",
        action="upload",
        goal_id=goal,
        name="class.txt",
        data=base64.b64encode(body).decode(),
    )
    for _ in range(60):
        time.sleep(1)
        if c.get("sources").json()["items"][0]["state"] == "ready":
            break
    hits = post("sources/search", question="orientation meeting", sources=[ref])["hits"]
    assert "305" in hits[0]["body"]
    print("TLS invite login followup worker pgvector OK")
    try:
        c.get("https://127.0.0.1:18443/health")
    except httpx.ConnectError as e:
        assert "CERTIFICATE_VERIFY_FAILED" in str(e)
    else:
        raise AssertionError("wrong host accepted")
    print("wrong IP rejected")
    if os.getenv("P15_LIVE_TEST") == "yes":
        for v, value in enumerate(["写英文邮件", "", "20", "工作日", "changes"]):
            response = c.post(
                "advisor/turns",
                json={
                    "version": v,
                    "action": "answer" if value else "skip",
                    "value": value,
                },
                headers={"Idempotency-Key": uuid4().hex},
            ).raise_for_status()
            assert "event: committed" in response.text
        plan = c.get("study").json()["advisor"]
        print("Advisor", plan["source"], len(plan["draft"]))
        assert plan["source"] == "deepseek-flash" and 5 <= len(plan["draft"]) <= 7
        post(
            "quiz-jobs",
            source_id=ref["id"],
            position=0,
            version=1,
            difficulty="basic",
            skill="detail",
        )
        for _ in range(160):
            time.sleep(2)
            pool = c.get("quiz-jobs").raise_for_status().json()
            job = pool["jobs"][0]
            if job["state"] not in ("queued", "running"):
                break
        print("DeepTutor", job["state"], job["error"])
        assert job["state"] == "review" and pool["next"] is None
