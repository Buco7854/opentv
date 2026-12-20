import {
  Dispatch, SetStateAction, useCallback, useEffect, useMemo, useRef, useState, useSyncExternalStore,
} from 'react';
import { api, Channel, Download, DownloadStatus, ListingPage, Programme } from './api';
import { GENERIC, errorMessage, reportError } from './errors';
import { t } from './i18n';
import { watchProgressStore } from './watchProgress';

const DEFAULT_PAGE_SIZE = 50;

export interface ResourceState<T> {
  data: T | null;
  error: string | null;
  loading: boolean;
  set: Dispatch<SetStateAction<T | null>>;
  reload: () => void;
}

/** Mutable sections retain useful data on refresh; a mutation supersedes pending reads. */
export function useResource<T>(
  load: () => Promise<T>,
  enabled = true,
  describeError: (cause: unknown) => string = errorMessage,
): ResourceState<T> {
  const [data, setData] = useState<T | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [loading, setLoading] = useState(enabled);
  const [attempt, setAttempt] = useState(0);
  const generation = useRef(0);
  const owner = useRef(load);
  useEffect(() => {
    if (!enabled) { setLoading(false); return; }
    if (owner.current !== load) { owner.current = load; setData(null); }
    const request = ++generation.current;
    setLoading(true);
    setError(null);
    load().then((next) => {
      if (request === generation.current) { setData(next); setLoading(false); }
    }, (cause: unknown) => {
      if (request === generation.current) { setError(describeError(cause)); setLoading(false); }
    });
    return () => { generation.current++; };
  }, [load, enabled, attempt, describeError]);
  const set = useCallback<Dispatch<SetStateAction<T | null>>>((next) => {
    generation.current++;
    setData(next);
    setError(null);
    setLoading(false);
  }, []);
  const reload = useCallback(() => setAttempt((current) => current + 1), []);
  return { data, error, loading, set, reload };
}

/** Server page size (OPENTV_PAGE_SIZE), fetched once per session. */
class PageSizeStore {
  private size = DEFAULT_PAGE_SIZE;
  private generation = 0;
  private readonly listeners = new Set<() => void>();

  readonly subscribe = (listener: () => void) => {
    this.listeners.add(listener);
    return () => this.listeners.delete(listener);
  };

  readonly getSnapshot = () => this.size;

  setAllowed(allowed: boolean) {
    this.generation++;
    this.publish(DEFAULT_PAGE_SIZE);
    if (!allowed) return;
    const generation = this.generation;
    api.settings()
      .then(({ pageSize }) => {
        if (generation !== this.generation) return;
        this.publish(pageSize > 0 ? pageSize : DEFAULT_PAGE_SIZE);
      })
      // Nobody asked for this and the default page size is a working answer. The three
      // silent catches in this file are all of that shape: a background read whose only
      // consequence is a less decorated list, on a screen that reports its own failure.
      .catch(() => {});
  }

  private publish(size: number) {
    if (size === this.size) return;
    this.size = size;
    this.listeners.forEach((listener) => listener());
  }
}

const pageSizeStore = new PageSizeStore();

export function setServerSettingsAllowed(allowed: boolean) {
  pageSizeStore.setAllowed(allowed);
}

export function usePageSize(): number {
  return useSyncExternalStore(pageSizeStore.subscribe, pageSizeStore.getSnapshot);
}

/** Client-side pagination; changing `resetKey` (group/query/tab) jumps back to page one. */
export function usePaged<T>(items: T[], resetKey: unknown): {
  pageItems: T[]; page: number; pages: number; setPage: (page: number) => void;
} {
  const pageSize = usePageSize();
  const [page, setPage] = useState(0);
  // State updates during render make concurrent rendering unpredictable.
  useEffect(() => setPage(0), [resetKey]);
  const pages = Math.max(1, Math.ceil(items.length / pageSize));
  const current = Math.min(page, pages - 1);
  const pageItems = useMemo(
    () => (pages > 1 ? items.slice(current * pageSize, (current + 1) * pageSize) : items),
    [items, current, pages, pageSize],
  );
  const turnPage = useCallback((next: number) => {
    setPage(next);
    window.scrollTo({ top: 0 });
  }, []);
  return { pageItems, page: current, pages, setPage: turnPage };
}

