import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { api, Channel, ChannelKind } from '../api';
import { t } from '../i18n';
import { PlayerNavigationProvider } from '../player/PlayerNavigation';
import { forgetWatchProgress } from '../watchProgress';
import { EpisodeDetailScreen, EpisodeList, MovieDetailScreen } from './DetailScreens';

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
