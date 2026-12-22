import {
  createContext, ReactNode, useCallback, useContext, useEffect, useRef, useState,
} from 'react';
import { api, Playlist } from './api';
import { ApiError, browserAccessToken } from './api/http';
import { errorMessage } from './errors';

// A primed read older than this is not reused. It only exists to overlap the startup round
// trips, which take seconds at worst; a sign-in screen or a retry in between takes longer.
const PRIMED_PLAYLISTS_TTL_MS = 30_000;

interface PrimedPlaylists { token: string; startedAtMs: number; request: Promise<Playlist[]> }
let primed: PrimedPlaylists | null = null;

/** Overlap the first catalog read with authentication. Only /auth/me decides the session. */
export function primePlaylists(now = Date.now()) {
  const token = browserAccessToken();
  if (!token) return;
  if (primed?.token === token && now - primed.startedAtMs < PRIMED_PLAYLISTS_TTL_MS) return;
  const request = api.playlists({ broadcastAuthFailure: false });
  // The viewer may never enter the library, for example when their session has expired.
  request.catch(() => {});
  primed = { token, startedAtMs: now, request };
  setTimeout(() => {
    if (primed?.request === request) primed = null;
  }, PRIMED_PLAYLISTS_TTL_MS);
}

function takePrimedPlaylists(now = Date.now()): Promise<Playlist[]> | null {
  const current = primed;
  primed = null;
  if (!current) return null;
  if (current.token !== browserAccessToken()) return null;
  if (now - current.startedAtMs >= PRIMED_PLAYLISTS_TTL_MS) return null;
  return current.request;
}

/** The shell's playlist read: the primed one when it is still valid, else a fresh request. */
async function loadPlaylists(): Promise<Playlist[]> {
  const early = takePrimedPlaylists();
  if (!early) return api.playlists();
  // A quick failure can precede proxy cookie discovery. Don't double a full timeout.
  return early.catch((error: unknown) => {
    if (error instanceof ApiError && error.code === 'timeout') throw error;
    return api.playlists();
  });
}

interface LibraryContextValue {
  playlists: Playlist[] | null;
  loading: boolean;
  error: string | null;
  reload: () => Promise<void>;
  rememberPlaylist: (playlist: Playlist) => void;
  forgetPlaylist: (playlistId: number) => void;
  playlistPanelOpen: boolean;
  setPlaylistPanelOpen: (open: boolean) => void;
}

const LibraryContext = createContext<LibraryContextValue | null>(null);

/**
 * Owns the playlist catalog used by the application shell.
 *
 * Screens still load their feature data independently, while this small
 * catalog is shared so navigation and route guards cannot disagree about
 * whether a playlist exists.
 */
export function LibraryProvider({ children }: { children: ReactNode }) {
  const [playlists, setPlaylists] = useState<Playlist[] | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [playlistPanelOpen, setPlaylistPanelOpen] = useState(false);
  const requestSequence = useRef(0);

  const reload = useCallback(async () => {
    const sequence = ++requestSequence.current;
    setLoading(true);
    setError(null);
    try {
      const next = await loadPlaylists();
      if (requestSequence.current === sequence) setPlaylists(next);
    } catch (cause) {
      if (requestSequence.current === sequence) {
        setError(errorMessage(cause));
      }
    } finally {
      if (requestSequence.current === sequence) setLoading(false);
    }
  }, []);

  useEffect(() => {
    void reload();
    return () => { requestSequence.current++; };
  }, [reload]);

  const rememberPlaylist = useCallback((playlist: Playlist) => {
    setError(null);
    setPlaylists((current) => {
      if (!current) return [playlist];
      const index = current.findIndex((item) => item.id === playlist.id);
      if (index < 0) return [...current, playlist];
      return current.map((item, itemIndex) => itemIndex === index ? playlist : item);
    });
  }, []);

  const forgetPlaylist = useCallback((playlistId: number) => {
    setPlaylists((current) => current?.filter((item) => item.id !== playlistId) ?? current);
  }, []);

  return (
    <LibraryContext.Provider value={{
      playlists,
      loading,
      error,
      reload,
      rememberPlaylist,
      forgetPlaylist,
      playlistPanelOpen,
      setPlaylistPanelOpen,
    }}>
      {children}
    </LibraryContext.Provider>
  );
}

export function useLibrary(): LibraryContextValue {
  const context = useContext(LibraryContext);
  if (!context) throw new Error('useLibrary must be used inside LibraryProvider');
  return context;
}
