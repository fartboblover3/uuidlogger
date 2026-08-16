# UUID Logger

A client-side Minecraft mod for **Fabric, Forge, NeoForge, and 1.8.9 Forge**.
Install it and it just works — no setup, no config.

## Use it

Download the jar for your loader from the [**Releases**](../../releases) page and
drop it into your `mods/` folder. That's it — launch the game and play.

## Build it yourself

You only need a JDK installed. Each folder builds independently with its bundled
Gradle wrapper.

1. **Install a JDK:**
   - Modern loaders (Fabric / Forge / NeoForge) → **JDK 21** ([Adoptium](https://adoptium.net/temurin/releases/?version=21))
   - Legacy 1.8.9 → **JDK 8** ([Adoptium](https://adoptium.net/temurin/releases/?version=8))

2. **Get the code:** click **Code → Download ZIP** on GitHub (or `git clone` it) and unzip.

3. **Build your loader** — open a terminal in that folder and run `gradlew build`
   (Windows) or `./gradlew build` (macOS/Linux).

   | Loader / version | Folder | JDK |
   |------------------|--------|-----|
   | Fabric (1.20.1–1.21.11) | `mod-modern-fabric` | 21 |
   | Forge 1.21.1 | `mod-modern-forge` | 21 |
   | NeoForge 1.21.1 | `mod-modern-neoforge` | 21 |
   | Forge 1.12.2 | `mod-forge-1.12.2` | 8 |
   | Forge 1.8.9 | `mod-legacy-forge` | 8 |

   **Fabric is multi-version** — pick the Minecraft version with `-Pmcver`:
   ```bash
   cd mod-modern-fabric
   ./gradlew build -Pmcver=1.21.4     # or 1.20.1, 1.21.8, 1.21.11, ...
   ```
   (Omit `-Pmcver` to build the newest. You build with JDK 21 even for the 1.20.x
   jars — Gradle targets the right Java level automatically.)

4. **Grab your jar:** it's in that folder under `build/libs/` (use the file that
   does **not** end in `-sources.jar`). Drop it in your `mods/` folder.

The first build downloads Minecraft and mappings, so it takes a few minutes.

## License

MIT — see [LICENSE](LICENSE).
