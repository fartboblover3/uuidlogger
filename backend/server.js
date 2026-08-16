// Minecraft UUID/name logger — high-throughput ingest backend (PostgreSQL).
//
// Design goals for the public build:
//   - never lose a UUID: each request is committed to Postgres before we ACK,
//     so if the client got 200 the row is durable; if it didn't, the client
//     retries (see the mod's disk-backed queue).
//   - dedup on write: `uuid` is the primary key, so existing UUIDs are ignored
//     for free. A name is backfilled only if we had none yet.
//   - absorb bursts: one multi-row upsert per request via unnest().
//
// One ingest route: POST /api/players  (auth: X-Api-Key + matching User-Agent)

import express from "express";
import pg from "pg";
import crypto from "node:crypto";
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const { Pool } = pg;

// ---- config ---------------------------------------------------------------
const PORT = parseInt(process.env.PORT || "8080", 10);
const HOST = process.env.HOST || "0.0.0.0";
const API_KEY = process.env.API_KEY;
const REQUIRED_UA = process.env.REQUIRED_UA || "MCUUIDLogger";
const DATABASE_URL = process.env.DATABASE_URL; // postgres://user:pass@host:5432/db
const POOL_MAX = parseInt(process.env.POOL_MAX || "20", 10);
const MAX_BODY = process.env.MAX_BODY || "2mb";
const MAX_PLAYERS_PER_REQ = parseInt(process.env.MAX_PLAYERS_PER_REQ || "5000", 10);

// Two separate keys. API_KEY is the WRITE-ONLY key the mod carries (can only
// POST /api/players). ADMIN_KEY is required to read/export/count and is never
// shipped in the mod, so a leaked mod key can't read or dump the database.
const ADMIN_KEY = process.env.ADMIN_KEY;
const RATE_LIMIT_RPM = parseInt(process.env.RATE_LIMIT_RPM || "600", 10); // ingest reqs/min/IP

if (!API_KEY || API_KEY.length < 16) {
  console.error("FATAL: set API_KEY (write key, >=16 chars). e.g. API_KEY=" +
    crypto.randomBytes(24).toString("hex"));
  process.exit(1);
}
if (!ADMIN_KEY || ADMIN_KEY.length < 16) {
  console.error("FATAL: set ADMIN_KEY (read/export key, >=16 chars, different from API_KEY).");
  process.exit(1);
}
if (ADMIN_KEY === API_KEY) {
  console.error("FATAL: ADMIN_KEY must differ from API_KEY.");
  process.exit(1);
}
if (!DATABASE_URL) {
  console.error("FATAL: set DATABASE_URL, e.g. postgres://logger:pass@localhost:5432/uuids");
  process.exit(1);
}

// ---- validation -----------------------------------------------------------
const NAME_RE = /^[A-Za-z0-9_]{1,16}$/;
const UUID_DASHED_RE = /^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$/;
const UUID_PLAIN_RE = /^[0-9a-fA-F]{32}$/;
const SOURCES = new Set(["tablist", "entity", "team", "chat", "other"]);

function normalizeUuid(raw) {
  if (typeof raw !== "string") return null;
  const s = raw.trim();
  if (UUID_DASHED_RE.test(s)) return s.toLowerCase();
  if (UUID_PLAIN_RE.test(s)) {
    const h = s.toLowerCase();
    return `${h.slice(0,8)}-${h.slice(8,12)}-${h.slice(12,16)}-${h.slice(16,20)}-${h.slice(20)}`;
  }
  return null;
}

// Premium (online-mode) UUIDs are RFC-4122 version 4. Cracked/offline-mode
// servers hand out version-3 UUIDs derived from md5("OfflinePlayer:"+name), so
// rejecting anything that isn't v4 drops them. When a name is present we also
// reject a uuid that equals that name's offline uuid (belt and suspenders).
function isPremiumUuid(dashed, name) {
  if (!dashed || dashed[14] !== "4") return false;          // version nibble
  if (name) {
    const md5 = crypto.createHash("md5").update("OfflinePlayer:" + name, "utf8").digest();
    md5[6] = (md5[6] & 0x0f) | 0x30; // set version 3
    md5[8] = (md5[8] & 0x3f) | 0x80; // set IETF variant
    const h = md5.toString("hex");
    const offline = `${h.slice(0,8)}-${h.slice(8,12)}-${h.slice(12,16)}-${h.slice(16,20)}-${h.slice(20)}`;
    if (offline === dashed) return false;
  }
  return true;
}
function cleanName(name) {
  return typeof name === "string" && NAME_RE.test(name) ? name : null;
}
function safeKeyEqual(provided, expected) {
  const a = Buffer.from(String(provided || ""));
  const b = Buffer.from(expected);
  if (a.length !== b.length) return false;
  return crypto.timingSafeEqual(a, b);
}