/**
 * Server-backed pagination. The reset key names the listing (category/filter/season), while
 * the current page determines the LIMIT/OFFSET passed to its loader.
 */
export function useServerPaged<T>(
  loader: (offset: number, limit: number, signal: AbortSignal) => Promise<ListingPage<T>>,
  resetKey: unknown,
): {
  pageItems: T[];
  data: ListingPage<T> | null;
  total: number;
  page: number;
  pages: number;
  setPage: (page: number) => void;
  error: string | null;
  loading: boolean;
  reload: () => void;
} {
  const pageSize = usePageSize();
  const [position, setPosition] = useState({ key: resetKey, page: 0 });
  const page = Object.is(position.key, resetKey) ? position.page : 0;
  useEffect(() => {
    setPosition((current) => (
      Object.is(current.key, resetKey) ? current : { key: resetKey, page: 0 }
    ));
  }, [resetKey]);
  const request = useAsync(
    async signal => ({ page, resetKey, pageSize, result: await loader(page * pageSize, pageSize, signal) }),
    [resetKey, page, pageSize],
  );
  const response = request.data;
  const result = response?.page === page && response.pageSize === pageSize &&
    Object.is(response.resetKey, resetKey) ? response.result : null;
  const total = result?.total ?? 0;
  const pages = Math.max(1, Math.ceil(total / pageSize));
  useEffect(() => {
    if (result && page >= pages) {
      setPosition({ key: resetKey, page: pages - 1 });
    }
  }, [result, page, pages, resetKey]);
  const turnPage = useCallback((next: number) => {
    setPosition({ key: resetKey, page: next });
    window.scrollTo({ top: 0 });
  }, [resetKey]);
  return {
    pageItems: result?.items ?? [],
    data: result,
    total,
    page,
    pages,
    setPage: turnPage,
    error: request.error,
    loading: request.loading || (response != null && result == null),
    reload: request.reload,
  };
}

