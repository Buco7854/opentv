import { readFileSync } from 'node:fs';
import { runInNewContext } from 'node:vm';
import { describe, expect, it, vi } from 'vitest';

const origin = 'https://tv.example';
const cacheName = 'opentv-shell-build';
const shell = { '/index.html': 'sha256-html', '/assets/main-12345678.js': 'sha256-code' };

function worker() {
  const handlers = new Map<string, (event: unknown) => void>();
  const fetch = vi.fn();
  const addAll = vi.fn();
  const caches = {
    open: vi.fn().mockResolvedValue({ addAll }),
    keys: vi.fn().mockResolvedValue(['other-app', 'opentv-shell-old', cacheName]),
    match: vi.fn().mockResolvedValue('cached'),
    delete: vi.fn(),
  };
  const clients = { claim: vi.fn() };
  runInNewContext(readFileSync('src/pwa/worker.js', 'utf8'), {
    REVISION: 'build', SHELL: shell, URL, fetch, caches, setTimeout, clearTimeout,
    Request: class {
      constructor(readonly url: string, readonly options: RequestInit) {}
    },
    self: {
      location: { origin }, clients,
      addEventListener: (name: string, cb: (event: unknown) => void) => handlers.set(name, cb),
    },
  });
  const send = (name: string, request?: Partial<Request>) => {
    let result: Promise<unknown> | undefined;
    const save = (promise: Promise<unknown>) => { result = promise; };
    handlers.get(name)!({ request, respondWith: save, waitUntil: save });
    return result;
  };
  const load = (path: string, init?: RequestInit) => send('fetch', {
    url: new URL(path, origin).href, mode: init?.mode, method: init?.method ?? 'GET',
    headers: new Headers(init?.headers),
  });
  return { send, load, fetch, caches, addAll, clients };
}

describe('OpenTV offline shell', () => {
  it('installs only the build manifest, verifies bytes, and cleans up only prior OpenTV shells', async () => {
    const { send, addAll, caches, clients } = worker();
    await send('install');
    expect(caches.open).toHaveBeenCalledWith(cacheName);
    expect(addAll).toHaveBeenCalledWith(Object.entries(shell).map(([url, integrity]) => ({
      url, options: { integrity, cache: 'reload', redirect: 'error', credentials: 'same-origin' },
    })));
    await send('activate');
    expect(caches.delete.mock.calls).toEqual([['opentv-shell-old']]);
    expect(clients.claim).toHaveBeenCalledOnce();
  });

  it('forwards a departing player’s keepalive directly, without caching or replaying it', async () => {
    const { send, fetch, caches } = worker();
    const request = new Request(origin + '/api/v1/playback/lease/solo', {
      method: 'DELETE', keepalive: true, headers: { Authorization: 'Bearer test' },
    });
    const response = new Response(null, { status: 204 });
    fetch.mockResolvedValue(response);
    await expect(send('fetch', request)).resolves.toBe(response);
    expect(send('fetch', new Request('https://other.example/api/v1/playback/lease/solo', request))).toBeUndefined();
    expect(send('fetch', new Request(origin + '/api/v1/auth/session', request))).toBeUndefined();
    expect(fetch).toHaveBeenCalledExactlyOnceWith(request);
    expect(caches.match).not.toHaveBeenCalled();
    expect(caches.open).not.toHaveBeenCalled();
  });

  it('ignores ordinary API calls, streams, signed URLs, foreign origins and credentialed reads', () => {
    const { load, fetch, caches } = worker();
    for (const path of ['/api/v1/auth/me', '/login', '/activate', '/img?key=cap', '/stream', '/assets/unrelated.js',
      '/assets/main-12345678.js?query', 'https://other.example/index.html']) {
      expect(load(path)).toBeUndefined();
      expect(load(path, { mode: 'navigate' })).toBeUndefined();
    }
    expect(load('/index.html', { method: 'POST' })).toBeUndefined();
    expect(load('/index.html', { headers: { Authorization: 'Bearer test' } })).toBeUndefined();
    expect(load('/index.html', { headers: { Range: 'bytes=0-' } })).toBeUndefined();
    expect(fetch).not.toHaveBeenCalled();
    expect(caches.match).not.toHaveBeenCalled();
  });

  it('prefers the network for navigation and never hides an HTTP error', async () => {
    const { load, fetch, caches } = worker();
    fetch.mockResolvedValueOnce({ status: 403 }).mockRejectedValue(new Error('offline'));
    await expect(load('/', { mode: 'navigate' })).resolves.toEqual({ status: 403 });
    expect(caches.match).not.toHaveBeenCalled();
    for (const path of ['/', '/offline', '/downloads', '/watch/123', '/browse/12?tab=movies']) {
      await expect(load(path, { mode: 'navigate' })).resolves.toBe('cached');
      expect(caches.match).toHaveBeenLastCalledWith('/index.html', { cacheName });
    }
  });

  it('opens the installed shell on a stalled navigation but keeps waiting after cache eviction', async () => {
    vi.useFakeTimers();
    try {
      const { load, fetch, caches } = worker();
      fetch.mockReturnValueOnce(new Promise(() => {}));
      const launch = load('/watch/123', { mode: 'navigate' });
      await vi.advanceTimersByTimeAsync(3000);
      await expect(launch).resolves.toBe('cached');
      caches.match.mockResolvedValueOnce(undefined);
      let resolve!: (value: string) => void;
      const network = new Promise<string>(done => { resolve = done; });
      fetch.mockReturnValueOnce(network);
      const uncached = load('/', { mode: 'navigate' });
      await vi.advanceTimersByTimeAsync(3000);
      resolve('network');
      await expect(uncached).resolves.toBe('network');
      expect(vi.getTimerCount()).toBe(0);
    } finally {
      vi.useRealTimers();
    }
  });

  it('serves precached assets offline and falls back to the network after eviction', async () => {
    const { load, fetch, caches } = worker();
    await expect(load('/assets/main-12345678.js')).resolves.toBe('cached');
    expect(fetch).not.toHaveBeenCalled();
    caches.match.mockResolvedValueOnce(undefined);
    fetch.mockResolvedValue('from network');
    await expect(load('/assets/main-12345678.js')).resolves.toBe('from network');
  });
});
