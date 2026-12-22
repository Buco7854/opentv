import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { api, Channel, ChannelKind } from '../api';
import { t } from '../i18n';
import { PlayerNavigationProvider } from '../player/PlayerNavigation';
import { forgetWatchProgress } from '../watchProgress';
import { EpisodeDetailScreen, EpisodeList, MovieDetailScreen } from './DetailScreens';
import { XtreamSeriesScreen } from './XtreamSeriesScreen';
import { GuideSheet } from '../components/GuideSheet';

afterEach(() => {
  vi.restoreAllMocks();
  forgetWatchProgress();
});

const episode = {
  id: 7,
  contentId: 'episode-7',
  playlistId: 1,
  name: 'Episode seven',
  groupTitle: 'Series',
  kind: ChannelKind.SERIES,
  logo: null,
  tvgId: null,
  xtreamStreamId: null,
  seriesKey: 'Series',
  season: 1,
  episode: 7,
  position: 0,
  catchupDays: 0,
  hasCatchup: false,
  durationSecs: 1200,
  airDate: null,
  description: null,
} satisfies Channel;

describe('episode rows', () => {
  beforeEach(() => {
    vi.spyOn(api, 'downloads').mockResolvedValue([]);
    vi.spyOn(api, 'resumeAll').mockResolvedValue([]);
  });

  it('can play an episode before its parent series or optional metadata responds', async () => {
    vi.spyOn(api, 'channel').mockResolvedValue({ ...episode, seriesKey: 'xs:66' });
    const fullSeries = vi.spyOn(api, 'xseries');
    const summary = vi.spyOn(api, 'xseriesSummary').mockReturnValue(new Promise(() => {}));
    const view = render(<MemoryRouter initialEntries={['/episode/episode-7']}>
      <PlayerNavigationProvider>
        <Routes><Route path="/episode/:channelId" element={<EpisodeDetailScreen />} /></Routes>
      </PlayerNavigationProvider>
    </MemoryRouter>);
    expect(await screen.findByRole('button', { name: 'Play' })).toBeTruthy();
    await waitFor(() => expect(summary).toHaveBeenCalledExactlyOnceWith(1, '66', expect.any(AbortSignal)));
    expect(fullSeries).not.toHaveBeenCalled();
    view.unmount();
    expect(summary.mock.calls[0]![2].aborted).toBe(true);
  });

  it('lists Xtream episodes while cast enrichment is still pending', async () => {
    vi.spyOn(api, 'favorites').mockResolvedValue([]);
    vi.spyOn(api, 'xseries').mockResolvedValue({
      series: { contentId: 'show', name: 'Show', seriesId: '66', playlistId: 1, categoryName: 'Drama',
        cover: null, plot: null, genre: null, rating: null, castNames: null, episodesFetchedAtMs: 0 },
      episodes: [episode], error: null,
    });
    const meta = vi.spyOn(api, 'meta').mockReturnValue(new Promise(() => {}));
    render(<MemoryRouter initialEntries={['/xseries/1/66']}>
      <Routes><Route path="/xseries/:playlistId/:seriesId" element={<XtreamSeriesScreen />} /></Routes>
    </MemoryRouter>);
    expect(await screen.findByText(episode.name)).toBeTruthy();
    // React can paint the episodes before the cast effect starts. Keep its
    // response pending and wait only for the request to be dispatched.
    await waitFor(() => expect(meta).toHaveBeenCalledExactlyOnceWith('series', 'Show', expect.any(AbortSignal)));
  });

  it('replays a programme by stable content id even if a refresh replaces the channel row', async () => {
    vi.spyOn(api, 'guide').mockResolvedValue([
      { title: 'Morning news', description: null, startMs: 1000, endMs: 2000, replayable: true },
    ]);
    const replay = vi.fn();
    render(<GuideSheet channel={{ ...episode, kind: ChannelKind.LIVE, contentId: 'stable-live' }}
                       onDismiss={() => {}} onPlayCatchup={replay} />);
    fireEvent.click(await screen.findByText('Morning news'));
    expect(replay).toHaveBeenCalledWith('stable-live', 1000, 2000);
  });

  it('shows a watched badge on the series page for saved episode progress above 90%', async () => {
    vi.mocked(api.resumeAll).mockResolvedValue([{
      contentId: episode.contentId,
      positionMs: 1_104_000,
      durationMs: 1_200_000,
      updatedMs: 1,
      watched: false,
    }]);

    render(<MemoryRouter><EpisodeList episodes={[episode]} /></MemoryRouter>);

    const row = await screen.findByRole('button', { name: 'Episode seven · Watched' });
    expect(row.querySelector('.watched-badge')).not.toBeNull();
    expect(row.querySelector('.progress-track')).toBeNull();
  });

  it('keeps the download action outside the episode navigation control', () => {
    render(<MemoryRouter><EpisodeList episodes={[episode]} /></MemoryRouter>);

    const download = screen.getByRole('button', { name: t('downloads.download') });
    expect(download.parentElement?.closest('button')).toBeNull();
  });
});

describe('watch status on detail pages', () => {
  it.each([
    { kind: ChannelKind.MOVIE, path: 'movie', Detail: MovieDetailScreen },
    { kind: ChannelKind.SERIES, path: 'episode', Detail: EpisodeDetailScreen },
  ])('offers to mark a $path as unwatched at 90% and preserves its resume point until clicked', async ({ kind, path, Detail }) => {
    vi.spyOn(api, 'downloads').mockResolvedValue([]);
    vi.spyOn(api, 'favorites').mockResolvedValue([]);
    vi.spyOn(api, 'channel').mockResolvedValue({ ...episode, kind, seriesKey: null });
    vi.spyOn(api, 'vodInfo').mockResolvedValue({
      cacheKey: '', title: null, year: null, overview: null, rating: null, castNames: null,
      castJson: null, posterUrl: null, infoLine: null, sourceId: null, fetchedAtMs: 0,
    });
    vi.spyOn(api, 'resumeAll').mockResolvedValue([{
      contentId: episode.contentId,
      positionMs: 1_080_000,
      durationMs: 1_200_000,
      updatedMs: 1,
      watched: false,
    }]);
    const removeResume = vi.spyOn(api, 'deleteResume').mockResolvedValue(null);

    render(<MemoryRouter initialEntries={[`/${path}/${episode.contentId}`]}>
      <PlayerNavigationProvider>
        <Routes><Route path={`/${path}/:channelId`} element={<Detail />} /></Routes>
      </PlayerNavigationProvider>
    </MemoryRouter>);

    const reset = await screen.findByRole('button', { name: 'Mark as unwatched' });
    expect(screen.getByText('Watched')).toBeTruthy();
    expect(screen.getByText('90% watched')).toBeTruthy();
    expect(screen.getByRole('button', { name: 'Resume' })).toBeTruthy();
    expect(removeResume).not.toHaveBeenCalled();

    fireEvent.click(reset);
    await waitFor(() => expect(removeResume).toHaveBeenCalledExactlyOnceWith(episode.contentId));
    await screen.findByRole('button', { name: 'Mark as watched' });
    expect(screen.queryByText('90% watched')).toBeNull();
  });
});
