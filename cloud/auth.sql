CREATE TABLE IF NOT EXISTS auth_config(name TEXT PRIMARY KEY, value INTEGER NOT NULL);
INSERT OR IGNORE INTO auth_config VALUES('register', 1);
INSERT OR IGNORE INTO auth_config VALUES('email_verify', 1);
INSERT OR IGNORE INTO auth_config VALUES('invite_required', 0);
CREATE TABLE IF NOT EXISTS auth_email_codes(
  email TEXT PRIMARY KEY,
  code_hash TEXT NOT NULL,
  expires INTEGER NOT NULL,
  sent_at INTEGER NOT NULL,
  attempts INTEGER NOT NULL DEFAULT 0
);
CREATE INDEX IF NOT EXISTS auth_email_codes_expiry ON auth_email_codes(expires);
CREATE TABLE IF NOT EXISTS auth_invites(
  hash TEXT PRIMARY KEY,
  admin INTEGER NOT NULL DEFAULT 0,
  remaining INTEGER NOT NULL,
  expires INTEGER NOT NULL
);
CREATE TABLE IF NOT EXISTS auth_users(
  id TEXT PRIMARY KEY,
  username TEXT UNIQUE NOT NULL,
  admin INTEGER NOT NULL,
  public_key TEXT NOT NULL,
  verifier TEXT NOT NULL,
  wrapped TEXT NOT NULL,
  recovery_hash TEXT NOT NULL,
  recovery_box TEXT NOT NULL,
  invite_hash TEXT NOT NULL
);
CREATE TRIGGER IF NOT EXISTS auth_use_invite AFTER INSERT ON auth_users
BEGIN
  UPDATE auth_invites SET remaining=remaining-1 WHERE hash=NEW.invite_hash;
END;
CREATE TABLE IF NOT EXISTS auth_sessions(
  hash TEXT PRIMARY KEY,
  id TEXT UNIQUE NOT NULL,
  user_id TEXT NOT NULL REFERENCES auth_users(id) ON DELETE CASCADE,
  device TEXT NOT NULL,
  device_id TEXT,
  ip_hash TEXT,
  approver_id TEXT,
  created INTEGER NOT NULL DEFAULT (unixepoch()),
  expires INTEGER NOT NULL,
  grant_box TEXT
);
CREATE INDEX IF NOT EXISTS auth_devices ON auth_sessions(user_id);
CREATE INDEX IF NOT EXISTS auth_sessions_dedup ON auth_sessions(user_id, device_id, ip_hash);
CREATE TRIGGER IF NOT EXISTS auth_reset AFTER UPDATE OF verifier ON auth_users
BEGIN
  DELETE FROM auth_sessions WHERE user_id=NEW.id;
END;
CREATE TABLE IF NOT EXISTS auth_attempts(
  source TEXT PRIMARY KEY,
  count INTEGER NOT NULL,
  expires INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS auth_attempt_expiry ON auth_attempts(expires);
