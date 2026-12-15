CREATE TABLE IF NOT EXISTS families (
  id TEXT PRIMARY KEY,
  owner TEXT NOT NULL REFERENCES auth_users(id) ON DELETE CASCADE,
  name TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS families_owner ON families(owner);
CREATE TABLE IF NOT EXISTS family_members (
  family TEXT NOT NULL REFERENCES families(id) ON DELETE CASCADE,
  uid TEXT NOT NULL REFERENCES auth_users(id) ON DELETE CASCADE,
  rights INTEGER NOT NULL DEFAULT 1 CHECK (rights BETWEEN 0 AND 7),
  PRIMARY KEY(family,uid)
);
CREATE INDEX IF NOT EXISTS family_user ON family_members(uid);
CREATE TABLE IF NOT EXISTS family_grants (
  family TEXT NOT NULL,
  uid TEXT NOT NULL,
  epoch TEXT NOT NULL DEFAULT (lower(hex(randomblob(16)))),
  PRIMARY KEY (family,uid),
  FOREIGN KEY(family,uid) REFERENCES family_members(family,uid) ON DELETE CASCADE
);
INSERT OR IGNORE INTO family_grants(family,uid) SELECT family,uid FROM family_members;
CREATE TRIGGER IF NOT EXISTS family_grant_epoch AFTER INSERT ON family_members
BEGIN
  INSERT INTO family_grants(family,uid) VALUES(NEW.family,NEW.uid);
END;
CREATE TABLE IF NOT EXISTS family_invites (
  hash TEXT PRIMARY KEY,
  family TEXT NOT NULL,
  issuer TEXT NOT NULL,
  expires INTEGER NOT NULL,
  FOREIGN KEY(family,issuer) REFERENCES family_members(family,uid) ON DELETE CASCADE
);
CREATE INDEX IF NOT EXISTS family_invite_issuer ON family_invites(family,issuer);
CREATE TABLE IF NOT EXISTS family_posts (
  seq INTEGER PRIMARY KEY AUTOINCREMENT,
  family TEXT NOT NULL,
  sender TEXT NOT NULL,
  recipient TEXT NOT NULL,
  kind TEXT NOT NULL,
  body TEXT NOT NULL,
  created INTEGER NOT NULL DEFAULT (unixepoch()),
  FOREIGN KEY(family,sender) REFERENCES family_members(family,uid) ON DELETE CASCADE,
  FOREIGN KEY(family,recipient) REFERENCES family_members(family,uid) ON DELETE CASCADE
);
CREATE INDEX IF NOT EXISTS family_inbox ON family_posts(recipient,seq);
CREATE INDEX IF NOT EXISTS family_sender ON family_posts(family,sender,recipient,kind,seq);
CREATE INDEX IF NOT EXISTS family_recipient ON family_posts(family,recipient);
CREATE UNIQUE INDEX IF NOT EXISTS family_snapshot ON family_posts(family,sender,recipient) WHERE kind='share';
CREATE TRIGGER IF NOT EXISTS family_consume_invitation AFTER DELETE ON family_invites
BEGIN
  DELETE FROM auth_invites WHERE hash=OLD.hash;
END;
CREATE TRIGGER IF NOT EXISTS family_register AFTER INSERT ON auth_users
WHEN EXISTS (SELECT 1 FROM family_invites WHERE hash=NEW.invite_hash)
BEGIN
  INSERT INTO family_members(family,uid)
    SELECT i.family,NEW.id FROM family_invites i
    JOIN family_members m ON m.family=i.family AND m.uid=i.issuer
    WHERE i.hash=NEW.invite_hash AND i.expires>unixepoch() AND (m.rights & 4)!=0
    AND (SELECT count(*) FROM family_members WHERE family=i.family)<20;
  DELETE FROM family_invites WHERE hash=NEW.invite_hash;
END;