// ---- db -------------------------------------------------------------------
const pool = new Pool({ connectionString: DATABASE_URL, max: POOL_MAX });

async function migrate() {
  const sql = fs.readFileSync(path.join(__dirname, "schema.pg.sql"), "utf8");
  await pool.query(sql);
}

// Single round-trip batched upsert. Existing UUIDs are ignored; a name is only
// written when the row had none. rowCount = rows inserted or name-backfilled.
const UPSERT_SQL = `
  INSERT INTO players (uuid, name, source)
  SELECT u, NULLIF(n, ''), s
  FROM unnest($1::uuid[], $2::text[], $3::text[]) AS t(u, n, s)
  ON CONFLICT (uuid) DO UPDATE
    SET name = COALESCE(players.name, EXCLUDED.name)
    WHERE players.name IS NULL AND EXCLUDED.name IS NOT NULL
`;

const UPSERT_SENDER_SQL = `
  INSERT INTO senders (uuid, name, uuids_sent, uuids_new, last_seen)
  VALUES ($1, $2, $3, $4, now())
  ON CONFLICT (uuid) DO UPDATE SET
    name = COALESCE(EXCLUDED.name, senders.name),
    uuids_sent = senders.uuids_sent + EXCLUDED.uuids_sent,
    uuids_new  = senders.uuids_new  + EXCLUDED.uuids_new,
    last_seen  = now()
`;
const INGEST_LOG_SQL =
  `INSERT INTO ingest_log (sender_uuid, received, written) VALUES ($1, $2, $3)`;

// One transaction: upsert players, bump the sender's counters, log the ingest.
async function ingest(rows, sender) {
  const uuids = new Array(rows.length);
  const names = new Array(rows.length);
  const sources = new Array(rows.length);
  for (let i = 0; i < rows.length; i++) {
    uuids[i] = rows[i].uuid;
    names[i] = rows[i].name ?? "";
    sources[i] = rows[i].source;
  }
  const client = await pool.connect();
  try {
    await client.query("BEGIN");
    const res = await client.query(UPSERT_SQL, [uuids, names, sources]);
    const written = res.rowCount;
    if (sender) {
      await client.query(UPSERT_SENDER_SQL, [sender.uuid, sender.name, rows.length, written]);
    }
    await client.query(INGEST_LOG_SQL, [sender ? sender.uuid : null, rows.length, written]);
    await client.query("COMMIT");
    return written;
  } catch (e) {
    await client.query("ROLLBACK");
    throw e;
  } finally {
    client.release();
  }
}

// ---- app ------------------------------------------------------------------
const app = express();
app.disable("x-powered-by");
app.use(express.json({ limit: MAX_BODY }));

// Log every ingest attempt (including gate rejections) so we can see mod traffic.
app.use("/api/players", (req, res, next) => {
  res.on("finish", () => {
    const ua = (req.get("user-agent") || "").slice(0, 48);
    console.log(`[ingest] ${clientIp(req)} status=${res.statusCode} ua="${ua}"`);
  });
  next();
});

function clientIp(req) {
  return (req.headers["x-forwarded-for"]?.split(",")[0].trim()) || req.ip || "?";
}

// WRITE gate: the mod. Needs the write API_KEY + the mod User-Agent.
function ingestGate(req, res, next) {
  const ua = req.get("user-agent") || "";
  if (!ua.includes(REQUIRED_UA)) return res.status(403).json({ error: "forbidden" });
  if (!safeKeyEqual(req.get("x-api-key"), API_KEY)) return res.status(401).json({ error: "unauthorized" });
  next();
}

// READ gate: you. Needs the ADMIN_KEY (never shipped in the mod).
function adminGate(req, res, next) {
  if (!safeKeyEqual(req.get("x-admin-key"), ADMIN_KEY)) return res.status(401).json({ error: "unauthorized" });
  next();
}

