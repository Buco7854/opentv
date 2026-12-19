# Download

On iPhone, iPad and desktop, [install the web app](/guide/webclient#install-the-web-app) from your own server. Android and Android TV users can choose between two APK builds.

## Latest release

The most recent tagged, stable version. This is the recommended build for daily use.

[Download the latest release APK](https://github.com/Buco7854/opentv/releases/latest/download/app-release.apk)

The release channel points at the newest tagged version. If the link does not work yet, no version has been tagged. In that case use the dev channel below, or browse [all releases](https://github.com/Buco7854/opentv/releases).

## Dev channel

Rebuilt automatically from the latest commit on the main branch. New features and fixes land here first, so it moves faster and may occasionally be rough.

[Download the dev APK](https://github.com/Buco7854/opentv/releases/download/dev/app-release.apk)

## Which one should I use

| | Latest release | Dev channel |
| --- | --- | --- |
| Source | Latest tagged version | Latest commit on main |
| Updated | When a version is tagged | On every change to main |
| Stability | Higher | Newest, less tested |
| Best for | Everyday viewing | Trying new features early |

Both published builds are signed with the same key, so you can move between
them and install one over the other without uninstalling. The first time you
switch from an older, differently signed build you may need a single uninstall.
Installing in place is separate from data migration: an update that changes the
catalog schema deliberately recreates the catalog database and loses
catalog-backed state. See [Updating the app](/guide/updating) before switching.

## System requirements

- Android 8.0 (API 26) or newer
- Works on phones, tablets and Android TV

## Next steps

Once you have the APK, follow [Installation](/guide/installation) to enable installs from your browser or file manager, then [Add a playlist](/guide/playlists).
