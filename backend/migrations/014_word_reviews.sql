CREATE TABLE word_review (
    goal_id text REFERENCES goal ON DELETE CASCADE,
    word text NOT NULL,
    meaning text NOT NULL,
    origin text NOT NULL,
    topic text NOT NULL,
    first_seen timestamptz NOT NULL,
    due_at timestamptz NOT NULL,
    level integer NOT NULL CHECK(level BETWEEN 0 AND 6),
    version integer NOT NULL CHECK(version > 0),
    PRIMARY KEY(goal_id, word)
);
CREATE INDEX vocabulary_word ON vocabulary(word, book);
