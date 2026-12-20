-- One advisory thread per account during the English pilot.
CREATE TABLE advisor_checkpoint (
    owner text REFERENCES account,
    version bigint CHECK (version > 0),
    request_key text NOT NULL,
    command jsonb NOT NULL,
    state jsonb NOT NULL,
    events jsonb NOT NULL,
    saved_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY(owner, version),
    UNIQUE(owner, request_key)
);
