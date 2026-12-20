"""P12 learner acceptance. Only the disposable test server injects failures."""

import argparse
import json
import os
import subprocess
import sys
import time
from contextlib import contextmanager
from datetime import UTC, datetime, timedelta
from uuid import uuid4

import httpx
import pgserver
import psycopg
import uvicorn
from main import ROOT, create_app
from psycopg.rows import dict_row
from quizzes import QuizProvider, review

PACKAGE = "cn.mastery.study.integration"
APK = ROOT.parent / "android/app/build/outputs/apk"
PORT = 18080
EVIDENCE = ROOT.parent / "docs/P12"


class TestProvider(QuizProvider):
    def generate(self, payload):
        if payload["difficulty"] == "advanced":
            raise TimeoutError("P12 injected timeout")
        if "--fixture" not in sys.argv:
            return super().generate(payload)
        assert payload["body"] == "The orientation meeting takes place in Room 305."
        return {
            "tokens": 0,
            "questions": [
                {
                    "prompt": "Where does the orientation meeting take place?",
                    "choices": ["Room 305", "Room 306", "Room 307", "Room 308"],
                    "correct_choice_index": 0,
                    "reason": "The meeting location is Room 305.",
                    "evidence": payload["body"],
                }
            ],
        }


def serve(url, seconds):
    now = datetime(2026, 1, 1, 9, tzinfo=UTC) + timedelta(seconds=seconds)
    import quizzes
    from advisor import Models

    quizzes.QuizProvider = TestProvider

    app = create_app(url, clock=lambda: now, models=Models([]))

    async def simulate_loss(scope, receive, send):
        async def intercept(message):
            if (
                seconds == 0
                and scope.get("path") == "/api/v1/attempts"
                and message["type"] == "http.response.body"
                and b'"correct":false' in message["body"]
            ):
                # Terminate only this test server after COMMIT, before sending the body.
                os._exit(42)
            await send(message)

        await app(scope, receive, intercept)

    uvicorn.run(simulate_loss, host="127.0.0.1", port=PORT, log_level="warning")


@contextmanager
def service(url, seconds):
    flags = ["--fixture"] if "--fixture" in sys.argv else []
    proc = subprocess.Popen(
        [sys.executable, __file__, "serve", url, str(seconds), *flags]
    )
    try:
        for _ in range(160):
            if proc.poll() is not None:
                raise RuntimeError("Test server failed to start")
            try:
                with httpx.Client(trust_env=False, timeout=0.4) as client:
                    if (
                        client.get(f"http://127.0.0.1:{PORT}/api/v1/study").status_code
                        == 401
                    ):
                        break
            except httpx.TransportError:
                time.sleep(0.1)
        else:
            raise TimeoutError("Test HTTP server")
        yield proc
    finally:
        if proc.poll() is None:
            proc.terminate()
        proc.wait(timeout=10)


