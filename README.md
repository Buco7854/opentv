<div align="center">

<img src="docs/static/banner.svg" alt="OpenTV" width="100%">

<br>

[![Android CI](https://github.com/Buco7854/opentv/actions/workflows/android.yml/badge.svg)](https://github.com/Buco7854/opentv/actions/workflows/android.yml)
[![Web CI](https://github.com/Buco7854/opentv/actions/workflows/web.yml/badge.svg)](https://github.com/Buco7854/opentv/actions/workflows/web.yml)
[![License: GPL v3](https://img.shields.io/badge/License-GPLv3-FF885D.svg)](LICENSE)
![Platform](https://img.shields.io/badge/Android-8.0%2B-FF885D)
![Made with Kotlin](https://img.shields.io/badge/Kotlin-Compose-FF885D)
![Vibecoded](https://img.shields.io/badge/vibecoded-AI%20built-FF7B72)

**Watch your playlists on Android, Android TV and the web.**
Use M3U, M3U8 or Xtream with a live guide, catch-up, downloads and shared viewing progress.

[Visual tour](https://buco7854.github.io/opentv/guide/webclient-tour) ·
[Install the web app](#install-opentv-as-a-web-app) · [Android downloads](#download)

</div>

<br>

> [!NOTE]
> This project is vibecoded. It was built end to end with an AI coding
> assistant. Review the code before you rely on it.

> [!IMPORTANT]
> OpenTV is a player only. It does not provide any channels, streams or
> subscriptions, and none are included. You bring your own M3U playlist or
> Xtream login from a provider you already use.

## Download

The Android app is distributed as an APK that you install yourself. It is not on the Play
Store. There are two channels:

- **Latest release**: the most recent tagged, stable version.
  [Download](https://github.com/Buco7854/opentv/releases/latest/download/app-release.apk)
- **Dev channel**: rebuilt from the latest commit on `main`.
  [Download](https://github.com/Buco7854/opentv/releases/download/dev/app-release.apk)

Both published builds are signed with the same key, so updates install in place.
Catalog schema changes deliberately recreate the catalog database and can remove
playlists, connected servers, favorites, resume points, and download records;
read the update guide first. Full instructions and documentation are on the
**[OpenTV docs site](https://buco7854.github.io/opentv/)**.

## Web client

<picture>
  <source media="(prefers-color-scheme: light)" srcset="docs/static/img/web/home-light.png">
  <img src="docs/static/img/web/home-dark.png" alt="OpenTV Home with example titles, Continue watching and live TV" width="100%">
</picture>

OpenTV also ships as a self-hosted web app with the same experience: the
Android app and the web server share the same core modules (parsing,
classification, Xtream, EPG, catch-up, metadata, and catalog storage
contracts); only the UI differs. Server users, grants, activity, sessions, and
downloads are isolated in the JVM-only `:server-data` database and are never
bundled into Android. Playlists are stored server-side in SQLite.

### Install OpenTV as a web app

Open the **HTTPS** address of your OpenTV server. An Android phone with local
playlists alone cannot serve the web app. For local testing, the production
build also works on `http://localhost` on the same machine. Plain HTTP at a LAN
address and the Vite development server lack the offline shell.

- **iPhone or iPad** — In Safari, tap **Share → Add to Home Screen**, turn on
  **Open as Web App** if offered, then tap **Add**. See
  [Apple’s instructions](https://support.apple.com/guide/iphone/open-as-web-app-iphea86e5236/ios).
- **Android or desktop** — Choose the browser’s **Install** or **Add to Home
  Screen** option when available.

Launch OpenTV from its new icon while connected and sign in. Save videos
inside that app because it may have separate storage from the original tab.

### Watch offline

1. In **Downloads**, wait for the server to finish a movie or episode.
2. Select **Save offline** and keep the screen open until it says **Saved offline**.
3. Open **On this device** to test playback. When you launch OpenTV without a
   connection, it opens your saved videos if any are available.

Offline playback uses the device’s codecs. Try your file before travelling,
since the server cannot convert it offline. Live TV and browsing need a
connection. **Save offline** needs browser storage space and writable file
support ([Safari 26 or newer](https://caniuse.com/mdn-api_filesystemfilehandle_createwritable)
on iPhone). **Save to device** exports a separate file for an external player.
Signing out or changing accounts clears access to in-app copies. Clearing
site data or browser storage eviction can remove them.

### Run the web server

```bash
docker run -d -p 127.0.0.1:8080:8080 -v opentv-data:/data \
  -e OPENTV_AUTH_ENCRYPTION_KEY='PASTE_32_BYTE_KEY' \
  ghcr.io/buco7854/opentv-web:latest
```

Web CI rebuilds and publishes `latest` every Tuesday at 04:23 UTC, once this
workflow is on the default branch. Scheduled builds pull current base images,
skip Docker's layer cache, and upgrade system packages. The Dockerfile uses
checksum-pinned FFmpeg builds for amd64 and arm64. FFmpeg, npm, and Gradle
version updates are reviewed separately. [FFmpeg build recipes](https://github.com/FFmpeg-Builds/FFmpeg-Builds/tree/autobuild-2026-12-15-12-47)
Pull and recreate the container to use a refreshed image.
Dependabot checks the Docker, Gradle, npm and GitHub Actions dependencies weekly
and proposes version updates as pull requests.

The production service worker checks and caches a versioned set of app files
for offline startup. It leaves API responses, streams and downloaded videos
out of that cache. Serve the built assets unchanged through any reverse proxy.
Close all OpenTV windows and reopen online to pick up a waiting worker update.

The server has local password authentication with MFA, OIDC SSO, revocable
bearer sessions, users, roles, and playlist assignments. The web client keeps
its bearer in `localStorage`; Android stores it encrypted under Android
Keystore. Generate the required secret with `openssl rand -base64 32` or
`openssl rand -hex 32`; use HTTPS and set `OPENTV_PUBLIC_URL` when deploying
beyond localhost. See the
[authentication guide](https://buco7854.github.io/opentv/guide/server-authentication).

Administrators can open **Now watching** from the sidebar or **More** on phones.
The page shows who is watching what,
with remote pause/resume, a message channel, and live stream diagnostics
(direct / proxied / remux, and why ffmpeg is copying or transcoding). Viewers
are identified by their account and lease; set `OPENTV_TRUSTED_PROXIES` to a comma-separated list of
proxy IPs/CIDRs (e.g. `127.0.0.1,10.0.0.0/8`) so the real client IP is read from
`X-Forwarded-For` when the request comes through your reverse proxy.

## Why OpenTV

OpenTV keeps a local catalog so you can browse and search without reloading
your playlist. It organizes live channels, movies and series and lets you
choose when to check your provider for updates.

## Features

- **Sources**: native Xtream login (server-side Live, Movies and Series with no
  classification guessing, the full series catalog, and auto-wired EPG and
  catch-up) plus M3U/M3U8 by URL or file. Flat playlists get smart, unit-tested
  VOD detection, and a `get.php` URL is offered an automatic upgrade to Xtream.
  An optional OpenTV server source adds granted playlists, synced favorites and
  progress, watch together, and pipelined downloads stored on the device.
- **Browsing**: list or poster-grid views with 4K/FHD/HDR badges, a filter bar,
  global search, favorites keyed by stable identity, and rich movie, series and
  episode pages with cast photos (keyless via TVMaze, iTunes and
  Wikidata/Wikimedia Commons).
- **Watching**: Media3/ExoPlayer (HLS, TS, MP4, MKV) with embedded audio and
  subtitle track selection and styling, skip and scale gestures,
  Picture-in-Picture (including auto-PiP), continuous resume, EPG now/next with a
  full guide, and catch-up/timeshift replay.
- **Downloads**: offline movies and episodes with pause and resume, progress
  notifications and connection limits that give playback priority.
- **Account and ops**: a connection and expiry monitor, an in-app error log with
  credentials redacted, and full Android TV support (leanback, D-pad focus).

Full walkthroughs are on the **[docs site](https://buco7854.github.io/opentv/)**.

## Gentle on your provider

Opening Browse never triggers a refresh. Catalog and guide updates each
default to twice a day. You can change either schedule or switch it off.
Conditional requests can skip unchanged M3U and XMLTV files when the
provider supports them. An Xtream catalog refresh normally makes six panel
requests. Account checks, guide data, artwork and playback are separate.

OpenTV combines simultaneous requests for the same Xtream movie details
or channel guide. On the server, playback and downloads share a connection
budget. The web player also combines rapid jumps during solo playback of
server-remuxed movies and episodes.

Providers set their own limits. HLS segments, seeking and retries can still
generate multiple requests, and independent devices or servers cannot see
each other's usage. See [provider traffic and limits](https://buco7854.github.io/opentv/guide/webclient-hosting#provider-traffic-and-limits)
to check what your server measures and group equivalent hosts.

## Tech

Kotlin, Jetpack Compose (Material 3), Media3 and ExoPlayer, Room, WorkManager,
DataStore, OkHttp and Coil. The Android app, server, shared core/data,
server-contract and hub-client are separate Gradle modules, with CI on every
push.

## Building

```bash
./gradlew :app:testDebugUnitTest  # unit tests
./gradlew :app:assembleRelease    # release APK (signed with your key if provided, else debug-signed)
./gradlew :app:assembleDebug      # debug APK
```

CI and Docker use the current Java 25 LTS patch. The Node 26 LTS version is
pinned in `.node-version` and the Dockerfile. The Kotlin toolchain uses Kotlin
2.4.21, KSP 2.3.14, AGP 9.3.3, and Gradle 9.9.4. The Gradle security fixes require
a version beyond
[Kotlin's fully supported Gradle range](https://kotlinlang.org/docs/gradle-configure-project.html).

Android targets Java 17 bytecode and requires JDK 17 or newer and the Android
SDK (platform 37). The CI workflow runs the unit tests and builds a release APK
on every push. It refreshes the rolling
dev release on `main`, and publishes a tagged GitHub Release when you push a
`vX.Y.Z` tag.

## Documentation site

The docs site lives in `docs/` and is built with Docusaurus, themed to match
the web client. To work on it:

```bash
cd docs
npm ci
npm run docs:dev      # local preview
npm run docs:build    # production build
```

Requires Node.js 26.15.1 or newer. It deploys to GitHub Pages automatically when
`docs/` changes on `main`.

## Privacy

The OpenTV project runs no hosted service and includes no analytics or ads.
Standalone Android sources talk only to your provider and optional keyless
metadata APIs. If you connect a self-hosted OpenTV server, its account,
playback, favorites, progress, and download requests go to that server, which
also records your viewing activity for its administrator. Full policy:
[PRIVACY.md](PRIVACY.md).

## Contributing

Issues and PRs are welcome. Please keep changes covered by the existing build and
test setup (`./gradlew testDebugUnitTest`) and match the surrounding style.

To test real video copying, transcoding and subtitle timing after a seek,
put FFmpeg with libx264 and ffprobe on your PATH and run

```sh
OPENTV_FFMPEG_TESTS=1 ./gradlew :server:test --tests '*FfmpegSeekTest' --rerun
```

The test generates a local clip and uses no provider connection.

## License

Released under the GNU GPL v3.0. You may use, study, modify and redistribute it,
provided the source stays open under the same license. See [LICENSE](LICENSE).

Copyright 2026 Buco7854.
