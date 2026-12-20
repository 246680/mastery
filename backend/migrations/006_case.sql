CREATE TABLE case_turn (
    owner text REFERENCES account,
    case_id text NOT NULL,
    version bigint NOT NULL,
    at timestamptz NOT NULL,
    rule text NOT NULL,
    event jsonb NOT NULL,
    PRIMARY KEY (owner, case_id, version)
);
