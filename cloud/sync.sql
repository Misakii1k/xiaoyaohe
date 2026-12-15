CREATE TABLE IF NOT EXISTS sync_records(
  rev INTEGER PRIMARY KEY AUTOINCREMENT,
  owner TEXT NOT NULL REFERENCES auth_users(id) ON DELETE CASCADE,
  id TEXT NOT NULL,
  backup INTEGER NOT NULL,
  size INTEGER NOT NULL,
  time INTEGER NOT NULL,
  stamp TEXT UNIQUE NOT NULL
);
CREATE INDEX IF NOT EXISTS sync_changes ON sync_records(owner,backup,rev);
CREATE INDEX IF NOT EXISTS sync_lookup ON sync_records(owner,id);
CREATE INDEX IF NOT EXISTS sync_expiry ON sync_records(backup,time);
CREATE TABLE IF NOT EXISTS sync_chunks(
  stamp TEXT NOT NULL REFERENCES sync_records(stamp) ON DELETE CASCADE,
  part INTEGER NOT NULL,
  data TEXT NOT NULL,
  PRIMARY KEY(stamp,part)
);
CREATE TABLE IF NOT EXISTS sync_limits(
  owner TEXT PRIMARY KEY REFERENCES auth_users(id) ON DELETE CASCADE,
  capacity INTEGER NOT NULL CHECK(capacity BETWEEN 1 AND 350000000)
);
CREATE TRIGGER IF NOT EXISTS sync_replace AFTER INSERT ON sync_records
BEGIN
  DELETE FROM sync_records WHERE owner=NEW.owner AND id=NEW.id AND rev<>NEW.rev;
  SELECT CASE WHEN (SELECT SUM(size) FROM sync_records WHERE owner=NEW.owner)>
      COALESCE((SELECT capacity FROM sync_limits WHERE owner=NEW.owner),50000000)
    OR (SELECT SUM(size) FROM sync_records)>350000000
    THEN RAISE(ABORT,'sync_full') END;
END;
