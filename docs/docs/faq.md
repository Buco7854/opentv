# FAQ

## What is the difference between the release and dev channels?

The release channel is the latest tagged, stable version. The dev channel is rebuilt from every change merged into the main branch, so it has the newest features but may be less polished. See [Download](/download).

## Does OpenTV provide any channels or content?

No. OpenTV is only a player. You bring your own M3U playlist or Xtream subscription from your provider.

## My Xtream login returns HTTP 404. What now?

First check the server address and port. Many panels also reject unknown apps, so try a different User-Agent under [Settings](/guide/settings#network). If your provider uses a portal with a MAC address rather than a username and password, that is a Stalker portal, which is a different protocol that OpenTV does not currently support.

## Is it really free and open source?

Yes. The full source code is on [GitHub](https://github.com/Buco7854/opentv) under the GPL v3.0 license. There are no ads and no tracking.

## Which Android versions are supported?

Android 8.0 (API 26) and newer, including Android TV.

## Can I watch on an iPhone or iPad?

Yes. [Install OpenTV from Safari](/guide/webclient#install-the-web-app) using your server’s HTTPS address. Installing the app keeps Safari’s media support. Online, the server can convert incompatible movies and episodes. [Offline viewing](/guide/webclient#watch-offline) requires a file the device can play directly.

## Can the Android app connect to my OpenTV server?

Yes. A server is an additional source alongside your local M3U and Xtream
playlists, which keep working unchanged. Connecting gives you the playlists your
account is granted, favorites and watch progress synced across your devices,
watch together, and downloads saved to the device. See
[Android app with your server](/guide/android-with-server).

## Will an app update keep my playlists and downloads?

Not when that release changes the catalog schema. OpenTV deliberately recreates
`opentv.db` instead of running hand-written Room migrations, which removes local
playlists, connected servers, favorites, resume points, download records, and
other catalog-backed state. The APK still installs in place, and downloaded
files may remain without records. Check [Updating the app](/guide/updating)
before installing.

## Why is OpenTV not on the Play Store?

It is distributed as an APK you install yourself. This keeps it free and open without store policies, and lets you choose between the release and dev channels.

## Can I limit requests to my provider?

Yes. You can reduce or disable automatic catalog and guide updates in playlist management. Browsing uses the saved catalog. OpenTV caches account status and combines simultaneous requests for the same Xtream movie details or channel guide.

Your provider decides how to count connections and requests. Seeking, retries and HLS segments can each generate more requests. Allow for other devices using your subscription too. Server administrators can [check provider traffic and configure limits](/guide/webclient-hosting#provider-traffic-and-limits).
