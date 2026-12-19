let ready: Promise<boolean> | undefined;

/** Install only alongside the production bundle. The dev server has no worker. */
export function registerOpenTvWorker() {
  if (!import.meta.env.PROD || !window.isSecureContext || !('serviceWorker' in navigator)) return;
  ready = (async () => {
    try {
      await navigator.serviceWorker.register('/sw.js', { updateViaCache: 'none' });
      const registration = await navigator.serviceWorker.ready;
      return registration.active?.scriptURL === new URL('/sw.js', location.origin).href;
    } catch {
      // Private browsing and storage restrictions can make installation unavailable.
      return false;
    }
  })();
}

/** A failed install may leave serviceWorker.ready pending forever. */
export async function offlineShellReady(): Promise<boolean> {
  if (!ready) return false;
  let timeout: ReturnType<typeof setTimeout> | undefined;
  try {
    return await Promise.race([
      ready,
      new Promise<boolean>((resolve) => { timeout = setTimeout(() => resolve(false), 10_000); }),
    ]);
  } finally {
    clearTimeout(timeout);
  }
}
