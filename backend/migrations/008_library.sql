CREATE EXTENSION IF NOT EXISTS vector;
CREATE TABLE source (
 id text PRIMARY KEY DEFAULT gen_random_uuid()::text,
 owner text NOT NULL REFERENCES account, goal_id text NOT NULL REFERENCES goal,
 name text NOT NULL, digest text NOT NULL, content bytea NOT NULL,
 version int NOT NULL DEFAULT 1, UNIQUE(owner,goal_id,digest), UNIQUE(owner,id,version)
);
CREATE TABLE source_job (
 owner text NOT NULL, source_id text PRIMARY KEY, version int NOT NULL,
 state text NOT NULL DEFAULT 'queued', error text NOT NULL DEFAULT '',
 lease_until timestamptz, attempt int NOT NULL DEFAULT 0,
 FOREIGN KEY(owner,source_id,version) REFERENCES source(owner,id,version) ON DELETE CASCADE
);
CREATE TABLE passage (
 owner text NOT NULL, source_id text NOT NULL, version int NOT NULL,
 position int NOT NULL, chapter text NOT NULL, page int, paragraph int NOT NULL,
 body text NOT NULL, encoder text NOT NULL, embedding vector(384) NOT NULL,
 PRIMARY KEY(source_id,version,position),
 FOREIGN KEY(owner,source_id,version) REFERENCES source(owner,id,version) ON DELETE CASCADE
);
CREATE INDEX private_passages ON passage(owner,source_id,version);
CREATE TABLE item_basis (
 item_id text REFERENCES item_version, source_id text, version int, position int,
 PRIMARY KEY(item_id,source_id,version,position),
 FOREIGN KEY(source_id,version,position) REFERENCES passage ON DELETE CASCADE
);
CREATE FUNCTION pause_ungrounded() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
 UPDATE item_version SET active=false WHERE id=OLD.item_id;
 RETURN OLD;
END $$;
CREATE TRIGGER pause_source_item AFTER DELETE ON item_basis
 FOR EACH ROW EXECUTE FUNCTION pause_ungrounded();
