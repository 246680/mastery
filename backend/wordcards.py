"""Task vocabulary and retrieval practice, independent of mistake cards."""

import re
from datetime import timedelta, timezone
from typing import Literal

from pydantic import BaseModel, ConfigDict, Field

ZONE = timezone(timedelta(hours=8))
LIMIT = 5
INTERVALS = [timedelta(minutes=10), *(timedelta(days=d) for d in (1, 3, 7, 14, 30, 60))]
ENGLISH = re.compile(
    r"英语|英文|英译|译英|英汉|英美|口语|雅思|托福|四级|六级|四六级|考研英|背单词|英语词汇|新概念英|\b(?:english|ielts|toefl|cet[- ]?[46])\b",
    re.IGNORECASE,
)
TOPICS = [
    (
        "改期|通知|邮件|信函|邀请|email|reschedule",
        "notice delay confirm schedule meeting cancel reply attend request apologize",
    ),
    (
        "机场|航班|登机|flight|airport",
        "flight gate passport luggage departure board seat ticket arrive delay",
    ),
    (
        "酒店|住宿|hotel",
        "reservation room guest reception key breakfast book stay service",
    ),
    (
        "餐厅|点餐|餐馆|restaurant",
        "menu order dish bill waiter recommend meal drink pay",
    ),
    (
        "旅行|旅游|出国|travel",
        "passport ticket journey hotel airport station direction map abroad",
    ),
    (
        "面试|求职|interview",
        "experience skill position strength team challenge project interview company",
    ),
    (
        "商务|会议|汇报|business",
        "agenda meeting report client budget deadline proposal progress decision",
    ),
    (
        "阅读|读懂|reading",
        "passage author evidence paragraph detail context meaning purpose",
    ),
    ("听力|听懂|listening", "speaker topic conversation question listen detail repeat"),
    (
        "写作|作文|writing",
        "opinion reason example conclusion argument evidence however",
    ),
    (
        "介绍|自我|introduce",
        "introduce name activity hobby interest study family welcome",
    ),
    ("校园|课堂|学校|school", "campus class library lesson student subject exam"),
]
# Original starter glosses also work without the optional local dictionary.
BASIC = dict(
    pair.split(":")
    for pair in [
        "notice:通知",
        "delay:推迟",
        "confirm:确认",
        "schedule:日程",
        "meeting:会议",
        "cancel:取消",
        "reply:回复",
        "attend:参加",
        "request:请求",
        "apologize:道歉",
        "flight:航班",
        "gate:登机口",
        "passport:护照",
        "luggage:行李",
        "departure:出发",
        "board:登机",
        "seat:座位",
        "ticket:票",
        "arrive:到达",
        "airport:机场",
        "reservation:预订",
        "room:房间",
        "guest:客人",
        "reception:接待处",
        "key:钥匙",
        "breakfast:早餐",
        "book:预订",
        "stay:停留",
        "service:服务",
        "menu:菜单",
        "order:点餐",
        "dish:菜品",
        "bill:账单",
        "waiter:服务员",
        "recommend:推荐",
        "meal:餐食",
        "drink:饮料",
        "pay:支付",
        "journey:旅程",
        "hotel:酒店",
        "station:车站",
        "direction:方向",
        "map:地图",
        "abroad:在国外",
        "experience:经验",
        "skill:技能",
        "position:职位",
        "strength:优势",
        "team:团队",
        "challenge:挑战",
        "project:项目",
        "interview:面试",
        "company:公司",
        "agenda:议程",
        "report:报告",
        "client:客户",
        "budget:预算",
        "deadline:截止日期",
        "proposal:提案",
        "progress:进展",
        "decision:决定",
        "passage:文章",
        "author:作者",
        "evidence:证据",
        "paragraph:段落",
        "detail:细节",
        "context:语境",
        "meaning:含义",
        "purpose:目的",
        "speaker:说话者",
        "topic:话题",
        "conversation:交谈",
        "question:问题",
        "listen:听",
        "repeat:重复",
        "opinion:观点",
        "reason:理由",
        "example:例子",
        "conclusion:结论",
        "argument:论点",
        "however:然而",
        "introduce:介绍",
        "name:名字",
        "activity:活动",
        "hobby:爱好",
        "interest:兴趣",
        "study:学习",
        "family:家庭",
        "welcome:欢迎",
        "campus:校园",
        "class:班级",
        "library:图书馆",
        "lesson:课程",
        "student:学生",
        "subject:学科",
        "exam:考试",
        "hello:你好",
        "please:请",
        "thanks:谢谢",
        "practice:练习",
        "speak:说",
        "answer:回答",
        "learn:学习",
        "understand:理解",
        "explain:解释",
    ]
)


class Review(BaseModel):
    model_config = ConfigDict(strict=True, extra="forbid")
    goal_id: str = Field(min_length=1, max_length=64)
    word: str = Field(min_length=1, max_length=60)
    version: int = Field(ge=0)
    rating: Literal["again", "good"]


