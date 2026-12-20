CREATE TABLE map_revision (
 owner text NOT NULL, source_id text NOT NULL, version int NOT NULL,
 kind text NOT NULL CHECK (kind IN ('auto','recall')),
 revision int NOT NULL, previous int NOT NULL, nodes jsonb NOT NULL,
 PRIMARY KEY(owner,source_id,version,kind,revision),
 FOREIGN KEY(owner,source_id,version) REFERENCES source(owner,id,version) ON DELETE CASCADE
);
