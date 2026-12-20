CREATE TABLE pilot_member(
 owner text PRIMARY KEY REFERENCES account,
 joined timestamptz NOT NULL,
 withdrawn timestamptz,
 feedback text,
 protocol text NOT NULL DEFAULT 'week-1'
);
CREATE TABLE week_task(
 id text PRIMARY KEY DEFAULT gen_random_uuid()::text,
 owner text NOT NULL REFERENCES pilot_member,
 concept text NOT NULL, skill text NOT NULL CHECK(skill IN ('recognize','spell','apply')),
 origin text NOT NULL, wrong_at timestamptz NOT NULL,
 card text REFERENCES memory, first_due timestamptz,
 baseline_hints integer NOT NULL,
 UNIQUE(owner,concept,skill)
);
CREATE TABLE week_item(
 task text REFERENCES week_task ON DELETE CASCADE,
 kind text CHECK(kind IN ('transfer','original')),
 question jsonb NOT NULL,
 hinted_at timestamptz,
 submitted_at timestamptz,
 correct boolean,
 PRIMARY KEY(task,kind),
 CHECK ((submitted_at IS NULL)=(correct IS NULL))
);
