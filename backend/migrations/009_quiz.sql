CREATE TABLE quiz_job (
 id text PRIMARY KEY DEFAULT gen_random_uuid()::text,
 owner text NOT NULL REFERENCES account, source_id text NOT NULL, version int NOT NULL, position int NOT NULL,
 skill text NOT NULL,difficulty text NOT NULL, created timestamptz NOT NULL DEFAULT now(),
 state text NOT NULL DEFAULT 'queued', tries int NOT NULL DEFAULT 0, lease timestamptz,
 provider text NOT NULL, model text NOT NULL, elapsed_ms int NOT NULL DEFAULT 0,
 tokens int NOT NULL DEFAULT 0, cost_usd numeric, error text NOT NULL DEFAULT '',
 FOREIGN KEY(source_id,version,position) REFERENCES passage ON DELETE CASCADE
);
CREATE UNIQUE INDEX quiz_pending ON quiz_job(owner,source_id,version,position,skill,difficulty)
 WHERE state IN ('queued','running','review','published');
CREATE TABLE quiz_draft (
 id text PRIMARY KEY DEFAULT gen_random_uuid()::text, job text NOT NULL REFERENCES quiz_job ON DELETE CASCADE,
 prompt text NOT NULL, choices jsonb NOT NULL, answer int NOT NULL CHECK(answer BETWEEN 0 AND 3),
 evidence text NOT NULL, reason text NOT NULL, status text NOT NULL DEFAULT 'pending',
 reviewer text, decision text, reviewed_at timestamptz, item text UNIQUE REFERENCES item_version
);
CREATE TABLE quiz_attempt (
 draft text PRIMARY KEY REFERENCES quiz_draft ON DELETE CASCADE,
 picked int NOT NULL, correct boolean NOT NULL, diagnosis text NOT NULL,
 at timestamptz NOT NULL DEFAULT now(), memory_id text REFERENCES memory
);
CREATE TABLE quiz_review (
 draft text REFERENCES quiz_draft ON DELETE CASCADE,
 action text NOT NULL, reviewer text NOT NULL, reason text NOT NULL,
 at timestamptz NOT NULL DEFAULT now(), PRIMARY KEY(draft,action)
);
CREATE FUNCTION retire_quiz() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
 UPDATE memory SET mode='retired',version=version+1,front='',back='',source='',quiz='',answers='{}' WHERE topic='quiz:'||OLD.id;
 DELETE FROM memory_evidence WHERE card_id IN (SELECT id FROM memory WHERE topic='quiz:'||OLD.id);
 IF OLD.item IS NOT NULL THEN
   UPDATE item_version SET active=false, prompt='[retired]', explanation='', options='[{},{},{},{}]',answer='' WHERE id=OLD.item;
 END IF;
 RETURN OLD;
END $$;
CREATE TRIGGER remove_private_quiz BEFORE DELETE ON quiz_draft FOR EACH ROW EXECUTE FUNCTION retire_quiz();