/** Load-once helper with a reload trigger. */
export function useAsync<T>(fn: (signal: AbortSignal) => Promise<T>, deps: unknown[]): {
  data: T | null; error: string | null; loading: boolean; reload: () => void;
} {
  const [data, setData] = useState<T | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [loading, setLoading] = useState(true);
  const [tick, setTick] = useState(0);
  const latest = useRef(fn);
  latest.current = fn;
  useEffect(() => {
    const controller = new AbortController();
    // Route parameters identify the result. Never render a previous route's
    // data while its replacement is loading (especially for playback routes).
    setData(null);
    setLoading(true);
    setError(null);
    latest.current(controller.signal).then(
      (next) => {
        if (!controller.signal.aborted) {
          setData(next);
          setLoading(false);
        }
      },
      (cause: unknown) => {
        if (!controller.signal.aborted) {
          // Same words a toast would use: LoadFailed is the inline surface for this one.
          setError(errorMessage(cause));
          setLoading(false);
        }
      },
    );
    return () => controller.abort();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [...deps, tick]);
  const reload = useCallback(() => setTick((t) => t + 1), []);
  return { data, error, loading, reload };
}

/** tvg ids with guide data, for canShowGuide(). */
export function useGuideIds(
  playlistId: number,
  tvgIds: string[],
): { guideIds: Set<string>; reload: () => void } {
  const scopeKey = JSON.stringify(tvgIds);
  const { data, reload } = useAsync(
    () => tvgIds.length === 0 ? Promise.resolve([]) : api.guideIds(playlistId, tvgIds),
    [playlistId, scopeKey],
  );
  const guideIds = useMemo(() => new Set(data ?? []), [data]);
  return { guideIds, reload };
}

const isActiveDownload = (d: Download) =>
  d.active && (d.status === DownloadStatus.QUEUED || d.status === DownloadStatus.RUNNING);

interface DownloadSnapshot { items: Download[]; loaded: boolean; error: string | null }

const same = (a: Download[], b: Download[]) =>
  a.length === b.length && a.every((item, index) => {
    const other = b[index];
    return other !== undefined
      && item.id === other.id
      && item.status === other.status
      && item.active === other.active
      && item.suspended === other.suspended
      && item.downloadedBytes === other.downloadedBytes
      && item.totalBytes === other.totalBytes
      && item.fileToken === other.fileToken
      && item.fileTokenExpiresAtMs === other.fileTokenExpiresAtMs;
  });

/**
 * One external store owns download polling for the entire app. Previously each
 * mounted consumer ran an independent polling loop (normally the dock plus the
 * current screen), producing duplicate requests and inconsistent snapshots.
 */
class DownloadPollingStore {
  private snapshot: DownloadSnapshot = { items: [], loaded: false, error: null };
  private readonly listeners = new Set<() => void>();
  private activeConsumers = 0;
  private timer: ReturnType<typeof setTimeout> | undefined;
  private request: Promise<void> | null = null;
  private generation = 0;

  readonly subscribe = (listener: () => void) => {
    this.listeners.add(listener);
    return () => this.listeners.delete(listener);
  };

  readonly getSnapshot = () => this.snapshot;

  activate(): () => void {
    this.activeConsumers++;
    if (this.activeConsumers === 1) void this.refresh();
    return () => {
      this.activeConsumers = Math.max(0, this.activeConsumers - 1);
      if (this.activeConsumers === 0) clearTimeout(this.timer);
    };
  }

  readonly refresh = async (): Promise<void> => {
    clearTimeout(this.timer);
    if (this.request) return this.request;
    const generation = this.generation;
    this.request = api.downloads()
      .then((downloads) => {
        if (generation !== this.generation) return;
        this.publish({ items: downloads, loaded: true, error: null });
      })
      .catch((cause: unknown) => {
        // Preserve the last usable snapshot across transient network failures.
        if (generation !== this.generation) return;
        this.publish({ ...this.snapshot, error: errorMessage(cause) });
      })
      .finally(() => {
        this.request = null;
        if (generation !== this.generation && this.activeConsumers > 0) {
          void this.refresh();
          return;
        }
        if (this.activeConsumers > 0) {
          const delay = this.snapshot.items.some(isActiveDownload) ? 2000 : 15000;
          this.timer = setTimeout(() => void this.refresh(), delay);
        }
      });
    return this.request;
  };

  clear(): void {
    clearTimeout(this.timer);
    this.generation++;
    this.snapshot = { items: [], loaded: false, error: null };
    this.listeners.forEach((listener) => listener());
    if (this.activeConsumers > 0 && !this.request) void this.refresh();
  }

  private publish(next: DownloadSnapshot) {
    const current = this.snapshot;
    if (current.loaded === next.loaded
      && current.error === next.error
      && same(current.items, next.items)) return;
    this.snapshot = next;
    this.listeners.forEach((listener) => listener());
  }
}

const downloadStore = new DownloadPollingStore();

/** Drop user-owned snapshots immediately when the authenticated user changes. */
export const clearUserActivitySnapshots = () => {
  downloadStore.clear();
  watchProgressStore.clear();
};

/** Shared downloads snapshot. Pass enabled=false while a covered screen is inactive. */
export function useDownloads(enabled = true): {
  list: Download[];
  byContentId: Map<string, Download>;
  loaded: boolean;
  error: string | null;
  refresh: () => void;
} {
  const { items, loaded, error } = useSyncExternalStore(
    downloadStore.subscribe, downloadStore.getSnapshot,
  );
  useEffect(() => {
    if (!enabled) return;
    return downloadStore.activate();
  }, [enabled]);

  const byContentId = useMemo(() => new Map(
    items
      .filter((d) => d.status !== DownloadStatus.CANCELLED && d.status !== DownloadStatus.FAILED)
      .map((d) => [d.contentId, d]),
  ), [items]);
  return {
    list: items, byContentId, loaded, error, refresh: () => { void downloadStore.refresh(); },
  };
}

/** Stable content ids favorited by the current user in one playlist. */
export function useFavorites(playlistId: number | null, resolveLive = false) {
  // Home uses the resolved endpoint once for both the live row and favorite buttons.
  const [live, setLive] = useState<Channel[] | null>(null);
  const [loadedPlaylist, setLoadedPlaylist] = useState<number | null>(null);
  const [contentIds, setContentIds] = useState<Set<string>>(new Set());
  useEffect(() => {
    let active = true;
    setContentIds(new Set());
    setLoadedPlaylist(null);
    setLive(null);
    if (playlistId == null) return () => { active = false; };
    const load = async () => {
      if (resolveLive) {
        const resolved = await api.favoritesResolved(playlistId);
        if (!active) return;
        setLive(resolved.live.slice(0, 6));
        setContentIds(new Set([...resolved.live, ...resolved.movies, ...resolved.series].map(x => x.contentId)));
      } else {
        const rows = await api.favorites(playlistId);
        if (active) setContentIds(new Set(rows.map(x => x.contentId)));
      }
      if (active) setLoadedPlaylist(playlistId);
    };
    void load().catch(() => { if (active && resolveLive) setLive([]); });
    return () => { active = false; };
  }, [playlistId, resolveLive]);
  const contentIdsRef = useRef(contentIds);
  contentIdsRef.current = contentIds;
  const toggle = useCallback((contentId: string) => {
    if (playlistId == null) return;
    const adding = !contentIdsRef.current.has(contentId);
    setContentIds((old) => {
      const next = new Set(old);
      if (adding) next.add(contentId); else next.delete(contentId);
      return next;
    });
    const request = adding
      ? api.addFavorite(playlistId, contentId)
      : api.removeFavorite(playlistId, contentId);
    request.catch((cause: unknown) => {
      setContentIds((old) => {
        const next = new Set(old);
        if (adding) next.delete(contentId); else next.add(contentId);
        return next;
      });
      reportError(cause, { [GENERIC]: () => t('favorites.saveFailed') });
    });
  }, [playlistId]);
  return { favoriteContentIds: contentIds, toggleFavorite: toggle, live, ready: loadedPlaylist === playlistId && playlistId != null };
}

/** Stable content id -> watched fraction, from the current user's resume points. */
export function useWatchProgress(enabled = true): Map<string, number> {
  const map = useSyncExternalStore(watchProgressStore.subscribe, watchProgressStore.getSnapshot);
  useEffect(() => {
    if (!enabled) return;
    const load = () => { void watchProgressStore.refresh().catch(() => {}); };
    const onVisible = () => { if (document.visibilityState === 'visible') load(); };
    load();
    document.addEventListener('visibilitychange', onVisible);
    return () => {
      document.removeEventListener('visibilitychange', onVisible);
    };
  }, [enabled]);
  return map;
}

/** Only poll guide data for the channels currently displayed. */
export function useNowAiring(playlistId: number, decorationTvgIds: string[]) {
  const [nowAiring, setNowAiring] = useState<Record<string, Programme>>({});
  const decorationScopeKey = JSON.stringify(decorationTvgIds);
  // Keep "now airing" rows fresh during long sessions.
  useEffect(() => {
    if (decorationTvgIds.length === 0) {
      setNowAiring({});
      return;
    }
    let cancelled = false;
    setNowAiring({});
    const load = () => api.nowAiring(playlistId, decorationTvgIds)
      .then((d) => { if (!cancelled) setNowAiring(d); })
      .catch(() => {});
    load();
    const timer = setInterval(load, 60_000);
    return () => { cancelled = true; clearInterval(timer); };
  // The serialized scope is stable while an unchanged page re-renders.
  // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [playlistId, decorationScopeKey]);

  return nowAiring;
}
