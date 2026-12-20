CREATE TABLE vocabulary (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    book text NOT NULL, revision text NOT NULL, source text NOT NULL, rights text NOT NULL,
    chapter int NOT NULL, word text NOT NULL, pos text NOT NULL, sense text NOT NULL,
    variants text[] NOT NULL,
    UNIQUE (book, revision, word, pos, sense)
);
CREATE INDEX vocab_order ON vocabulary(book, chapter, id);

CREATE TABLE english_turn (
    owner text REFERENCES account,
    version bigint NOT NULL,
    at timestamptz NOT NULL,
    command jsonb NOT NULL,
    observation jsonb,
    checkpoint jsonb NOT NULL,
    rule text NOT NULL,
    PRIMARY KEY (owner, version)
);
CREATE INDEX english_replay ON english_turn(owner, (observation->>'concept'), version DESC)
    WHERE observation IS NOT NULL;
