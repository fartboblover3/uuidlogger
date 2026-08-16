# UUID Logger

A client-side Minecraft mod — **Fabric, Forge, NeoForge, and legacy 1.8.9 Forge** —
that records the **UUIDs and usernames of players you encounter** and reports them
to an HTTP endpoint you configure.

> Usernames and UUIDs are already public to everyone in a server's tab list.
> This is a "player logger," not an exploit. Only premium (online-mode) accounts
> are recorded — cracked/offline UUIDs are filtered out.

## What it captures

Every scan it unions the channels the client can see, de-duplicated:

| Source | What it catches | Loaders |
|--------|-----------------|---------|
| **Tab list** | everyone the server lists | all |
| **Nearby entities** | players hidden from the tab list but in range | all |
| **Chat** | anyone who sends a signed chat message | Fabric* |

<sub>*Chat capture needs signed messages (MC 1.19+); 1.8.9 chat carries no UUID.</sub>

Delivery is durable: observations queue to disk and retry until the endpoint
confirms them, and a persistent "already-sent" set means a UUID is never sent
twice — even across restarts. It's light on resources (bounded in-memory sets,
one scan every couple of seconds, background HTTP).

## Download

Grab the jar for your loader from the [**Releases**](../../releases) page and drop
it in your `mods/` folder (legacy 1.8.9 uses the Forge `mods` folder).

## Configure

Launch once; the mod writes `config/uuidlogger.properties`. Set your endpoint and
key, then restart:

```properties
enabled=true
endpoint=https://your.endpoint/api     # the API base; the mod POSTs to /players
apiKey=YOUR_WRITE_KEY                   # sent as the X-Api-Key header
scanIntervalSeconds=2
captureTablist=true
captureEntities=true
```

The mod sends `POST {endpoint}/players` with a JSON body of `{ sender, players[] }`,
header `X-Api-Key: <apiKey>` and a `MCUUIDLogger/...` User-Agent. Point it at any
server that accepts that shape.

## Building from source

Each folder is a standalone Gradle project with its wrapper included:

| Folder | JDK | Toolchain | MC |
|--------|-----|-----------|----|
| `mod-modern-fabric`   | 21 | Gradle 9.7 + Loom 1.17 | 1.21.11 (works 1.20–1.21.x) |
| `mod-modern-forge`    | 21 | Gradle 8.10 + ForgeGradle 6 | 1.21.1 |
| `mod-modern-neoforge` | 21 | Gradle 8.10 + ModDevGradle | 1.21.1 |
| `mod-legacy-forge`    | 8  | Gradle 2.14.1 + ForgeGradle 2.1.6 | 1.8.9 |

```bash
cd mod-modern-fabric && ./gradlew build   # -> build/libs/*.jar
```

Version pins live in each folder's `gradle.properties`. CI (`.github/workflows`)
builds all four and attaches the jars to a release on every `v*` tag.

## License

MIT — see [LICENSE](LICENSE).
