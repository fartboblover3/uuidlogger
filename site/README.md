# uuids.lol — front end

The static site served at [uuids.lol](https://uuids.lol). Plain HTML/CSS/JS, no build step.

| File | Notes |
|---|---|
| `index.html` | The whole page. The Minecraft webfont is inlined as a base64 `woff2` data URI, with `minecraft.woff` as a `src` fallback. |
| `minecraft.woff` | Known-good webfont. Source of truth for the font. |
| `minecraft.woff2` | Regenerated from the `.woff` with fontTools. |
| `skinview3d.bundle.js` | Vendored [skinview3d](https://github.com/bs-community/skinview3d) build for the 3D skin viewer. |

## Deploying

Caddy serves this directory straight from disk on the VPS — there is no build or
CI step, so **the deployed copy is whatever is in `/root/uuidlogger/backend/site/`**.

Because edits have historically been made directly on the server, always pull the
live copy before changing anything, or you will silently revert whatever is there:

```
scp root@<host>:/root/uuidlogger/backend/site/index.html .
# edit, then back up on the server before uploading over it
```

Commit the result here afterwards so this copy and production stay in sync.

## Font gotcha

The original `minecraft.woff2` parsed fine in fontTools but was rejected by
browsers (`document.fonts` reported `Minecraft: error`) — it was missing the
`FFTM`, `GDEF` and `gasp` tables the `.woff` has. Regenerate it from the `.woff`
rather than from any other source:

```python
from fontTools.ttLib import TTFont      # needs the `brotli` package
f = TTFont("minecraft.woff"); f.flavor = "woff2"; f.save("minecraft.woff2")
```

Verify in a real browser with `document.fonts.check("16px Minecraft")`; fontTools
parsing a file successfully does not mean a browser will accept it.
