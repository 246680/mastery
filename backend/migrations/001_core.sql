CREATE TABLE account (
    id text PRIMARY KEY,
    username text UNIQUE NOT NULL,
    salt bytea NOT NULL,
    password_hash bytea NOT NULL,
    event_seq bigint NOT NULL DEFAULT 0
);
CREATE TABLE login_token (
    digest bytea PRIMARY KEY,
    owner text NOT NULL REFERENCES account,
    expires_at timestamptz NOT NULL
);
CREATE TABLE receipt (
    owner text REFERENCES account,
    key text,
    fingerprint bytea NOT NULL,
    status int NOT NULL,
    body jsonb NOT NULL,
    PRIMARY KEY (owner, key)
);
CREATE TABLE goal (
    id text PRIMARY KEY,
    owner text NOT NULL REFERENCES account,
    title text NOT NULL,
    daily_minutes int NOT NULL CHECK (daily_minutes BETWEEN 1 AND 1440)
);
CREATE TABLE item_version (
    id text PRIMARY KEY,
    concept text NOT NULL,
    skill text NOT NULL,
    prompt text NOT NULL,
    options jsonb NOT NULL CHECK (jsonb_array_length(options) = 4),
    answer text NOT NULL,
    explanation text NOT NULL,
    hints text[] NOT NULL,
    active boolean NOT NULL DEFAULT true
);
CREATE TABLE study_session (
    id text PRIMARY KEY,
    goal_id text NOT NULL REFERENCES goal,
    version int NOT NULL DEFAULT 1,
    last_attempt_id text,
    card_id text,
    card_version int
);
CREATE TABLE round (
    token text PRIMARY KEY,
    session_id text NOT NULL REFERENCES study_session,
    item_id text NOT NULL REFERENCES item_version,
    hint_level int NOT NULL DEFAULT 0 CHECK (hint_level BETWEEN 0 AND 2),
    closed boolean NOT NULL DEFAULT false
);
CREATE UNIQUE INDEX one_pending ON round(session_id) WHERE NOT closed;
CREATE TABLE attempt (
    id text PRIMARY KEY,
    token text UNIQUE NOT NULL REFERENCES round,
    owner text NOT NULL REFERENCES account,
    at timestamptz NOT NULL,
    rule_version text NOT NULL,
    feedback jsonb NOT NULL
);
ALTER TABLE study_session ADD FOREIGN KEY (last_attempt_id) REFERENCES attempt;
CREATE TABLE learning_event (
    owner text REFERENCES account,
    seq bigint,
    event_id text UNIQUE NOT NULL,
    kind text NOT NULL,
    at timestamptz NOT NULL,
    token text NOT NULL REFERENCES round,
    attempt_id text UNIQUE REFERENCES attempt,
    payload jsonb NOT NULL,
    PRIMARY KEY (owner, seq)
);
CREATE TABLE skill_state (
    owner text REFERENCES account,
    concept text,
    skill text,
    samples int NOT NULL,
    independent_correct int NOT NULL,
    last_seq bigint NOT NULL,
    PRIMARY KEY (owner, concept, skill)
);
CREATE TABLE card (
    id text PRIMARY KEY,
    owner text NOT NULL REFERENCES account,
    goal_id text NOT NULL REFERENCES goal,
    item_id text NOT NULL REFERENCES item_version,
    source_attempt_id text NOT NULL REFERENCES attempt DEFERRABLE INITIALLY DEFERRED,
    UNIQUE (owner, item_id)
);
CREATE TABLE evidence (
    card_id text REFERENCES card,
    attempt_id text REFERENCES attempt,
    PRIMARY KEY (card_id, attempt_id)
);
CREATE TABLE review_state (
    card_id text PRIMARY KEY REFERENCES card,
    owner text NOT NULL REFERENCES account,
    due_at timestamptz NOT NULL,
    owner_mode text NOT NULL DEFAULT 'app',
    version int NOT NULL DEFAULT 1
);
ALTER TABLE study_session ADD FOREIGN KEY (card_id) REFERENCES card;
CREATE INDEX due_queue ON review_state(owner, owner_mode, due_at, card_id);
