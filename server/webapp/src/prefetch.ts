// Screens are lazy route boundaries, so the first visit to each pays a network round trip
// before anything renders - the "I clicked and nothing happened" second. The modules are
// small and the bundler caches them, so fetching the reachable ones while the browser is
// idle turns that visit into a local lookup.
//
// The player used to be the exception, being where hls.js and mpegts.js were bundled: too
// large to fetch speculatively, so it waited for a signal of intent that was never actually
// wired, and pressing play paid for the whole download cold. The engines are now fetched
// only by the source that needs one, which leaves the screen itself as small as any other
// and worth warming with the rest.
//
// The engines are still not prefetched. They are large, most of a session needs at most one
// of the two, and by the time either is wanted its download overlaps the lease and grant
// calls that have to happen anyway.

type Loader = () => Promise<unknown>;

const loaders = {
  home: () => import('./screens/HomeScreen'),
  browse: () => import('./screens/BrowseScreen'),
  search: () => import('./screens/SearchScreen'),
  favorites: () => import('./screens/FavoritesScreen'),
  downloads: () => import('./screens/DownloadsScreen'),
  settings: () => import('./screens/SettingsScreen'),
  detail: () => import('./screens/DetailScreens'),
  xseries: () => import('./screens/XtreamSeriesScreen'),
  watch: () => import('./screens/WatchScreen'),
} satisfies Record<string, Loader>;

export type ScreenName = keyof typeof loaders;

// First path segment -> the lazy screen App.tsx renders for it. A Map, so a segment such as
// "constructor" cannot resolve to an Object.prototype member.
const routeScreens = new Map<string, ScreenName>([
  ['', 'home'], ['browse', 'browse'], ['search', 'search'], ['favorites', 'favorites'],
  ['movie', 'detail'], ['episode', 'detail'], ['series', 'detail'], ['xseries', 'xseries'],
  ['downloads', 'downloads'], ['settings', 'settings'], ['watch', 'watch'],
]);

/** The library screen an address renders, or null when it is not one of them. */
export function screenForPath(pathname: string): ScreenName | null {
  return routeScreens.get(pathname.split('/')[1] ?? '') ?? null;
}

/**
 * Starts the current address's screen now instead of when its guards let it render.
 *
 * A signed-in route renders nothing until /auth/me confirms the session, and a playlist route
 * nothing until the playlist catalog arrives, so React only asks for the lazy chunk after both
 * round trips. After a release, or once the HTTP cache has let go of the chunk, its download
 * was the last link of that chain. The screen is about to be needed, so this is not
 * speculative and ignores the data-saver check.
 */
export function prefetchRouteScreen(pathname: string) {
  const screen = screenForPath(pathname);
  if (screen) prefetchScreen(screen);
}

const started = new Set<ScreenName>();

/** Idempotent, and never rejects: a prefetch that fails just leaves the normal load to retry. */
export function prefetchScreen(name: ScreenName) {
  if (started.has(name)) return;
  started.add(name);
  void loaders[name]().catch(() => started.delete(name));
}

interface SaveDataConnection {
  saveData?: boolean;
  effectiveType?: string;
}

/** Data saver, or a connection too slow to spend a megabyte speculatively. */
function frugal(): boolean {
  const connection = (navigator as Navigator & { connection?: SaveDataConnection }).connection;
  if (!connection) return false;
  return connection.saveData === true
    || ['slow-2g', '2g'].includes(connection.effectiveType ?? '');
}

const whenIdle = (run: () => void) =>
  typeof requestIdleCallback === 'function'
    ? requestIdleCallback(run, { timeout: 3000 })
    : setTimeout(run, 1200);

/** Warms the screens the dock can reach, once the app itself has settled. */
export function prefetchReachableScreens() {
  if (frugal()) return;
  whenIdle(() => {
    (['browse', 'search', 'favorites', 'detail', 'downloads', 'settings', 'watch'] as const)
      .forEach(prefetchScreen);
  });
}
