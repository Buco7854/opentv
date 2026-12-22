# Downloads

Save movies and episodes to your Android device for offline viewing. For the browser and installed web app, follow [Watch offline](/guide/webclient#watch-offline).

## Starting a download

Open a movie or episode detail page and choose to download it. Progress appears in a notification and in the downloads manager inside the app.

## Pause, resume and delete

Tap a running download to pause it, and long press to delete it. Resuming uses byte ranges when the provider supports them. Otherwise the transfer may need to start over.

If you deleted a file outside OpenTV, tap the trash icon in **Downloads** and
confirm. If Android cannot verify that the file is gone, choose **Remove from
list** to clear the entry. This leaves any remaining file on the device.
Resetting the download folder changes where future downloads go.

## Choosing where files go

By default, downloads are kept in the app's private storage. You can pick any folder instead, which makes the files visible to other apps and keeps them even if you uninstall OpenTV. A custom folder applies to new downloads.

If you change the folder later, you can move existing completed downloads into the new location from [Settings](/guide/settings#downloads).

## Connection-aware transfers

For local playlists, Android's automatic mode uses the connection limit reported by the exact Xtream subscription matching the download URL. If the limit is above one, OpenTV reserves one slot for playback. If the limit is one or unknown, it allows one transfer and yields to playback on the same host. You can set a fixed transfer limit in Settings. Fixed limits also yield to playback on that host.

Other devices and apps may use the same subscription independently. Leave room for them when choosing a limit.

## Downloads from an OpenTV server

Server-source downloads are still stored on this Android device. The server
starts fetching from the provider, and the device starts pulling as soon as the
growing server file has usable bytes; both transfers continue as one pipelined
operation and one progress entry.

The server copy is kept by default because another user may share it. Each
connected server has a **Remove from server after download** option; turn it on
only if you want the app to delete your server association after the local byte
counts and server `DONE` state agree.
