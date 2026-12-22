import { afterEach, describe, expect, it, vi } from 'vitest';
import { prefetchRouteScreen, screenForPath } from './prefetch';

const loaded = vi.hoisted(() => [] as string[]);
vi.mock('./screens/BrowseScreen', () => { loaded.push('browse'); return {}; });

describe('route screen prefetch', () => {
  afterEach(() => {
    Reflect.deleteProperty(navigator, 'connection');
  });

  it('maps every library address to the lazy screen App renders for it', () => {
    expect(screenForPath('/')).toBe('home');
    expect(screenForPath('/browse/3')).toBe('browse');
    expect(screenForPath('/search/3')).toBe('search');
    expect(screenForPath('/favorites')).toBe('favorites');
    expect(screenForPath('/movie/abc')).toBe('detail');
    expect(screenForPath('/episode/abc')).toBe('detail');
    expect(screenForPath('/series/3/Show')).toBe('detail');
    expect(screenForPath('/xseries/3/42')).toBe('xseries');
    expect(screenForPath('/downloads')).toBe('downloads');
    expect(screenForPath('/settings')).toBe('settings');
    expect(screenForPath('/watch/catchup/1/2/3')).toBe('watch');
  });

  it('names no screen for other routes, including object prototype names', () => {
    expect(screenForPath('/admin')).toBeNull();
    expect(screenForPath('/login')).toBeNull();
    expect(screenForPath('/constructor')).toBeNull();
    expect(screenForPath('/__proto__')).toBeNull();
  });

  it('downloads the current screen at once, even under data saver, without waiting for idle', async () => {
    // Data saver only suppresses speculative warming; this screen is about to be rendered.
    Object.defineProperty(navigator, 'connection', { value: { saveData: true }, configurable: true });
    prefetchRouteScreen('/browse/7');
    // Shorter than the 1.2 s idle fallback used by prefetchReachableScreens.
    await vi.waitFor(() => expect(loaded).toEqual(['browse']), { timeout: 500 });
  });
});