// Simple sliding-window rate limit per IP for ingest, so a leaked write key
// can't be used to flood the endpoint. Bounded memory (cleaned each minute).
const hits = new Map(); // ip -> { count, resetAt }
setInterval(() => {
  const now = Date.now();
  for (const [ip, v] of hits) if (v.resetAt <= now) hits.delete(ip);
}, 60_000).unref();
function rateLimit(req, res, next) {
  const ip = clientIp(req);
  const now = Date.now();
  let v = hits.get(ip);
  if (!v || v.resetAt <= now) { v = { count: 0, resetAt: now + 60_000 }; hits.set(ip, v); }
  if (++v.count > RATE_LIMIT_RPM) {
    return res.status(429).json({ error: "rate limited" });
  }
  next();
}

app.get("/health", (_req, res) => res.json({ ok: true }));

app.post("/api/players", rateLimit, ingestGate, async (req, res) => {
  const body = req.body || {};
  const players = Array.isArray(body.players) ? body.players : null;
  const defaultSource = SOURCES.has(body.source) ? body.source : "other";
  if (!players) return res.status(400).json({ error: "body.players must be an array" });
  if (players.length > MAX_PLAYERS_PER_REQ) return res.status(413).json({ error: "batch too large" });

  // The sender (who is running the mod). Must itself be a valid premium uuid.
  let sender = null;
  if (body.sender && typeof body.sender === "object") {
    const sUuid = normalizeUuid(body.sender.uuid);
    const sName = cleanName(body.sender.name);
    if (sUuid && isPremiumUuid(sUuid, sName)) sender = { uuid: sUuid, name: sName };
  }

  const rows = [];
  const seen = new Set();
  let rejected = 0;
  for (const p of players) {
    const uuid = normalizeUuid(p && p.uuid);
    if (!uuid) { rejected++; continue; }              // uuid is mandatory
    const name = cleanName(p && p.name);
    if (!isPremiumUuid(uuid, name)) { rejected++; continue; } // drop cracked/offline uuids
    if (seen.has(uuid)) continue;                     // de-dupe within the batch
    seen.add(uuid);
    const src = SOURCES.has(p && p.source) ? p.source : defaultSource;
    rows.push({ uuid, name, source: src });
  }

  try {
    const written = rows.length ? await ingest(rows, sender) : 0;
    res.json({ ok: true, accepted: rows.length, written, rejected });
  } catch (e) {
    // Do NOT ack on failure — the client keeps the batch and retries.
    console.error("[ingest] " + e.message);
    res.status(503).json({ error: "db unavailable" });
  }
});

// ---- read-back / export (also gated) --------------------------------------
app.get("/api/count", adminGate, async (_req, res) => {
  try {
    const r = await pool.query(
      "SELECT count(*)::bigint AS total, count(name)::bigint AS named FROM players");
    res.json({ total: Number(r.rows[0].total), named: Number(r.rows[0].named) });
  } catch (e) { res.status(503).json({ error: e.message }); }
});

// Keyset pagination over the UUID PK — cheap and stable even with millions of rows.
// GET /api/export/players?after=<uuid>&limit=1000  ->  { rows:[{uuid,name}], next }
app.get("/api/export/players", adminGate, async (req, res) => {
  const after = normalizeUuid(req.query.after) || "00000000-0000-0000-0000-000000000000";
  const limit = Math.min(parseInt(req.query.limit || "1000", 10) || 1000, 10000);
  try {
    const r = await pool.query(
      "SELECT uuid, name FROM players WHERE uuid > $1 ORDER BY uuid LIMIT $2", [after, limit]);
    const next = r.rows.length === limit ? r.rows[r.rows.length - 1].uuid : null;
    res.json({ rows: r.rows, next });
  } catch (e) { res.status(503).json({ error: e.message }); }
});

app.get("/api/export/uuids", adminGate, async (req, res) => {
  const after = normalizeUuid(req.query.after) || "00000000-0000-0000-0000-000000000000";
  const limit = Math.min(parseInt(req.query.limit || "10000", 10) || 10000, 50000);
  try {
    const r = await pool.query(
      "SELECT uuid FROM players WHERE uuid > $1 ORDER BY uuid LIMIT $2", [after, limit]);
    const uuids = r.rows.map((x) => x.uuid);
    res.json({ uuids, next: uuids.length === limit ? uuids[uuids.length - 1] : null });
  } catch (e) { res.status(503).json({ error: e.message }); }
});

app.use((_req, res) => res.status(404).json({ error: "not found" }));

migrate()
  .then(() => app.listen(PORT, HOST, () => {
    console.log(`UUID logger (pg) listening on http://${HOST}:${PORT}`);
  }))
  .catch((e) => { console.error("migrate failed: " + e.message); process.exit(1); });