def candidates(state, starter):
    profile = state.get("profile", {})
    goal = " ".join(profile.get(k, "") for k in ("goal", "request", "brief"))
    groups = state.get("word_groups", [])
    modules = state.get("modules", [])
    i = state.get("index", 0)
    if not starter and not ENGLISH.search(goal):
        return None
    if modules and i >= len(modules):
        return "回顾已学单词", [], None
    module = modules[i] if modules else {}
    title = module.get("title") or profile.get("goal") or "英文改期通知"
    task = " ".join(module.get(k, "") for k in ("title", "task", "purpose"))
    topic = (task + " " + goal).lower().strip() or title
    choices = []
    if i < len(groups):
        choices.extend(groups[i])
    for context in (task.lower(), topic):
        for pattern, words in TOPICS:
            if re.search(pattern, context):
                choices.extend(words.split())
    for context in (task.lower(), topic):
        choices.extend(
            w
            for w in re.findall(r"[a-z]{3,30}", context)
            if w
            not in {
                "the",
                "and",
                "for",
                "with",
                "that",
                "english",
                "from",
                "this",
                "your",
                "you",
                "are",
                "how",
                "can",
                "cet",
                "ielts",
                "toefl",
            }
        )
    book = (
        "CET6"
        if re.search("六级|cet[- ]?6", topic)
        else "CET4"
        if re.search("四级|cet[- ]?4", topic)
        else None
    )
    if not book and not any(w in BASIC for w in choices):
        choices.extend(
            [
                "hello",
                "please",
                "thanks",
                "repeat",
                "speak",
                "question",
                "answer",
                "understand",
                "practice",
                "learn",
                "explain",
            ]
        )
    return title, list(dict.fromkeys(choices))[:70], book


def decks(db, owner, now, states, starter):
    goals = {
        s["id"]: s for s in states if s.get("confirmed") and s.get("folder") == "open"
    }
    if starter:
        goals.setdefault(starter, {})
    known = {}
    for row in db.execute(
        """SELECT r.* FROM word_review r JOIN goal g ON g.id=r.goal_id
        WHERE g.owner=%s ORDER BY due_at,word""",
        (owner,),
    ):
        known.setdefault(row["goal_id"], {})[row["word"]] = row
    today = now.astimezone(ZONE).date()
    result = {}
    for gid, state in goals.items():
        history = known.get(gid, {})
        plan = candidates(state, gid == starter)
        if not plan:
            continue
        title, words, book = plan or ("已学单词", [], None)
        due = [r for r in history.values() if r["due_at"] <= now]
        pending = next(
            (r["due_at"] for r in history.values() if r["due_at"] > now), None
        )
        quota = LIMIT - sum(
            r["first_seen"].astimezone(ZONE).date() == today for r in history.values()
        )
        fresh = []
        if quota > 0 and (words or book):
            if book:
                words.extend(
                    r["word"]
                    for r in db.execute(
                        """SELECT DISTINCT v.word FROM vocabulary v
                    WHERE book=%s AND length(v.word)<=60 AND NOT EXISTS
                    (SELECT 1 FROM word_review r WHERE r.goal_id=%s AND r.word=v.word)
                    ORDER BY v.word LIMIT 12""",
                        (book, gid),
                    )
                )
            glossary = {}
            for row in db.execute(
                """SELECT DISTINCT ON(word) word,book,sense FROM vocabulary
                    WHERE word=ANY(%s) ORDER BY word, (book=%s) DESC, id""",
                (words, book or "CET4"),
            ):
                glossary[row["word"]] = (row["sense"], row["book"])
            for word in dict.fromkeys(words):
                if word in history or (word not in glossary and word not in BASIC):
                    continue
                meaning, origin = glossary.get(word, (BASIC.get(word), "场景词"))
                if word in BASIC:
                    meaning, origin = BASIC[word], "场景词"
                fresh.append(
                    {
                        "word": word,
                        "meaning": meaning,
                        "origin": origin,
                        "topic": title,
                        "version": 0,
                    }
                )
                if len(fresh) >= quota:
                    break
        head = next(iter(due or fresh), None)
        result[gid] = {
            "vocabulary": [
                {"word": r["word"], "meaning": r["meaning"]} for r in history.values()
            ]
            + fresh,
            "topic": title,
            "due": len(due),
            "fresh": len(fresh),
            "learned": len(history),
            "next_at": pending.isoformat() if pending else None,
            "card": {
                k: head[k] for k in ("word", "meaning", "origin", "topic", "version")
            }
            if head
            else None,
        }
    return result


def review(db, owner, cmd, now, states, starter):
    card = decks(db, owner, now, states, starter).get(cmd.goal_id, {}).get("card")
    if not card or (cmd.word, cmd.version) != (card["word"], card["version"]):
        raise LookupError
    row = db.execute(
        "SELECT level FROM word_review WHERE goal_id=%s AND word=%s",
        (cmd.goal_id, cmd.word),
    ).fetchone()
    level = min(6, (row["level"] if row else 0) + 1) if cmd.rating == "good" else 0
    due = now + INTERVALS[level]
    db.execute(
        """INSERT INTO word_review(goal_id,word,meaning,origin,topic,first_seen,due_at,level,version)
        VALUES(%s,%s,%s,%s,%s,%s,%s,%s,1)
        ON CONFLICT(goal_id,word) DO UPDATE SET due_at=excluded.due_at,
        level=excluded.level,version=word_review.version+1""",
        (
            cmd.goal_id,
            cmd.word,
            card["meaning"],
            card["origin"],
            card["topic"],
            now,
            due,
            level,
        ),
    )
    db.execute(
        "INSERT INTO word_activity(goal_id,word,version,at,rating) VALUES (%s,%s,%s,%s,%s)",
        (cmd.goal_id, cmd.word, cmd.version + 1, now, cmd.rating),
    )
    return {"due_at": due.isoformat(), "version": cmd.version + 1}
