import { browserAccessToken } from './api/http';
import { primePlaylists } from './library';
import { prefetchRouteScreen } from './prefetch';

// Public screens outside the library shell. They never mount LibraryProvider or a library screen.
const OUTSIDE_SHELL = /^\/(?:login|setup|activate|link|offline)(?:\/|$)/;

/**
 * Starts the library shell's first two needs while the session is still being confirmed.
 *
 * Before this, an opened address ran the chain /auth/capabilities -> /auth/me -> /playlists ->
 * screen chunk -> the screen's own reads, one after the other. A browser holding a stored
 * bearer is almost always about to render the shell, so the chunk and the playlist catalog now
 * overlap the authentication reads. Without a bearer the visitor is headed for sign-in, and
 * nothing is fetched.
 */
export function warmSignedInShell(pathname: string) {
  if (!navigator.onLine || OUTSIDE_SHELL.test(pathname) || !browserAccessToken()) return;
  prefetchRouteScreen(pathname);
  primePlaylists();
}