def verify(adb_path, device):
    fixture = "--fixture" in sys.argv
    output_dir = EVIDENCE / ("fixture" if fixture else "real")
    output_dir.mkdir(parents=True, exist_ok=True)

    def adb(*args):
        return subprocess.check_output(
            [adb_path, "-s", device, *args],
            timeout=110,
            encoding="utf8",
            errors="replace",
        )

    def run(method):
        adb("shell", "am", "force-stop", PACKAGE)
        output = adb(
            "shell",
            "am",
            "instrument",
            "-w",
            "-e",
            "p04",
            "yes",
            "-e",
            "cet",
            "yes" if (ROOT / ".dicts/CET4_T.json").exists() else "no",
            "-e",
            "class",
            f"cn.mastery.study.OnlineTest#{method}",
            PACKAGE + ".test/androidx.test.runner.AndroidJUnitRunner",
        )
        if "OK (1 test)" not in output:
            raise AssertionError(output[:1000] + output[1000:][-1500:])
        print(method, "OK", flush=True)

    if "tcp:8000 " in adb("reverse", "--list"):
        raise RuntimeError(
            "Device port 8000 already forwarded. Use a free test device."
        )
    for file in ["debug/app-debug.apk", "androidTest/debug/app-debug-androidTest.apk"]:
        apk = APK / file
        with open(apk.parent / "output-metadata.json", encoding="utf8") as metadata:
            expected = PACKAGE + (".test" if "androidTest" in file else "")
            if json.load(metadata)["applicationId"] != expected:
                raise RuntimeError("Build with -Pintegration before running this test")
        if (
            "package:" + expected
            in adb("shell", "pm", "list", "packages", expected).splitlines()
        ):
            adb("uninstall", expected)
        print(adb("install", str(apk)))
    server = pgserver.get_server(
        ROOT / (".pg-test-" + uuid4().hex), cleanup_mode="delete"
    )
    try:
        url = server.get_uri()
        adb("reverse", "tcp:8000", f"tcp:{PORT}")
        with service(url, 0):
            run("library")
            screenshot = subprocess.check_output(
                [
                    adb_path,
                    "-s",
                    device,
                    "exec-out",
                    "run-as",
                    PACKAGE,
                    "cat",
                    "files/citation.png",
                ]
            )
            assert screenshot.startswith(b"\x89PNG")
            (output_dir / "citation.png").write_bytes(screenshot)
            for _ in range(180):
                with psycopg.connect(url, row_factory=dict_row) as db:
                    job = db.execute(
                        "SELECT * FROM quiz_job WHERE difficulty='basic'"
                    ).fetchone()
                    if job["state"] == "failed":
                        raise AssertionError(job["error"])
                    if job["state"] == "review":
                        draft = db.execute(
                            "SELECT * FROM quiz_draft ORDER BY prompt LIMIT 1"
                        ).fetchone()
                        print(
                            "CI fixture" if fixture else "DeepTutor",
                            draft["prompt"],
                            draft["choices"],
                            draft["answer"],
                            job["elapsed_ms"],
                            job["tokens"],
                            flush=True,
                        )
                        assert (
                            draft["evidence"]
                            == "The orientation meeting takes place in Room 305."
                        )
                        assert draft["choices"][draft["answer"]] == "Room 305"
                        assert (
                            draft["prompt"]
                            == "Where does the orientation meeting take place?"
                        )
                        assert draft["choices"] == [
                            "Room 305",
                            "Room 306",
                            "Room 307",
                            "Room 308",
                        ]
                        review(
                            db,
                            draft["id"],
                            "approve",
                            "fixture" if fixture else "project-owner (P10 sample only)",
                            "Fixture only"
                            if fixture
                            else "P10 approval reused for identical question and passage",
                        )
                        break
                time.sleep(1)
            else:
                raise TimeoutError("quiz generation")
            for _ in range(30):
                with psycopg.connect(url) as db:
                    row = db.execute(
                        "SELECT state,error,tries FROM quiz_job WHERE difficulty='advanced'"
                    ).fetchone()
                    if row == ("failed", "timeout", 2):
                        break
                time.sleep(1)
            else:
                raise AssertionError("advanced timeout not observed")
            print("Two timeouts, practicing reviewed inventory", flush=True)
            run("generatedQuiz")
            screenshot = subprocess.check_output(
                [
                    adb_path,
                    "-s",
                    device,
                    "exec-out",
                    "run-as",
                    PACKAGE,
                    "cat",
                    "files/map.png",
                ]
            )
            assert screenshot.startswith(b"\x89PNG")
            (output_dir / "map.png").write_bytes(screenshot)
        run("mapOffline")
        with service(url, 600):
            run("mapForgot")
        with service(url, 1200):
            run("mapRetest")
        with service(url, 0):
            run("interview")
        with service(url, 0) as proc:
            run("plan")
            run("tutor")
            run("exam")
            run("mailDraft")
            run("mailReview")
            run("firstRun")
            run("loseResponse")
            assert proc.wait(timeout=5) == 42
        run("offlineRestart")
        with service(url, 599):
            run("recovered")
        with psycopg.connect(url) as db:
            events = db.execute(
                "SELECT event FROM case_turn ORDER BY version"
            ).fetchall()
            assert [row[0]["action"] for row in events] == [
                "draft",
                "reply",
                "hint",
                "reply",
                "revise",
                "challenge",
            ]
            assert events[-1][0]["edition"] == 2
            assert not events[0][0]["notes"][2]["met"]
            assert all(note["met"] for note in events[4][0]["notes"])
            print("Mail events and revised evidence OK", flush=True)
            counts = db.execute("""
                SELECT (SELECT count(*) FROM attempt WHERE NOT (feedback->>'correct')::boolean),
                       (SELECT count(*) FROM learning_event WHERE kind='wrong'),
                       (SELECT count(*) FROM review_state),
                       (SELECT count(*) FROM receipt WHERE body->>'correct'='false'),
                       (SELECT samples FROM skill_state WHERE skill='context_choice')
            """).fetchone()
            print("Wrong attempt, event, schedule, receipt, sample", counts, flush=True)
            assert counts == (1, 1, 1, 1, 1)
        with service(url, 600):
            run("review")
            run("memory")
        with service(url, 1200):
            run("relearn")
        with psycopg.connect(url) as db:
            actions = db.execute(
                "SELECT action FROM memory_event ORDER BY at,version"
            ).fetchall()
            assert actions.count(("forgot",)) == 4 and actions.count(("answer",)) == 3
            print("Memory self rating, handover, baseline and relearning OK")
    finally:
        server.cleanup()
        adb("reverse", "--remove", "tcp:8000")


if __name__ == "__main__":
    if sys.argv[1:2] == ["serve"]:
        serve(sys.argv[2], int(sys.argv[3]))
    else:
        parser = argparse.ArgumentParser()
        parser.add_argument("--fixture", action="store_true")
        parser.add_argument("--adb", default="adb")
        parser.add_argument("--device", default="emulator-5554")
        args = parser.parse_args()
        verify(args.adb, args.device)
