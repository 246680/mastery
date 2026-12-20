CREATE TABLE memory (
 id text PRIMARY KEY DEFAULT gen_random_uuid()::text,
 owner text NOT NULL REFERENCES account,
 topic text NOT NULL, front text NOT NULL, back text NOT NULL,
 source text NOT NULL, quiz text NOT NULL, answers text[] NOT NULL,
 due_at timestamptz NOT NULL, mode text NOT NULL DEFAULT 'app',
 level int NOT NULL DEFAULT 0, misses int NOT NULL DEFAULT 0,
 phase text NOT NULL DEFAULT 'recall', version int NOT NULL DEFAULT 1,
 result text NOT NULL DEFAULT '', UNIQUE(owner, topic)
);
CREATE INDEX memory_due ON memory(owner,mode,due_at);
CREATE TABLE memory_event (
 card_id text REFERENCES memory, version int, at timestamptz NOT NULL,
 action text NOT NULL, detail jsonb NOT NULL, rule text NOT NULL DEFAULT 'stairs-1',
 PRIMARY KEY(card_id,version)
);
CREATE TABLE memory_evidence (
 card_id text REFERENCES memory, origin text NOT NULL, answer text NOT NULL,
 PRIMARY KEY(card_id,origin)
);
INSERT INTO memory(id,owner,topic,front,back,source,quiz,answers,due_at)
SELECT c.id,c.owner,c.item_id,i.prompt,
CASE WHEN c.item_id='q1-v1' THEN '影响。' ELSE 'affect。' END || i.explanation,
'固定题 '||c.item_id,
CASE WHEN c.item_id='q1-v1' THEN 'Rain affects traffic. affects 在这里表示什么？' ELSE 'Costs can ___ demand. 填表示影响的动词。' END,
CASE WHEN c.item_id='q1-v1' THEN ARRAY['影响','影响到'] ELSE ARRAY['affect'] END, r.due_at
FROM card c JOIN item_version i ON i.id=c.item_id JOIN review_state r ON r.card_id=c.id;
INSERT INTO memory_evidence SELECT e.card_id,e.attempt_id,a.feedback->>'submitted_text'
FROM evidence e JOIN attempt a ON a.id=e.attempt_id;
