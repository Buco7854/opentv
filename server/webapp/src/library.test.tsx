import { render } from '@testing-library/react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { api, Playlist } from './api';
import {
  ApiError, proxyCookiesEnabled, setBrowserAccessToken, setProxyCookiesEnabled,
} from './api/http';
import { LibraryProvider, primePlaylists, useLibrary } from './library';

const playlist = (id: number, name: string): Playlist => ({
  id, name, mode: 'url', hasXtreamPanel: false, lastRefreshedMs: 0, channelCount: 1,
});

function Names() {
  const { playlists, error } = useLibrary();
  if (error) return <p>failed</p>;
  return <p>{playlists === null ? 'pending' : playlists.map(({ name }) => name).join(',')}</p>;
}

const renderLibrary = () => render(<LibraryProvider><Names /></LibraryProvider>);

describe('LibraryProvider startup read', () => {
  beforeEach(() => {
    vi.restoreAllMocks();
    localStorage.clear();
    setBrowserAccessToken(null);
    vi.spyOn(api, 'playlists');
  });

  it('reuses the read started alongside session discovery instead of chaining a second one', async () => {
    setBrowserAccessToken('session-a');
    vi.mocked(api.playlists).mockResolvedValue([playlist(1, 'Evening library')]);

    primePlaylists();
    // The early read must not be able to sign the user out: /auth/me decides the session.
    expect(api.playlists).toHaveBeenCalledWith({ broadcastAuthFailure: false });

    const view = renderLibrary();
    expect(await view.findByText('Evening library')).toBeTruthy();
    expect(api.playlists).toHaveBeenCalledTimes(1);
  });

  it('uses an early read at most once, so a remounted shell reads current playlists', async () => {
    setBrowserAccessToken('session-a');
    vi.mocked(api.playlists)
      .mockResolvedValueOnce([playlist(1, 'Before')])
      .mockResolvedValueOnce([playlist(1, 'After')]);

    primePlaylists();
    const first = renderLibrary();
    expect(await first.findByText('Before')).toBeTruthy();
    first.unmount();

    const second = renderLibrary();
    expect(await second.findByText('After')).toBeTruthy();
    expect(api.playlists).toHaveBeenCalledTimes(2);
    expect(api.playlists).toHaveBeenLastCalledWith();
  });

  it('discards an early read made with a bearer that has since been replaced', async () => {
    setBrowserAccessToken('session-a');
    vi.mocked(api.playlists)
      .mockResolvedValueOnce([playlist(1, 'Account A')])
      .mockResolvedValueOnce([playlist(2, 'Account B')]);

    primePlaylists();
    setBrowserAccessToken('session-b');

    const view = renderLibrary();
    expect(await view.findByText('Account B')).toBeTruthy();
    expect(view.queryByText('Account A')).toBeNull();
    expect(api.playlists).toHaveBeenCalledTimes(2);
    expect(api.playlists).toHaveBeenLastCalledWith();
  });

  it('falls back to an ordinary read, with authentication broadcasts, when the early one fails', async () => {
    setBrowserAccessToken('session-a');
    vi.mocked(api.playlists)
      .mockRejectedValueOnce(new ApiError('offline', 0, 'network'))
      .mockResolvedValueOnce([playlist(1, 'Recovered')]);

    primePlaylists();
    const view = renderLibrary();
    expect(await view.findByText('Recovered')).toBeTruthy();
    expect(api.playlists).toHaveBeenLastCalledWith();
  });

  it('does not make the viewer wait through a second full timeout', async () => {
    setBrowserAccessToken('session-a');
    vi.mocked(api.playlists).mockRejectedValue(new ApiError('timeout', 0, 'timeout'));
    primePlaylists();
    expect(await renderLibrary().findByText('failed')).toBeTruthy();
    expect(api.playlists).toHaveBeenCalledOnce();
  });

  it('ignores an early read that is too old to describe the library being opened', async () => {
    setBrowserAccessToken('session-a');
    vi.mocked(api.playlists)
      .mockResolvedValueOnce([playlist(1, 'Stale')])
      .mockResolvedValueOnce([playlist(1, 'Fresh')]);

    primePlaylists(Date.now() - 60_000);
    const view = renderLibrary();
    expect(await view.findByText('Fresh')).toBeTruthy();
    expect(api.playlists).toHaveBeenCalledTimes(2);
  });

  it('leaves 419 proxy-cookie discovery to the authentication reads', async () => {
    sessionStorage.clear();
    setBrowserAccessToken('session-a');
    const fetch = vi.spyOn(globalThis, 'fetch')
      .mockResolvedValueOnce(new Response(JSON.stringify({ code: 'proxy' }), {
        status: 419, headers: { 'Content-Type': 'application/json' },
      }))
      .mockResolvedValueOnce(new Response(JSON.stringify([playlist(1, 'Behind the proxy')]), {
        status: 200, headers: { 'Content-Type': 'application/json' },
      }));

    // Started before /auth/capabilities or /auth/me has discovered that the proxy wants cookies.
    primePlaylists();
    await vi.waitFor(() => expect(fetch).toHaveBeenCalledTimes(1));
    // No cookie probe for a catalog read, and no cookie choice recorded on its behalf.
    expect(fetch.mock.calls[0]?.[1]?.credentials).toBe('omit');
    expect(proxyCookiesEnabled()).toBe(false);

    // Discovery on the authentication reads enables cookies; the shell then reads again with them.
    setProxyCookiesEnabled(true);
    const view = renderLibrary();
    expect(await view.findByText('Behind the proxy')).toBeTruthy();
    expect(fetch).toHaveBeenCalledTimes(2);
    expect(fetch.mock.calls[1]?.[0]).toBe('/api/v1/playlists');
    expect(fetch.mock.calls[1]?.[1]?.credentials).toBe('same-origin');
    sessionStorage.clear();
  });

  it('starts nothing without a stored bearer', () => {
    primePlaylists();
    expect(api.playlists).not.toHaveBeenCalled();
  });
});
