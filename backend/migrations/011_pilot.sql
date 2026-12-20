-- Keep v10 readers compatible. Support versioned file reconciliation and due lookups.
CREATE INDEX source_digest_lookup ON source(digest);
