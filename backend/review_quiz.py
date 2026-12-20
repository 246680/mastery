"""Local operator command. Requires OS access to the database; never exposed over student HTTP."""

import argparse
import json

import psycopg
from dev import database
from psycopg.rows import dict_row
from quizzes import JOIN, review


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("action", choices=["list", "approve", "reject", "withdraw"])
    parser.add_argument("id", nargs="?")
    parser.add_argument("--reviewer")
    parser.add_argument("--reason")
    parser.add_argument("--verified-unique", action="store_true")
    args = parser.parse_args()
    if args.action != "list" and not (args.id and args.reviewer and args.reason):
        parser.error("需要草题 ID、--reviewer、--reason")
    if args.action == "approve" and not args.verified_unique:
        parser.error("请核实唯一正确答案、原文支持和无重复后指定 --verified-unique")
    with database() as url, psycopg.connect(url, row_factory=dict_row) as db:
        if args.action == "list":
            for r in db.execute(
                "SELECT d.*,s.name,p.version,p.page,p.paragraph,p.body,j.skill,j.difficulty,j.elapsed_ms,j.tokens,j.cost_usd"
                + JOIN
                + "ORDER BY j.created DESC"
            ):
                print(json.dumps(r, ensure_ascii=False, default=str))
        else:
            review(db, args.id, args.action, args.reviewer, args.reason)
            print(args.action, args.id)


if __name__ == "__main__":
    main()
