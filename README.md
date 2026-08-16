# UUID Logger

A client-side Minecraft mod (Fabric, Forge, NeoForge, and legacy 1.8.9 Forge)
that records the **UUIDs and usernames of players you encounter** and reports
them to your own HTTP endpoint, which validates, de-duplicates, and stores them
in PostgreSQL — with a Grafana dashboard on top.

> Usernames and UUIDs are already public to everyone in a server's tab list.
> This is a "player logger," not an exploit. Only premium (online-mode) accounts
> are stored — cracked/offline UUIDs are filtered out.

## What it captures

Each scan the mod unions every channel the client can see, de-duplicated:

| Source | What it catches | Loaders |
|--------|-----------------|---------|
| **Tab list** | everyone the server lists | all |
| **Nearby entities** | players hidden from the tab list but in range | all |
| **Chat** | anyone who sends a signed chat message | Fabric* |

<sub>*Chat capture needs signed messages (MC 1.19+). 1.8.9 chat carries no UUID.</sub>

Delivery is durable: observations queue to disk and retry until the server
confirms them, and a persistent "already-sent" set means a UUID is never sent
twice — even across restarts.

## Repo layout

```
backend/               Node.js ingest API + PostgreSQL + Grafana (docker-compose)
mod-modern-fabric/     Fabric   — MC 1.20–1.21.x, Java 21
mod-modern-forge/      Forge    — MC 1.20–1.21.x, Java 21
mod-modern-neoforge/   NeoForge — MC 1.20–1.21.x, Java 21
mod-legacy-forge/      Forge    — MC 1.8–1.8.9,   Java 8
```

All loaders share the same core (`monster.fbi.uuidlogger.core`); only the
per-loader entrypoint differs.

## Quick start — backend

```bash
cd backend
cp .env.example .env          # set API_KEY, ADMIN_KEY, POSTGRES_PASSWORD, GF_ADMIN_PASSWORD, domains
docker compose up -d          # Postgres + API + Grafana + auto-HTTPS (Caddy)
```

- Mod posts to `https://<your-domain>/api/players` with the **write** `API_KEY`.
- Reads/exports (`/api/count`, `/api/export/*`) need the separate **ADMIN_KEY**,
  which is never shipped in the mod — so a leaked mod key can't read your data.
- Grafana at `https://<grafana-domain>` shows UUIDs/min·hour·day, 15m/1h/6h/24h/7d
  totals, total DB size, and who's sending.

## Quick start — mod

1. Build a loader (below) or grab a release jar, drop it in `mods/`.
2. Launch once; it writes `config/uuidlogger.properties`.
3. Set your endpoint + write key:
   ```properties
   enabled=true
   endpoint=https://your.domain/api
   apiKey=YOUR_WRITE_KEY
   ```
4. Restart and join a server.

## Building the mods

Each folder is a standalone Gradle project (wrapper included):

| Folder | JDK | Toolchain |
|--------|-----|-----------|
| `mod-modern-fabric`   | 21 | Gradle 9.7 + Loom 1.17 (targets 1.21.11) |
| `mod-modern-forge`    | 21 | Gradle 8.10 + ForgeGradle 6 |
| `mod-modern-neoforge` | 21 | Gradle 8.10 + ModDevGradle |
| `mod-legacy-forge`    | 8  | Gradle 2.14.1 + ForgeGradle 2.1.6 |

```bash
cd mod-modern-fabric && ./gradlew build   # jar in build/libs/
```

Version pins live in each folder's `gradle.properties`.

## License

MIT — see [LICENSE](LICENSE).
