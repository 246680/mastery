"""Local disposable server for OnlineTest#dailyPractice. Opt in to live checks with --live."""

import sys
from unittest.mock import patch
from uuid import uuid4

import pgserver
import uvicorn

import courses
from main import ROOT, create_app
from verify_courses import fake

original = courses.generate


def model(ins, ctx):
    if "课程顾问" in ins:
        return {
            "goal": "学习两位数加法",
            "brief": "两位数加法",
            "question": "想从进位还是不进位开始？",
        }
    if "5至7" in ins:
        plan = fake(ins, ctx)
        for i, title in enumerate(
            ["不进位加法", "个位进位", "十位进位", "验算", "应用题"]
        ):
            plan["modules"][i].update(
                title=title,
                purpose="练习两位数相加",
                pitfall="注意数位",
                task="计算两个两位数之和",
                evidence="独立正确计算并说明原因",
            )
        return dict(
            plan,
            points=[
                {
                    "module": 1,
                    "title": "两位数不进位加法",
                    "criterion": "正确计算两位数相加的和",
                }
            ],
        )
    if "专项微课" in ins or "专项验收" in ins:
        if "--live" in sys.argv:
            print(
                "Live request", "grade" if "专项验收" in ins else "lesson", flush=True
            )
            result = original(ins, ctx)
            print("Live response", list(result.keys()), flush=True)
            return result
        if "专项微课" in ins:
            return {
                "concept": "个位和个位相加，十位和十位相加。",
                "example": "12 + 23 = 35",
                "question": "23 + 42 等于几？"
                if not ctx["previous"]
                else "31 + 24 等于几？",
            }
        return {
            "correct": False,
            "feedback": "请逐位计算。",
            "root": "数位对齐有误",
            "card": {
                "question": "23 + 42 等于几？",
                "answer": "65",
                "why": "个位之和为5，十位之和为6",
            },
        }
    return {"material": "例题：11+12=23。", "text": "怎样用竖式计算两位数加法？"}


if __name__ == "__main__":
    if "--live" in sys.argv and not courses.Models().providers:
        raise SystemExit("请先配置 MASTERY_MODELS 和对应的模型密钥环境变量")
    db = pgserver.get_server(ROOT / (".pg-test-" + uuid4().hex), cleanup_mode="delete")
    try:
        with patch("courses.generate", model):
            uvicorn.run(
                create_app(db.get_uri(), embedded_workers=False),
                host="127.0.0.1",
                port=18121,
            )
    finally:
        db.cleanup()
