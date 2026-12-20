import { fireEvent, render, waitFor } from '@testing-library/react';
import { MemoryRouter } from 'react-router';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { api, Channel, ChannelKind, ChannelListItem, ListingPage } from '../api';
import { ApiError } from '../api/http';
import { LibraryProvider } from '../library';
import { HomeScreen } from './HomeScreen';

const auth = vi.hoisted(() => ({ role: 'USER' }));
vi.mock('../auth/AuthProvider', () => ({ useAuth: () => ({ user: auth }) }));

const playlist = { id: 1, name: 'Evening library', mode: 'url' as const,
  hasXtreamPanel: false, lastRefreshedMs: 0, channelCount: 100 };
const channel = (contentId: string): Channel => ({
  contentId, playlistId: 1, id: 1, name: `Film ${contentId}`, logo: null, groupTitle: 'Drama',
  tvgId: null, kind: ChannelKind.MOVIE, seriesKey: null, season: null, episode: null,
  position: 0, xtreamStreamId: null, catchupDays: 0, hasCatchup: false, description: null,
  durationSecs: 3600, airDate: null,
});
const renderHome = () => render(<MemoryRouter><LibraryProvider><HomeScreen /></LibraryProvider></MemoryRouter>);

describe('HomeScreen library', () => {
  beforeEach(() => {
    vi.restoreAllMocks();
    auth.role = 'USER';
    vi.spyOn(api, 'playlists').mockResolvedValue([playlist]);
    vi.spyOn(api, 'groups').mockResolvedValue([]);
    vi.spyOn(api, 'favoritesResolved').mockResolvedValue({ live: [], movies: [], series: [] });
    vi.spyOn(api, 'resumeAll').mockResolvedValue([]);
    vi.spyOn(api, 'channel').mockImplementation(async (contentId) => channel(String(contentId)));
    vi.spyOn(api, 'startRefreshJob').mockResolvedValue({ id: 'unused', status: 'SUCCEEDED', result: null });
  });

  it('reserves the featured area and shelf while the library and recent viewing load', async () => {
    let finish!: () => void;
    vi.mocked(api.resumeAll).mockReturnValueOnce(new Promise(resolve => {
      finish = () => resolve([{ contentId: 'film', positionMs: 200, durationMs: 1000, watched: false, updatedMs: 12 }]);
    }));
    const view = renderHome();
    expect(view.container.querySelector('.feature-pending')).toBeTruthy();
    await view.findByRole('heading', { name: 'Evening library' });
    expect(view.container.querySelector('.shelf-pending')).toBeTruthy();
    expect(view.container.querySelector('.spinner, .feature-body')).toBeNull();
    finish();
    expect(await view.findByRole('link', { name: 'Resume' })).toBeTruthy();
    expect(view.container.querySelector('.feature-pending')).toBeNull();
  });

  it('opens creation directly from the labeled Add playlist action, separate from existing sources', async () => {
    auth.role = 'ADMIN';
    const view = renderHome();
    expect(await view.findByRole('link', { name: /^Evening library/ })).toBeTruthy();
    fireEvent.click(view.getByRole('button', { name: 'Add playlist' }));
    expect(view.getByRole('dialog', { name: 'Add playlist' })).toBeTruthy();
    expect(view.queryByRole('dialog', { name: 'Switch playlist' })).toBeNull();
  });

  it('offers browsing and search for each library without triggering provider refresh', async () => {
    const view = renderHome();
    expect(await view.findByRole('heading', { name: 'Evening library' })).toBeTruthy();
    expect(view.getByRole('link', { name: /^Evening library/ }).getAttribute('href')).toBe('/browse/1?t=0');
    expect(view.getByRole('link', { name: 'Search Evening library' }).getAttribute('href')).toBe('/search/1');
    expect(api.startRefreshJob).not.toHaveBeenCalled();
    expect(api.channel).not.toHaveBeenCalled();
  });

  it('features unfinished episodes, links to stable playback and expands the queue', async () => {
    vi.mocked(api.resumeAll).mockResolvedValue(['first', 'second'].map(contentId => ({
      contentId, positionMs: 120_000, durationMs: 600_000, watched: false, updatedMs: 200,
    })));
    vi.mocked(api.channel).mockImplementation(async id => ({
      ...channel(String(id)), kind: ChannelKind.SERIES, season: 2, episode: 3,
    }));
    const view = renderHome();
    expect((await view.findByRole('link', { name: 'Resume' })).getAttribute('href')).toBe('/watch/first');
    expect(view.getByRole('link', { name: 'Details' }).getAttribute('href')).toBe('/episode/first');
    fireEvent.click(view.getByRole('button', { name: 'Show Film second' }));
    expect(view.getByRole('link', { name: 'Resume' }).getAttribute('href')).toBe('/watch/second');
    fireEvent.click(view.getByRole('button', { name: 'View all' }));
    expect(view.getByRole('button', { name: 'Show less' }).getAttribute('aria-expanded')).toBe('true');
    expect(api.groups).not.toHaveBeenCalledWith(1, ChannelKind.MOVIE);
  });

  it('uses a bounded movie page when the active library has no recent viewing', async () => {
    vi.mocked(api.groups).mockImplementation(async (_, kind) => kind === ChannelKind.MOVIE
      ? [{ groupTitle: 'Drama', count: 15 }] : []);
    const film = { ...channel('catalog'), logo: '/artwork' };
    const paged: { channels: (id: number, kind: number, group: string, offset: number, limit: number) =>
      Promise<ListingPage<ChannelListItem>> } = api;
    vi.spyOn(paged, 'channels').mockResolvedValue({ items: [film], total: 15, offset: 0, limit: 6 });
    const view = renderHome();
    expect((await view.findByRole('link', { name: 'Play' })).getAttribute('href')).toBe('/watch/catalog');
    expect(api.channels).toHaveBeenCalledWith(1, ChannelKind.MOVIE, 'Drama', 0, 6);
    fireEvent.error(view.container.querySelector('.feature-art')!);
    expect(view.container.querySelector('.feature-art')).toBeNull();
    expect(view.getByRole('heading', { name: film.name })).toBeTruthy();
    expect(api.startRefreshJob).not.toHaveBeenCalled();
  });

  it('shows favorite live channels with guide data without reading a second live page', async () => {
    const live = { ...channel('news'), name: 'News channel', kind: ChannelKind.LIVE, tvgId: 'news' };
    vi.mocked(api.favoritesResolved).mockResolvedValue({ live: [live], movies: [], series: [] });
    vi.spyOn(api, 'nowAiring').mockResolvedValue({ news: {
      id: 1, playlistId: 1, tvgId: 'news', title: 'The bulletin', description: null, startMs: 1, endMs: 2,
    } });
    const view = renderHome();
    expect((await view.findByRole('link', { name: /The bulletin/ })).getAttribute('href')).toBe('/watch/news');
    expect(api.nowAiring).toHaveBeenCalledWith(1, ['news']);
    expect(api.groups).not.toHaveBeenCalledWith(1, ChannelKind.LIVE);
    expect(api.startRefreshJob).not.toHaveBeenCalled();
  });

  it('caps recent lookups, skips completed films, and retains titles after a catalog removal', async () => {
    vi.mocked(api.resumeAll).mockResolvedValue([
      { contentId: 'done', watched: false, positionMs: 990, durationMs: 1000, updatedMs: 100 },
      { contentId: 'credits', watched: false, positionMs: 90_000, durationMs: 100_000, updatedMs: 90 },
      ...Array.from({ length: 8 }, (_, n) => ({
        contentId: String(n), watched: false, positionMs: 300, durationMs: 1000, updatedMs: 10 - n,
      })),
    ]);
    vi.mocked(api.channel).mockImplementation(async (id) => {
      if (id === '0') throw new ApiError('Catalog entry removed', 404, 'not_found');
      return channel(String(id));
    });
    const view = renderHome();
    expect(await view.findByRole('link', { name: /Film 1/ })).toBeTruthy();
    expect(api.channel).toHaveBeenCalledTimes(6);
    expect(api.channel).not.toHaveBeenCalledWith('done');
    expect(api.channel).not.toHaveBeenCalledWith('credits');
    expect(api.channel).not.toHaveBeenCalledWith('6');
    expect(view.getAllByRole('progressbar')).toHaveLength(5);
    expect(view.getByRole('heading', { name: 'Evening library' })).toBeTruthy();
  });

  it('keeps playable titles when one recent lookup times out', async () => {
    vi.mocked(api.resumeAll).mockResolvedValue(['missing', 'ready'].map(contentId => ({
      contentId, positionMs: 200, durationMs: 1000, watched: false, updatedMs: 12,
    })));
    vi.mocked(api.channel).mockRejectedValueOnce(new ApiError('Timeout', 0, 'timeout'));
    const view = renderHome();
    expect((await view.findByRole('link', { name: 'Resume' })).getAttribute('href')).toBe('/watch/ready');
  });

  it('offers retry when recent title lookups fail instead of claiming nothing is unfinished', async () => {
    vi.mocked(api.resumeAll).mockResolvedValue([
      { contentId: 'recent', watched: false, positionMs: 300, durationMs: 1000, updatedMs: 10 },
    ]);
    vi.mocked(api.channel).mockRejectedValueOnce(new Error('Title lookup unavailable'));
    const view = renderHome();
    expect(await view.findByText('Title lookup unavailable')).toBeTruthy();
    expect(view.getByRole('button', { name: 'Retry' })).toBeTruthy();
    expect(view.getByRole('heading', { name: 'Evening library' })).toBeTruthy();
  });

  it('keeps browsing available and offers retry when recent viewing fails', async () => {
    vi.mocked(api.resumeAll).mockRejectedValueOnce(new Error('Recent viewing unavailable'));
    const view = renderHome();
    await waitFor(() => expect(view.getByText('Recent viewing unavailable')).toBeTruthy());
    expect(view.getByRole('button', { name: 'Retry' })).toBeTruthy();
    expect(view.getByRole('link', { name: /^Evening library/ })).toBeTruthy();
  });
});
