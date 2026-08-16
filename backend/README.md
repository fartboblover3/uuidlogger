# UUID Logger — backend (PostgreSQL, high-throughput)

Ingest endpoint that receives player observations from the mod, validates them,
dedupes on write, and stores them in Postgres. Built for the public build
(≥1M rows/hour) with durability: **a request is committed before it's ACKed**, so
if the mod got a 200 the row is safe; if it didn't, the mod keeps it and retries.

## Endpoints

| Method | Path                   | Auth      | Purpose                                        |
|--------|------------------------|-----------|------------------------------------------------|
| GET    | `/health`              | none      | liveness                                       |
| POST   | `/api/players`         | key + UA  | ingest `{players:[{uuid,name?,source?}], source?}` |
| POST   | `/api/names`           | key + UA  | ingest `{names:[...]}` (names-only, e.g. teams) |
| GET    | `/api/count`           | key + UA  | `{total, named}`                               |
| GET    | `/api/export/uuids`    | key + UA  | keyset page: `?after=<uuid>&limit=`            |
| GET    | `/api/export/players`  | key + UA  | keyset page of `{uuid,name}`                   |

**Who gets in:** every `/api/*` call needs `X-Api-Key == API_KEY` (constant-time)
**and** a `User-Agent` containing `REQUIRED_UA`. Anything else is 401/403 before
touching the DB.

**Dedup on write:** `uuid` is the primary key, so re-seeing a player is a no-op
(`ON CONFLICT`), and a name is only written to fill a row that had none. UUIDs
that fail validation are rejected; `name` is optional (a UUID with no resolvable
name is still stored).

## Run it (Docker — easiest)

```bash
cp .env.example .env
# set API_KEY (>=16 chars) and POSTGRES_PASSWORD; edit Caddyfile with your domain
docker compose up -d
```

That starts Postgres + the app + Caddy (automatic HTTPS on your domain). Point
the domain's DNS A record at the box first.

## Run it (bare Node + your own Postgres)

```bash
npm install
export API_KEY=... DATABASE_URL=postgres://logger:pass@localhost:5432/uuids
npm start           # auto-creates the schema on boot
```

## Test
```bash
API_KEY=yourkey ./test-client.sh http://localhost:8080
```

## Scaling / tuning
- One multi-row upsert per request keeps writes cheap; 1M/hour (~280/s) is light
  for Postgres on modest hardware.
- If you push much harder, raise `POOL_MAX`, run 2–3 `app` replicas behind Caddy,
  and give Postgres more `shared_buffers`. The schema and keyset export stay the
  same. See the top-level README for hardware sizing.
