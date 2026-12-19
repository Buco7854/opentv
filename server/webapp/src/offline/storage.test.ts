import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { ACCESS_TOKEN_STORAGE_KEY } from '../api/http';
import { hasOfflineVideos, offlineFile, offlineVideos, removeOffline, saveOffline, setOfflineOwner } from './storage';

const folders = new Map<string, Map<string, Uint8Array>>();
const sample = { id: 'download-1', title: 'The film', bytes: 12 };
const media = [0, 0, 0, 1, 102, 116, 121, 112, 1, 2, 3, 4];

function body(parts: number[][]) {
  return new ReadableStream<Uint8Array>({
    start(controller) {
      parts.forEach(chunk => controller.enqueue(new Uint8Array(chunk)));
      controller.close();
    },
  });
}

function fakeDirectory(files: Map<string, Uint8Array>) {
  return {
    removeEntry: async (name: string) => { files.delete(name); },
    getFileHandle: async (name: string) => ({
      createWritable: async () => {
        const bytes: number[] = [];
        return new WritableStream<Uint8Array>({
          write(chunk) { bytes.push(...chunk); },
          close() { files.set(name, new Uint8Array(bytes)); },
        });
      },
      getFile: async () => {
        const bytes = files.get(name)!;
        return new File([new Uint8Array(bytes)], name);
      },
    }),
  };
}

beforeEach(() => {
  folders.clear();
  localStorage.clear();
  localStorage.setItem(ACCESS_TOKEN_STORAGE_KEY, 'original-token');
  Object.defineProperty(navigator, 'storage', {
    configurable: true,
    value: {
      getDirectory: async () => ({
        getDirectoryHandle: async (name: string) => {
          if (!folders.has(name)) folders.set(name, new Map());
          return fakeDirectory(folders.get(name)!);
        },
        removeEntry: async (name: string) => { folders.delete(name); },
      }),
    },
  });
  setOfflineOwner('alice');
});
afterEach(() => {
  Reflect.deleteProperty(navigator, 'storage');
  localStorage.clear();
});

describe('private offline copies', () => {
  it('streams a complete file and stores only display metadata', async () => {
    const progress = vi.fn();
    const item = { ...sample, fileToken: 'secret-capability' };
    await saveOffline('alice', item, body([media.slice(0, 6), media.slice(6)]), new AbortController().signal, progress);
    expect(progress.mock.calls).toEqual([[0.5], [1]]);
    expect(offlineVideos()).toEqual([expect.objectContaining(sample)]);
    expect(JSON.stringify(localStorage)).not.toContain('secret-capability');
    expect(JSON.stringify(localStorage).match(/original-token/g)).toHaveLength(1);
    const video = offlineVideos()[0]!;
    const file = await offlineFile(video);
    expect(file.type).toBe('video/mp4');
    expect(file.size).toBe(12);
    await removeOffline(video);
    expect(hasOfflineVideos()).toBe(false);
    expect([...folders.values()][0]?.size).toBe(0);
    await expect(offlineFile(video)).rejects.toThrow();
  });

  it.each([['webm', 'video/webm'], ['matroska', 'video/x-matroska']])('recognizes the %s container', async (doc, mime) => {
    const bytes = [0x1a, 0x45, 0xdf, 0xa3, 0x83 + doc.length, 0x42, 0x82, 0x80 + doc.length,
      ...new TextEncoder().encode(doc)];
    await saveOffline('alice', { ...sample, bytes: bytes.length }, body([bytes]), new AbortController().signal, vi.fn());
    expect((await offlineFile(offlineVideos()[0]!)).type).toBe(mime);
  });

  it.each([11, 13])('rejects a response of %i bytes without committing anything', async n => {
    const save = saveOffline('alice', sample, body([new Array(n).fill(0)]), new AbortController().signal, vi.fn());
    await expect(save).rejects.toThrow();
    expect(hasOfflineVideos()).toBe(false);
    expect([...folders.values()][0]?.size).toBe(0);
  });

  it('cancels a pending write without losing earlier saves', async () => {
    const controller = new AbortController();
    await saveOffline('alice', sample, body([media]), controller.signal, vi.fn());
    const first = offlineVideos();
    const save = saveOffline('alice', { ...sample, id: 'later' }, body([media.slice(0, 6), media.slice(6)]),
      controller.signal, () => controller.abort());
    await expect(save).rejects.toMatchObject({ name: 'AbortError' });
    expect(offlineVideos()).toEqual(first);
    expect([...folders.values()][0]?.size).toBe(1);
  });

  it('does not publish a file when the owner changes before the writer closes', async () => {
    const save = saveOffline('alice', sample, body([media]), new AbortController().signal, () => {
      setOfflineOwner('bob');
    });
    await expect(save).rejects.toThrow();
    expect(hasOfflineVideos()).toBe(false);
    expect([...folders.keys()]).toEqual([]);
  });

  it('hides files without the bearer and purges the old directory on sign-out or account change', async () => {
    await saveOffline('alice', sample, body([media]), new AbortController().signal, vi.fn());
    const old = offlineVideos()[0]!;
    setOfflineOwner('alice');
    expect(hasOfflineVideos()).toBe(true);
    localStorage.removeItem(ACCESS_TOKEN_STORAGE_KEY);
    expect(hasOfflineVideos()).toBe(false);
    await expect(offlineFile(old)).rejects.toThrow();
    setOfflineOwner(null);
    localStorage.setItem(ACCESS_TOKEN_STORAGE_KEY, 'replacement-token');
    setOfflineOwner('alice');
    await saveOffline('alice', sample, body([media]), new AbortController().signal, vi.fn());
    expect(offlineVideos()[0]?.folder).not.toBe(old.folder);
    expect(folders.size).toBe(1);
    await expect(offlineFile(old)).rejects.toThrow();
    setOfflineOwner('bob');
    expect(hasOfflineVideos()).toBe(false);
    expect(JSON.stringify(localStorage)).not.toContain(sample.title);
    await expect(saveOffline('alice', sample, body([media]), new AbortController().signal, vi.fn())).rejects.toThrow();
    expect(folders.size).toBe(0);
  });
});
