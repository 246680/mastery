CREATE TABLE course_photo (
    seq bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    id text NOT NULL UNIQUE,
    goal_id text NOT NULL REFERENCES course ON DELETE CASCADE,
    version int NOT NULL,
    source text NOT NULL CHECK (source IN ('chat', 'lesson')),
    created timestamptz NOT NULL,
    jpeg bytea NOT NULL
);
CREATE INDEX course_photo_order ON course_photo(goal_id, seq);
