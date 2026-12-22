import { beforeEach, describe, expect, it, vi } from 'vitest';
import { setBrowserAccessToken } from './api/http';
import { primePlaylists } from './library';
import { prefetchRouteScreen } from './prefetch';
import { warmSignedInShell } from './shellWarmup';

vi.mock('./library', () => ({ primePlaylists: vi.fn() }));
vi.mock('./prefetch', () => ({ prefetchRouteScreen: vi.fn() }));

describe('signed-in shell warmup', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    localStorage.clear();
    setBrowserAccessToken(null);
  });

  it('starts the route screen and the playlist catalog for a stored session', () => {
    setBrowserAccessToken('saved-session');
    warmSignedInShell('/browse/2');
    expect(prefetchRouteScreen).toHaveBeenCalledWith('/browse/2');
    expect(primePlaylists).toHaveBeenCalledTimes(1);
  });

  it('fetches nothing for a visitor without a session', () => {
    warmSignedInShell('/browse/2');
    expect(prefetchRouteScreen).not.toHaveBeenCalled();
    expect(primePlaylists).not.toHaveBeenCalled();
  });

  it('does not probe the network while opening saved videos offline', () => {
    const online = vi.spyOn(navigator, 'onLine', 'get').mockReturnValue(false);
    try {
      setBrowserAccessToken('saved-session');
      warmSignedInShell('/');
      expect(prefetchRouteScreen).not.toHaveBeenCalled();
      expect(primePlaylists).not.toHaveBeenCalled();
    } finally {
      online.mockRestore();
    }
  });

  it('leaves public screens outside the library shell alone', () => {
    setBrowserAccessToken('saved-session');
    for (const path of ['/login', '/login/device', '/setup', '/activate', '/link', '/offline']) {
      warmSignedInShell(path);
    }
    expect(prefetchRouteScreen).not.toHaveBeenCalled();
    expect(primePlaylists).not.toHaveBeenCalled();
  });
});
