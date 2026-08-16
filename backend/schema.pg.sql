-- PostgreSQL schema for the high-throughput public logger.
-- One row per unique player, keyed by UUID. Dedup happens on write via the
-- primary key: existing UUIDs are ignored (ON CONFLICT DO NOTHING), so
-- re-seeing a player costs nothing and never creates a duplicate.

CREATE TABLE IF NOT EXISTS players (
  uuid       UUID PRIMARY KEY,
  name       TEXT,                                   -- nullable: uuid may arrive before a name is resolvable
  first_seen TIMESTAMPTZ NOT NULL DEFAULT now(),
  source     TEXT                                    -- tablist | entity | team (first channel we saw them on)
);

-- Fast name lookups / name-based export.
CREATE INDEX IF NOT EXISTS idx_players_name ON players (name) WHERE name IS NOT NULL;

-- Keyset export walks the PK, so no extra index needed for /api/export.

-- One row per player who runs the mod ("sender"), with how many uuids they've
-- contributed. Powers the "people sending" + per-sender panels.
CREATE TABLE IF NOT EXISTS senders (
  uuid        UUID PRIMARY KEY,
  name        TEXT,
  uuids_sent  BIGINT NOT NULL DEFAULT 0,   -- total valid uuids submitted
  uuids_new   BIGINT NOT NULL DEFAULT 0,   -- of those, ones new to the DB
  first_seen  TIMESTAMPTZ NOT NULL DEFAULT now(),
  last_seen   TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- Append-only log of every accepted ingest, for the rate/throughput graphs.
CREATE TABLE IF NOT EXISTS ingest_log (
  id          BIGSERIAL PRIMARY KEY,
  ts          TIMESTAMPTZ NOT NULL DEFAULT now(),
  sender_uuid UUID,
  received    INTEGER NOT NULL,   -- valid uuids in the request
  written     INTEGER NOT NULL    -- how many were new to the DB
);
CREATE INDEX IF NOT EXISTS idx_ingest_log_ts ON ingest_log (ts);
