# Add a playlist

OpenTV is a player only. It does not provide any channels or content. You bring your own M3U playlist or Xtream login from your provider.

Open the app, tap **Add**, and choose one of the three modes.

## Xtream login

This is the recommended mode when your provider gives you a server, a username and a password. It talks to the panel API directly, so you get clean server-side Live, Movies and Series categories with no guessing, the full series catalog with details, catch-up and an automatically wired EPG.

Fill in:

- **Name**: any label you like.
- **Server**: the host and port, for example `http://example.com:8080`.
- **Username** and **Password**: your account credentials. These fields support your password manager.

An Xtream catalog refresh normally makes six panel requests for the categories and listings of Live, Movies and Series. Guide updates, account checks and details such as episodes are separate requests.

Opening Browse uses the saved catalog. In playlist management, schedule the catalog and guide independently every 6, 12, 24 or 48 hours, or switch either off. Both default to 04:00 and 16:00 on the server clock for hosted playlists or the device clock for local Android playlists. Background jobs may run later, for example during playback.

:::tip
If login fails with an HTTP 404, double check the server address and port. Some panels also reject unknown apps. You can change the request User-Agent under [Settings](/guide/settings#network).
:::

## M3U or M3U8 URL

Enter the playlist URL, and optionally an XMLTV EPG URL. If you paste a `get.php` link, OpenTV recognizes that it is served by an Xtream panel and offers to upgrade it to the richer Xtream mode automatically.

For flat M3U playlists, OpenTV classifies content using layered signals so that series served as plain streams do not pollute the Live tab and separator rows are dropped. If a category is mis-tagged, you can re-type it by hand.

## Local file

Pick a `.m3u` or `.m3u8` file from your device storage.

## Refreshing

Opening Browse never starts a playlist update. By default, OpenTV checks both the catalog and the TV guide at **04:00 and 16:00**. Each source can have a different schedule. Choose every 6, 12, 24 or 48 hours, or turn off automatic updates for either part. The preferred hour anchors the schedule. For example, a 12-hour interval starting at 07:00 gives you 07:00 and 19:00.

### Server playlists

Open the playlist menu in the web client and choose **Refresh and schedule** as an administrator. This also applies to the installed web app and Android devices connected to that server. The schedule uses the server's local time zone and continues when all clients are closed.

The server checks for due work once a minute and handles one playlist at a time. Active playback can delay a scheduled run by up to two hours. While a new catalog is being prepared, you can keep browsing, searching and opening favorites from the previous version. Use **Refresh now** to request an update. You can close the dialog while it runs.

### Standalone Android and Android TV

Use **Refresh schedule** in the local playlist menu. Android schedules updates in the background using the device's time zone. Network availability, battery, storage, sleep and playback can delay a run. The Wi-Fi option waits for an unmetered connection. You can also refresh manually.

A playlist imported from a file needs a new import to change its contents. Its linked XMLTV guide can still refresh automatically.

### Updating an existing installation

Keep the server data directory and install the Android update over the existing app. The new schedules apply automatically, including to sources already due. No database reset, playlist import or PWA reinstall is required. Close and reopen existing browser tabs and installed app windows to pick up the new client.
