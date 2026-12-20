# Documentation screenshots

Regenerates the web-client screenshots under `../static/img/web` (dark and light).
Screens are captured from the real web client running against a mock API that
serves fake, illustrative data, then framed in a window on a wallpaper backdrop.

## Prerequisites

- Node 26.15.1+
- `npm ci` here
- `npx playwright install chromium` (first run)

## Run

In three terminals:

1. Mock API: `node mock-server.mjs` (serves `:8080`)
2. From `../../server/webapp`, run `npm ci`, then `npm run build && npx vite preview --port 4173 --strictPort`. The preview proxies `/api` to the mock server. Use the production build so Downloads shows the offline controls.
3. From this directory run `OPENTV_SCREENSHOT_URL=http://127.0.0.1:4173 npm run shots`.

`shots` captures raw shots into `raw/`, frames them, and writes the compressed
result into `../static/img/web`. The steps also run on their own: `npm run
capture`, `npm run frame`, `npm run compress`.

The data is fictional: the playlists, channels, movies and series exist only in
`mock-server.mjs`.

Capture selected screens from a production preview with
`OPENTV_SCREENSHOT_URL=http://127.0.0.1:4173 OPENTV_SCREENSHOT_NAMES=device-approval npm run shots`.
The name filter applies to capture, framing, and compression so unrelated images stay unchanged.

With the same mock API and preview running, use
`OPENTV_SCREENSHOT_URL=http://127.0.0.1:4173 npm run test:mobile` to check French
phone layouts at 320–412 CSS pixels. This taps through the dock and checks
playlist spacing, movie controls and the Now watching page without saving images.

## Brand assets

Run `npm run brand` in this directory to rebuild the Android launcher and TV banner,
web and Home Screen icons, docs logo, README banner and social preview. The generator
uses the shared Vista artwork in `vista.mjs` for the SVGs and Android vectors,
including a single-color silhouette for themed Android launchers. The README
banner keeps the sign-in landscape. Review the generated files with the source
changes.
