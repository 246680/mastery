CREATE TABLE learner_profile (
    owner text PRIMARY KEY REFERENCES account ON DELETE CASCADE,
    nickname text NOT NULL CHECK (char_length(nickname) BETWEEN 1 AND 24),
    avatar bytea CHECK (octet_length(avatar) <= 98304)
);

CREATE TABLE word_activity (
    goal_id text NOT NULL,
    word text NOT NULL,
    version integer NOT NULL,
    at timestamptz NOT NULL,
    rating text CHECK (rating IN ('again', 'good')),
    PRIMARY KEY (goal_id,word,version),
    FOREIGN KEY (goal_id,word) REFERENCES word_review ON DELETE CASCADE
);
-- Old versions retained only the date of first study, not the original rating.
INSERT INTO word_activity(goal_id,word,version,at)
SELECT goal_id,word,1,first_seen FROM word_review;

CREATE VIEW learner_activity AS
SELECT g.owner,t.at,'course:'||g.id||':'||t.version AS event_key,
    CASE t.action WHEN 'start' THEN '制定目标' WHEN 'confirm' THEN '开始学习'
        WHEN 'answer' THEN '课程作答' WHEN 'ask' THEN '学习提问'
        WHEN 'plan' THEN '学习规划' WHEN 'revisit' THEN '模块重学'
        WHEN 'notes' THEN '错题整理' WHEN 'summary' THEN '学习总结'
        WHEN 'hint' THEN '请求提示' ELSE '调整计划' END AS label,
    g.title AS title
FROM course_turn t JOIN goal g ON g.id=t.goal_id WHERE t.action<>'draft'
UNION ALL
SELECT g.owner,w.at,'word:'||g.id||':'||w.word||':'||w.version,
    CASE WHEN w.version=1 THEN '学习新词' ELSE '单词复习' END,
    w.word||CASE w.rating WHEN 'again' THEN ' · 忘了' WHEN 'good' THEN ' · 记住了' ELSE '' END
FROM word_activity w JOIN goal g ON g.id=w.goal_id
UNION ALL
SELECT m.owner,e.at,'memory:'||m.id||':'||e.version,'错题复习',m.front
FROM memory_event e JOIN memory m ON m.id=e.card_id
WHERE e.action IN ('known','hint','forgot','answer','learn') AND m.mode<>'retired'
UNION ALL
SELECT a.owner,a.at,'answer:'||a.id,CASE WHEN s.card_id IS NULL THEN '练习作答' ELSE '错题复测' END,i.prompt
FROM attempt a JOIN round r ON a.token=r.token JOIN item_version i ON i.id=r.item_id
JOIN study_session s ON s.id=r.session_id WHERE i.active
UNION ALL
SELECT owner,at,'english:'||version,'英语训练',coalesce(observation->>'concept','英语练习')
FROM english_turn WHERE observation IS NOT NULL
UNION ALL
SELECT owner,at,'case:'||case_id||':'||version,'模拟实战','校园活动改期邮件' FROM case_turn
UNION ALL
SELECT j.owner,q.at,'quiz:'||d.id,'材料测验',d.prompt
FROM quiz_attempt q JOIN quiz_draft d ON q.draft=d.id JOIN quiz_job j ON j.id=d.job
UNION ALL
SELECT t.owner,i.submitted_at,'week:'||i.task||':'||i.kind,'七日复测',
    CASE i.kind WHEN 'original' THEN '原题复测' ELSE '同技能迁移' END
FROM week_item i JOIN week_task t ON t.id=i.task WHERE i.submitted_at IS NOT NULL;
