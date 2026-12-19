import { ACCESS_TOKEN_STORAGE_KEY } from '../api/http';

// Private browser files are separate from the server's download queue. Only a
// successful, complete write gets a catalog entry. No file URLs or credentials
// belong in that entry or in the service worker cache.
const OWNER_KEY = 'opentv.offline.owner';
const CHANGE = 'opentv:offline';
const prefix = (folder: string) => `opentv.offline.${folder}.`;
const uuid = /^[a-f0-9-]{36}$/;
type Owner = { id: string; folder: string };
let authenticatedUser: string | null = null;
export type OfflineVideo = {
  folder: string; file: string; id: string; title: string; bytes: number;
};

function owner(): Owner | null {
  try {
    const value = JSON.parse(localStorage.getItem(OWNER_KEY) ?? 'null');
    return value && typeof value.id === 'string' && typeof value.folder === 'string' && uuid.test(value.folder)
      ? value : null;
  } catch {
    return null;
  }
}

function currentFolder() {
  try {
    return localStorage.getItem(ACCESS_TOKEN_STORAGE_KEY) ? owner()?.folder : undefined;
  } catch {
    return undefined;
  }
}

function changed() {
  window.dispatchEvent(new Event(CHANGE));
}

export function subscribeOffline(listener: () => void) {
  const receive = (event: StorageEvent) => {
    if (!event.key || event.key === ACCESS_TOKEN_STORAGE_KEY || event.key.startsWith('opentv.offline.')) listener();
  };
  window.addEventListener(CHANGE, listener);
  window.addEventListener('storage', receive);
  window.addEventListener('pageshow', listener);
  return () => {
    window.removeEventListener(CHANGE, listener);
    window.removeEventListener('storage', receive);
    window.removeEventListener('pageshow', listener);
  };
}

async function clearDirectory(folder: string) {
  const root = await navigator.storage.getDirectory();
  await root.removeEntry(`opentv-${folder}`, { recursive: true });
}

// Drop access synchronously. A new sign-in, even by the same person, gets a
// different directory so deletion can safely finish after they sign back in.
export function setOfflineOwner(userId: string | null) {
  authenticatedUser = userId;
  const old = owner();
  if (!old || old.id === userId) return;
  try {
    localStorage.removeItem(OWNER_KEY);
    changed();
    for (const key of Object.keys(localStorage)) {
      if (key.startsWith(prefix(old.folder))) localStorage.removeItem(key);
    }
    void clearDirectory(old.folder).catch(() => {});
  } catch {
    // Blocked or full browser storage must not interrupt authentication.
  }
}

export function offlineVideos(): OfflineVideo[] {
  const folder = currentFolder();
  if (!folder) return [];
  const videos: OfflineVideo[] = [];
  const start = prefix(folder);
  for (const key of Object.keys(localStorage)) {
    if (!key.startsWith(start)) continue;
    const file = key.slice(start.length);
    if (!uuid.test(file)) continue;
    try {
      const item = JSON.parse(localStorage.getItem(key) ?? 'null');
      if (typeof item?.id === 'string' && typeof item.title === 'string' &&
          Number.isSafeInteger(item.bytes) && item.bytes > 0) {
        videos.push({ folder, file, id: item.id, title: item.title, bytes: item.bytes });
      }
    } catch { /* One corrupt record should not hide the rest of the library. */ }
  }
  return videos;
}

export const hasOfflineVideos = () => offlineVideos().length > 0;

async function directory(folder: string, create = false) {
  const root = await navigator.storage.getDirectory();
  return root.getDirectoryHandle(`opentv-${folder}`, { create });
}

export async function removeOffline(video: OfflineVideo) {
  if (currentFolder() !== video.folder) return;
  try {
    const dir = await directory(video.folder);
    await dir.removeEntry(video.file);
  } catch (error) {
    // A user or the browser may already have evicted the file.
    if (!(error instanceof DOMException && error.name === 'NotFoundError')) throw error;
  }
  localStorage.removeItem(prefix(video.folder) + video.file);
  changed();
}

export async function offlineFile(video: OfflineVideo): Promise<Blob> {
  const visible = () => currentFolder() === video.folder &&
    localStorage.getItem(prefix(video.folder) + video.file);
  if (!visible()) throw new Error('Offline video unavailable');
  const handle = await (await directory(video.folder)).getFileHandle(video.file);
  const file = await handle.getFile();
  if (file.size !== video.bytes || !visible()) throw new Error('Offline video unavailable');
  // The download route returns application/octet-stream. Supply a media type
  // for common containers without buffering or copying a whole movie.
  const header = new Uint8Array(await file.slice(0, 256).arrayBuffer());
  return file.slice(0, file.size, containerType(header));
}

function containerType(header: Uint8Array): string {
  const signature = String.fromCharCode(...header);
  if (signature.startsWith('ftyp', 4)) return 'video/mp4';
  // WebM and Matroska share the EBML magic bytes. Check the DocType element.
  if (signature.startsWith('\x1a\x45\xdf\xa3')) {
    if (signature.includes('\x42\x82\x84webm')) return 'video/webm';
    if (signature.includes('\x42\x82\x88matroska')) return 'video/x-matroska';
  }
  return 'application/octet-stream';
}

export async function saveOffline(
  userId: string,
  item: { id: string; title: string; bytes: number },
  stream: ReadableStream<Uint8Array>,
  signal: AbortSignal,
  onProgress: (progress: number) => void,
) {
  // Only an explicit save creates owner metadata. A stale component cannot
  // claim the next account's library during sign-out or a cross-tab login.
  signal.throwIfAborted();
  if (userId !== authenticatedUser || !localStorage.getItem(ACCESS_TOKEN_STORAGE_KEY)) {
    throw new Error('Offline storage unavailable');
  }
  if (!owner()) {
    localStorage.setItem(OWNER_KEY, JSON.stringify({ id: userId, folder: crypto.randomUUID() }));
  }
  const folder = currentFolder();
  if (!folder || owner()?.id !== userId || !Number.isSafeInteger(item.bytes) || item.bytes <= 0) {
    throw new Error('Offline storage unavailable');
  }
  const file = crypto.randomUUID();
  const controller = new AbortController();
  const cancel = () => controller.abort();
  const checkOwner = () => { if (currentFolder() !== folder) cancel(); };
  const unsubscribe = subscribeOffline(checkOwner);
  signal.addEventListener('abort', cancel);
  let dir: FileSystemDirectoryHandle | undefined;
  try {
    dir = await directory(folder, true);
    const handle = await dir.getFileHandle(file, { create: true });
    const output = await handle.createWritable();
    let received = 0;
    const count = new TransformStream<Uint8Array, Uint8Array>({
      transform(chunk, destination) {
        received += chunk.byteLength;
        if (received > item.bytes) throw new Error('Unexpected size');
        onProgress(received / item.bytes);
        destination.enqueue(chunk);
      },
      flush() {
        if (received !== item.bytes) throw new Error('Incomplete file');
      },
    });
    await stream.pipeThrough(count).pipeTo(output, { signal: controller.signal });
    checkOwner();
    controller.signal.throwIfAborted();
    localStorage.setItem(prefix(folder) + file, JSON.stringify({
      id: item.id, title: item.title, bytes: received,
    }));
    changed();
  } catch (error) {
    await dir?.removeEntry(file).catch(() => {});
    if (currentFolder() !== folder) await clearDirectory(folder).catch(() => {});
    throw error;
  } finally {
    signal.removeEventListener('abort', cancel);
    unsubscribe();
  }
}
