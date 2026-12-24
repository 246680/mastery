-- Keep the built-in English practice session separate from old custom plans.
DO $$
DECLARE r record;
BEGIN
 FOR r IN SELECT c.goal_id,gen_random_uuid()::text AS new_id FROM course c
          WHERE EXISTS (SELECT FROM study_session s WHERE s.goal_id=c.goal_id)
 LOOP
   INSERT INTO goal SELECT r.new_id,owner,title,daily_minutes FROM goal WHERE id=r.goal_id;
   INSERT INTO course SELECT r.new_id,state,changed FROM course WHERE goal_id=r.goal_id;
   UPDATE course_turn SET goal_id=r.new_id WHERE goal_id=r.goal_id;
   UPDATE course_card SET goal_id=r.new_id WHERE goal_id=r.goal_id;
   UPDATE source SET goal_id=r.new_id WHERE goal_id=r.goal_id;
   DELETE FROM course WHERE goal_id=r.goal_id;
   UPDATE goal SET title='用英语写改期通知' WHERE id=r.goal_id;
 END LOOP;
END $$;

-- A goal is the FK namespace for uploads and conversation. Only a confirmed
-- conversation has a task. Its first counted event is the confirmation itself.
CREATE TABLE course_task (
 goal_id text PRIMARY KEY REFERENCES course ON DELETE CASCADE,
 confirm_version int NOT NULL
);
INSERT INTO course_task SELECT goal_id,min(version) FROM course_turn
 WHERE action='confirm' GROUP BY goal_id;
ALTER TABLE course ADD COLUMN folder text NOT NULL DEFAULT 'open'
 CHECK (folder IN ('open','archived','trash','merged')),
 ADD COLUMN merged_into text REFERENCES course;
CREATE INDEX course_group ON course(merged_into);

CREATE TABLE login_limit (
 bucket text PRIMARY KEY, failures int NOT NULL, updated timestamptz NOT NULL, until_at timestamptz NOT NULL
);
CREATE INDEX login_expiry ON login_limit(updated);

-- Legacy tools without a course remain available. For courses, no event
-- from the planning phase should reappear later when the map is confirmed.
CREATE VIEW study_start AS
SELECT g.id, coalesce(t.at,'-infinity'::timestamptz) AS started
FROM goal g LEFT JOIN course c ON c.goal_id=g.id
LEFT JOIN course_task a ON a.goal_id=c.goal_id
LEFT JOIN course_turn t ON t.goal_id=a.goal_id AND t.version=a.confirm_version
WHERE c.goal_id IS NULL OR a.goal_id IS NOT NULL;

CREATE OR REPLACE VIEW learner_activity AS
SELECT g.owner,t.at,'course:'||g.id||':'||t.version AS event_key,
    CASE t.action WHEN 'start' THEN '制定目标' WHEN 'confirm' THEN '开始学习'
        WHEN 'answer' THEN '课程作答' WHEN 'ask' THEN '学习提问'
        WHEN 'plan' THEN '学习规划' WHEN 'revisit' THEN '模块重学'
        WHEN 'notes' THEN '错题整理' WHEN 'summary' THEN '学习总结'
        WHEN 'hint' THEN '请求提示' ELSE '调整计划' END AS label,
    g.title AS title
FROM course_turn t JOIN goal g ON g.id=t.goal_id JOIN course_task a ON a.goal_id=t.goal_id WHERE t.version>=a.confirm_version
UNION ALL
SELECT g.owner,w.at,'word:'||g.id||':'||w.word||':'||w.version,
    CASE WHEN w.version=1 THEN '学习新词' ELSE '单词复习' END,
    w.word||CASE w.rating WHEN 'again' THEN ' · 忘了' WHEN 'good' THEN ' · 记住了' ELSE '' END
FROM word_activity w JOIN goal g ON g.id=w.goal_id
JOIN study_start started ON started.id=g.id AND w.at>=started.started
UNION ALL
SELECT m.owner,e.at,'memory:'||m.id||':'||e.version,'错题复习',m.front
FROM memory_event e JOIN memory m ON m.id=e.card_id
LEFT JOIN quiz_attempt qa ON qa.memory_id=m.id
LEFT JOIN quiz_draft qd ON qd.id=qa.draft
LEFT JOIN quiz_job qj ON qj.id=qd.job
LEFT JOIN source src ON src.id=qj.source_id
LEFT JOIN study_start started ON started.id=src.goal_id
WHERE (src.id IS NULL OR e.at>=started.started) AND e.action IN ('known','hint','forgot','answer','learn') AND m.mode<>'retired'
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
JOIN source src ON src.id=j.source_id JOIN study_start started ON started.id=src.goal_id AND q.at>=started.started
UNION ALL
SELECT t.owner,i.submitted_at,'week:'||i.task||':'||i.kind,'七日复测',
    CASE i.kind WHEN 'original' THEN '原题复测' ELSE '同技能迁移' END
FROM week_item i JOIN week_task t ON t.id=i.task WHERE i.submitted_at IS NOT NULL;

-- Reference the actual first row, including older indexed workbooks.
CREATE VIEW table_header AS
 SELECT DISTINCT ON (p.source_id,p.version,p.page) p.source_id,p.version,p.page,p.paragraph
 FROM passage p JOIN source s ON s.id=p.source_id AND s.version=p.version
 WHERE lower(s.name) ~ '\.(xlsx|csv)$'
 ORDER BY p.source_id,p.version,p.page,p.position;
