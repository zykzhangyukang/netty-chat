CREATE TABLE IF NOT EXISTS local_account (
  id         INTEGER PRIMARY KEY AUTOINCREMENT,
  username   TEXT NOT NULL UNIQUE,
  pwd_hash   TEXT NOT NULL,
  salt       TEXT NOT NULL,
  created_at INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS chat_user (
  id          INTEGER PRIMARY KEY AUTOINCREMENT,
  external_id TEXT NOT NULL UNIQUE,
  name        TEXT NOT NULL,
  avatar      TEXT,
  created_at  INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS conv (
  id          INTEGER PRIMARY KEY AUTOINCREMENT,
  type        INTEGER NOT NULL,
  name        TEXT,
  single_key  TEXT UNIQUE,
  owner_id    INTEGER,
  notice      TEXT,
  notice_at   INTEGER,
  max_seq     INTEGER NOT NULL DEFAULT 0,
  last_msg_at INTEGER NOT NULL DEFAULT 0,
  created_at  INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS conv_member (
  conv_id       INTEGER NOT NULL,
  user_id       INTEGER NOT NULL,
  role          INTEGER NOT NULL DEFAULT 0,
  last_read_seq INTEGER NOT NULL DEFAULT 0,
  last_at_seq   INTEGER NOT NULL DEFAULT 0,
  muted         INTEGER NOT NULL DEFAULT 0,
  pinned        INTEGER NOT NULL DEFAULT 0,
  settings_version INTEGER NOT NULL DEFAULT 0,
  joined_at     INTEGER NOT NULL,
  PRIMARY KEY (conv_id, user_id)
);
CREATE INDEX IF NOT EXISTS idx_member_user ON conv_member(user_id);

CREATE TABLE IF NOT EXISTS message (
  id            INTEGER PRIMARY KEY AUTOINCREMENT,
  conv_id       INTEGER NOT NULL,
  seq           INTEGER NOT NULL,
  sender_id     INTEGER NOT NULL,
  client_msg_id TEXT NOT NULL,
  type          INTEGER NOT NULL,
  payload       TEXT NOT NULL,
  payload_ver   INTEGER NOT NULL DEFAULT 1,
  summary       TEXT NOT NULL DEFAULT '',
  reply_to_seq  INTEGER,
  status        INTEGER NOT NULL DEFAULT 0,
  created_at    INTEGER NOT NULL,
  UNIQUE (conv_id, seq),
  UNIQUE (conv_id, sender_id, client_msg_id)
);

CREATE TABLE IF NOT EXISTS message_mention (
  conv_id INTEGER NOT NULL,
  seq     INTEGER NOT NULL,
  user_id INTEGER NOT NULL,
  PRIMARY KEY (conv_id, seq, user_id)
);

CREATE TABLE IF NOT EXISTS file_meta (
  id         TEXT PRIMARY KEY,
  owner_id   INTEGER NOT NULL,
  name       TEXT NOT NULL,
  size       INTEGER NOT NULL,
  mime       TEXT NOT NULL,
  path       TEXT NOT NULL,
  created_at INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS message_file (
  message_id INTEGER NOT NULL,
  file_id    TEXT NOT NULL,
  conv_id    INTEGER NOT NULL,
  PRIMARY KEY (message_id, file_id)
);
CREATE INDEX IF NOT EXISTS idx_message_file_file ON message_file(file_id, conv_id);
CREATE TABLE IF NOT EXISTS schema_migration (name TEXT PRIMARY KEY);

-- Upgrade existing installations: index only structured file references, never filenames or message text.
INSERT OR IGNORE INTO message_file(message_id, file_id, conv_id)
SELECT id, json_extract(payload, '$.fileId'), conv_id FROM message
WHERE type IN (2, 3, 5) AND json_valid(payload) AND json_extract(payload, '$.fileId') IS NOT NULL
AND NOT EXISTS (SELECT 1 FROM schema_migration WHERE name = 'message_file_v1');
INSERT OR IGNORE INTO message_file(message_id, file_id, conv_id)
SELECT m.id, json_extract(j.value, '$.fileId'), m.conv_id
FROM message m, json_each(CASE WHEN json_valid(m.payload) THEN m.payload ELSE '{}' END, '$.items') j
WHERE m.type = 4 AND json_extract(j.value, '$.fileId') IS NOT NULL
AND NOT EXISTS (SELECT 1 FROM schema_migration WHERE name = 'message_file_v1');
INSERT OR IGNORE INTO schema_migration(name) VALUES('message_file_v1');

CREATE TABLE IF NOT EXISTS auth_token (
  token_hash  TEXT PRIMARY KEY,
  external_id TEXT NOT NULL,
  name        TEXT NOT NULL,
  avatar      TEXT,
  expire_at   INTEGER NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_auth_token_expire ON auth_token(expire_at);

-- 消息全文索引。trigram 分词支持中文子串匹配,rowid 对应 message.id。
CREATE VIRTUAL TABLE IF NOT EXISTS message_fts USING fts5(text, conv_id UNINDEXED, tokenize = 'trigram');

-- 老数据回填:仅在索引为空时执行,用 summary 作为检索文本。
INSERT INTO message_fts(rowid, text, conv_id)
  SELECT id, summary, conv_id FROM message
  WHERE type IN (1, 3) AND NOT EXISTS (SELECT 1 FROM message_fts LIMIT 1);

CREATE TABLE IF NOT EXISTS conv_notice (
  id         INTEGER PRIMARY KEY AUTOINCREMENT,
  conv_id    INTEGER NOT NULL,
  author_id  INTEGER NOT NULL,
  content    TEXT NOT NULL,
  created_at INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_notice_conv ON conv_notice(conv_id, id);
