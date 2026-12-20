"""Cold, project-scoped backup and restore. Use only trusted, private backups."""

import argparse
import hashlib
import json
import os
import re
import subprocess
import tarfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
DB = ["exec", "-T", "db"]
TOOLS = ["run", "--rm", "-T", "--no-deps", "api"]


def digest(path):
    with path.open("rb") as f:
        return hashlib.file_digest(f, "sha256").hexdigest()


def inspect_files(path):
    seen = set()
    with tarfile.open(path, "r:") as archive:
        for entry in archive:
            if entry.name == "." and entry.isdir():
                continue
            name = entry.name.removeprefix("./")
            if (
                not entry.isfile()
                or not re.fullmatch("[a-f0-9]{64}", name)
                or name in seen
            ):
                raise ValueError("Unexpected archive entry")
            with archive.extractfile(entry) as f:
                if hashlib.file_digest(f, "sha256").hexdigest() != name:
                    raise ValueError("Original does not match digest")
            seen.add(name)
    return len(seen)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("action", choices=["backup", "restore", "verify"])
    parser.add_argument("directory", type=Path)
    parser.add_argument("--project", default="mastery-trial")
    args = parser.parse_args()
    folder = args.directory.resolve()
    os.chdir(ROOT)
    project = args.project
    if not re.fullmatch("[a-z0-9][a-z0-9_-]*", project):
        raise ValueError("Invalid Compose project")
    prefix = ["docker", "compose", "-f", "compose.yaml", "-p", project]
    if os.getenv("MASTERY_CLOUD") == "1":
        prefix.extend(["-f", "deploy/cloud.yaml"])
        if os.getenv("MASTERY_OFFLINE") == "1":
            prefix.extend(["-f", "deploy/offline.yaml"])

    def run(*cmd, **kw):
        return subprocess.run([*prefix, *cmd], check=True, **kw)

    def query(sql):
        return (
            run(*DB, "psql", "-U", "mastery", "-Atc", sql, stdout=subprocess.PIPE)
            .stdout.decode()
            .strip()
        )

    db = folder / "database.dump"
    files = folder / "originals.tar"
    manifest = folder / "manifest.json"
    if args.action == "backup":
        active = (
            run("ps", "--status", "running", "--services", stdout=subprocess.PIPE)
            .stdout.decode()
            .split()
        )
        if not {"db", "api", "proxy", "worker"} <= set(active):
            raise RuntimeError("Start the complete trial stack first")
        folder.mkdir(parents=True, exist_ok=False)
        try:
            run("stop", "proxy", "api", "worker")
            run(*TOOLS, "python", "pilot.py", "prune")
            run(*TOOLS, "python", "pilot.py", "check")
            with db.open("xb") as f:
                run(*DB, "pg_dump", "-Fc", "-U", "mastery", "mastery", stdout=f)
            with files.open("xb") as f:
                run(*TOOLS, "tar", "-C", "/private", "-cf", "-", ".", stdout=f)
            meta = {
                "project": project,
                "schema": query("select max(name) from schema_version"),
                "postgres": query("show server_version"),
                "images": run("config", "--images", stdout=subprocess.PIPE)
                .stdout.decode()
                .split(),
                "count": inspect_files(files),
                "database": digest(db),
                "originals": digest(files),
            }
            manifest.write_text(json.dumps(meta, indent=2), encoding="utf8")
        finally:
            run("up", "--no-build", "-d", "--wait")
    else:
        meta = json.loads(manifest.read_text(encoding="utf8"))
        if (
            digest(db) != meta["database"]
            or digest(files) != meta["originals"]
            or inspect_files(files) != meta["count"]
        ):
            raise ValueError("Snapshot checksum mismatch")
        if args.action == "restore":
            volumes = (
                subprocess.check_output(["docker", "volume", "ls", "-q"])
                .decode()
                .split()
            )
            if (
                project == meta["project"]
                or any(f"{project}_{v}" in volumes for v in ("database", "files"))
                or run("ps", "-aq", stdout=subprocess.PIPE).stdout.strip()
            ):
                raise RuntimeError(
                    "Restore requires a new Compose project with unused volumes"
                )
            run("up", "-d", "--no-build", "--wait", "db")
            if query("select count(*) from pg_tables where schemaname='public'") != "0":
                raise RuntimeError("Target database is not empty")
            run("run", "--rm", "--no-deps", "-T", "volume-init")
            with db.open("rb") as f:
                run(
                    *DB,
                    "pg_restore",
                    "--single-transaction",
                    "--exit-on-error",
                    "--no-owner",
                    "-U",
                    "mastery",
                    "-d",
                    "mastery",
                    stdin=f,
                )
            with files.open("rb") as f:
                run(
                    *TOOLS,
                    "tar",
                    "--no-same-owner",
                    "-C",
                    "/private",
                    "-xf",
                    "-",
                    stdin=f,
                )
            if query("select max(name) from schema_version") != meta["schema"]:
                raise RuntimeError("Unexpected schema")
            # Verify before API startup can repair a missing legacy file.
            run(*TOOLS, "python", "pilot.py", "check")
            run("up", "-d", "--no-build", "--wait")
    print(args.action, "OK", project, meta["schema"], meta["count"], "originals")


if __name__ == "__main__":
    main()
