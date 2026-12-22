import { act, fireEvent, render, waitFor } from '@testing-library/react';
import { MemoryRouter, Route, Routes, useLocation, useNavigate } from 'react-router';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import {
  api, ChannelKind, GroupCount, PlaylistDetail, PlaylistOperation,
} from '../api';
import { t } from '../i18n';
import { useLibrary } from '../library';
import { BrowseScreen } from './BrowseScreen';

vi.mock('../library', () => ({ useLibrary: vi.fn() }));
vi.mock('../auth/AuthProvider', () => ({ useAuth: () => ({ user: { role: 'ADMIN' } }) }));
vi.mock('../player/PlayerNavigation', () => ({
  usePlayer: () => ({ playChannel: vi.fn(), playCatchup: vi.fn() }),
}));

const liveGroups: GroupCount[] = [{ groupTitle: 'All channels', count: 3 }];
const movieGroups: GroupCount[] = [
  { groupTitle: 'Action', count: 2 },
  { groupTitle: 'Comedy', count: 1 },
];

const detail: PlaylistDetail = {
  playlist: {
    id: 1, name: 'Test playlist', mode: 'url', hasXtreamPanel: false,
    lastRefreshedMs: 0, channelCount: 6,
  },
  isXtreamNative: false,
  liveCount: 3,
  movieCount: 3,
  seriesCount: 0,
};

function Harness() {
  const navigate = useNavigate();
  const location = useLocation();
  return (
    <>
      <button onClick={() => navigate('/browse/1?t=1')}>movies tab</button>
      <span data-testid="path">{location.pathname}</span>
      <span data-testid="query">{location.search}</span>
      <BrowseScreen />
    </>
  );
}

const renderBrowse = (entry = '/browse/1?t=0') => render(
  <MemoryRouter initialEntries={[entry]}>
    <Routes>
      <Route path="/browse/:playlistId" element={<Harness />} />
      <Route path="*" element={<LocationMarker />} />
    </Routes>
  </MemoryRouter>,
);

// A path marker is on screen both before and after a navigation, so `findByTestId`
// resolves against the one already mounted and reads the route we are navigating
// away from. The router may settle a tick later than the click, so wait on the text.
const expectPath = (view: ReturnType<typeof render>, path: string) =>
  waitFor(() => expect(view.getByTestId('path').textContent).toBe(path));

function LocationMarker() {
  const location = useLocation();
  return <span data-testid="path">{location.pathname}</span>;
}

describe('BrowseScreen', () => {
  beforeEach(() => {
    vi.restoreAllMocks();
    vi.mocked(useLibrary).mockReturnValue({ playlists: [detail.playlist] } as ReturnType<typeof useLibrary>);
    vi.spyOn(api, 'playlistDetail').mockResolvedValue(detail);
    vi.spyOn(api, 'playlistCapabilities').mockResolvedValue({ operations: [] });
    vi.spyOn(api, 'groups').mockImplementation(async (_id, kind) =>
      (kind === ChannelKind.LIVE ? liveGroups : movieGroups));
    vi.spyOn(api, 'channels').mockResolvedValue([]);
    vi.spyOn(api, 'seriesGroups').mockResolvedValue([]);
    vi.spyOn(api, 'xtreamSeries').mockResolvedValue([]);
    vi.spyOn(api, 'nowAiring').mockResolvedValue({});
    vi.spyOn(api, 'guideIds').mockResolvedValue([]);
    vi.spyOn(api, 'startRefreshJob').mockResolvedValue({
      id: 'job-1',
      status: 'SUCCEEDED',
      result: { playlist: detail.playlist, catalogChanged: false, epgStatus: 'NOT_CONFIGURED' },
    });
    vi.spyOn(api, 'refreshJobStatus').mockResolvedValue({
      id: 'job-1',
      status: 'SUCCEEDED',
      result: { playlist: detail.playlist, catalogChanged: false, epgStatus: 'NOT_CONFIGURED' },
    });
    vi.spyOn(api, 'favorites').mockResolvedValue([]);
    vi.spyOn(api, 'downloads').mockResolvedValue([]);
  });

  it('opens the right series listing before counts arrive on a restored Xtream page', async () => {
    vi.mocked(useLibrary).mockReturnValue({
      playlists: [{ ...detail.playlist, mode: 'xtream', hasXtreamPanel: true }],
    } as ReturnType<typeof useLibrary>);
    vi.mocked(api.playlistDetail).mockReturnValue(new Promise(() => {}));
    const view = renderBrowse('/browse/1?t=2&g=Drama');
    await waitFor(() => expect(api.xtreamSeries).toHaveBeenCalledTimes(1));
    expect(api.seriesGroups).not.toHaveBeenCalled();
    view.unmount();
  });

  it('never starts or polls provider maintenance, even when refresh is in-app', async () => {
    vi.mocked(api.playlistCapabilities).mockResolvedValue({
      operations: [{ operation: PlaylistOperation.REFRESH, execution: 'IN_APP', browserPath: null }],
    });
    const refresh = vi.spyOn(api, 'refreshPlaylist');
    const view = renderBrowse('/browse/1?t=1');
    await view.findByText('Action');
    await act(async () => {});

    expect(api.startRefreshJob).not.toHaveBeenCalled();
    expect(api.refreshJobStatus).not.toHaveBeenCalled();
    expect(refresh).not.toHaveBeenCalled();
    expect(api.playlistDetail).toHaveBeenCalledTimes(1);
    expect(api.groups).toHaveBeenCalledTimes(1);
    view.unmount();
  });

  it('does not descend into the previous section category after a tab switch', async () => {
    vi.mocked(api.channels).mockResolvedValue({
      items: [{
        contentId: 'live-1',
        id: 1,
        name: 'News',
        logo: null,
        tvgId: 'news',
        kind: ChannelKind.LIVE,
        xtreamStreamId: null,
        catchupDays: 0,
        hasCatchup: false,
      }],
      total: 1,
      offset: 0,
      limit: 50,
    } as never);
    vi.mocked(api.nowAiring).mockResolvedValue({
      news: {
        id: 9,
        playlistId: 1,
        tvgId: 'news',
        title: 'Live bulletin',
        description: null,
        startMs: Date.now() - 1_000,
        endMs: Date.now() + 1_000,
      },
    });
    const view = renderBrowse();
    expect(await view.findByText('Live bulletin')).toBeTruthy();
    expect(api.nowAiring).toHaveBeenCalledTimes(1);
    expect(api.nowAiring).toHaveBeenCalledWith(1, ['news']);
    expect(api.guideIds).toHaveBeenCalledTimes(1);
    expect(api.guideIds).toHaveBeenCalledWith(1, ['news']);
    expect(view.getByTestId('query').textContent).toBe('?t=0&g=All+channels');

    fireEvent.click(view.getByText('movies tab'));
    await act(async () => {});

    expect(view.getByTestId('query').textContent).toBe('?t=1');
    expect(view.getByText('Action')).toBeTruthy();
    expect(view.getByRole('heading', { name: 'Browse' })).toBeTruthy();
    expect(view.container.querySelector('.browse-context-toolbar')).toBeNull();
    expect(view.container.querySelector('button button')).toBeNull();
    expect(view.queryByText('Empty category')).toBeNull();
    view.unmount();
  });

  it('keeps a loaded catalog when scoped decorations fail', async () => {
    vi.mocked(api.channels).mockResolvedValue({
      items: [{
        contentId: 'live-1', id: 1, name: 'News', logo: null, tvgId: 'news',
        kind: ChannelKind.LIVE, xtreamStreamId: null, catchupDays: 0, hasCatchup: false,
      }],
      total: 1,
      offset: 0,
      limit: 50,
    } as never);
    vi.mocked(api.nowAiring).mockRejectedValue(new Error('decoration unavailable'));
    vi.mocked(api.guideIds).mockRejectedValue(new Error('decoration unavailable'));

    const view = renderBrowse();

    expect(await view.findByText('News')).toBeTruthy();
    expect(view.queryByText('decoration unavailable')).toBeNull();
    expect(view.container.querySelector('.spinner')).toBeNull();
    view.unmount();
  });

  it('renders a retry instead of a spinner when the catalog fails to load', async () => {
    vi.mocked(api.groups).mockRejectedValueOnce(new Error('Forbidden'));
    const view = renderBrowse();
    await act(async () => {});

    expect(view.getByText('Forbidden')).toBeTruthy();
    expect(view.container.querySelector('.spinner')).toBeNull();

    fireEvent.click(view.getByRole('button', { name: 'Retry' }));
    await act(async () => {});

    expect(view.queryByText('Forbidden')).toBeNull();
    expect(view.getByTestId('query').textContent).toBe('?t=0&g=All+channels');
    view.unmount();
  });

  it('offers category correction when the server capability permits it', async () => {
    vi.mocked(api.playlistCapabilities).mockResolvedValue({
      operations: [{
        operation: PlaylistOperation.CORRECT_CATEGORY_TYPE,
        execution: 'IN_APP',
        browserPath: null,
      }],
    });
    const setGroupKind = vi.spyOn(api, 'setGroupKind').mockResolvedValue(null);
    const view = renderBrowse();

    fireEvent.click(view.getByText('movies tab'));
    await view.findByText('Action');
    fireEvent.click(view.getAllByRole('button', { name: t('browse.correctCategory') })[0]!);
    fireEvent.click(await view.findByRole('button', { name: t('browse.correctSeries') }));
    await act(async () => {});

    expect(setGroupKind).toHaveBeenCalledWith(1, 'Action', ChannelKind.SERIES);
    view.unmount();
  });

  it.each([
    [ChannelKind.LIVE, 'IN_APP'],
    [ChannelKind.MOVIE, 'IN_APP'],
    [ChannelKind.SERIES, 'IN_APP'],
    [ChannelKind.LIVE, 'BROWSER'],
    [ChannelKind.MOVIE, 'BROWSER'],
    [ChannelKind.SERIES, 'BROWSER'],
  ] as const)('keeps provider diagnostics out of content kind %s with %s account support', async (kind, execution) => {
    vi.mocked(api.playlistCapabilities).mockResolvedValue({
      operations: [
        { operation: PlaylistOperation.VIEW_PROVIDER_ACCOUNT, execution, browserPath: '/manage/provider' },
        { operation: PlaylistOperation.REFRESH, execution: 'BROWSER', browserPath: '/manage/provider' },
      ],
    });
    vi.mocked(api.playlistDetail).mockResolvedValue({
      ...detail,
      playlist: { ...detail.playlist, mode: 'xtream', hasXtreamPanel: true },
    });
    const account = vi.spyOn(api, 'account').mockRejectedValue(new Error('Unexpected provider request'));
    const view = renderBrowse(`/browse/1?t=${kind}`);
    await act(async () => {});

    expect(view.queryByRole('button', { name: t('playlists.account') })).toBeNull();
    expect(account).not.toHaveBeenCalled();
    expect(api.startRefreshJob).not.toHaveBeenCalled();
    view.unmount();
  });

  it('routes browser-owned category correction without changing the category in-app', async () => {
    vi.mocked(api.playlistCapabilities).mockResolvedValue({
      operations: [{
        operation: PlaylistOperation.CORRECT_CATEGORY_TYPE,
        execution: 'BROWSER',
        browserPath: '/manage/categories',
      }],
    });
    const setGroupKind = vi.spyOn(api, 'setGroupKind').mockResolvedValue(null);
    const view = renderBrowse();

    fireEvent.click(view.getByText('movies tab'));
    await view.findByText('Action');
    fireEvent.click(view.getAllByRole('button', { name: t('browse.correctCategory') })[0]!);

    await expectPath(view, '/manage/categories');
    expect(setGroupKind).not.toHaveBeenCalled();
    view.unmount();
  });

  it('restores the last content kind for this source when Browse is reopened', async () => {
    localStorage.setItem('browseKind:1', '1');
    const view = render(<MemoryRouter initialEntries={['/browse/1']}>
      <Routes><Route path="/browse/:playlistId" element={<BrowseScreen />} /></Routes>
    </MemoryRouter>);
    expect(await view.findByText('Action')).toBeTruthy();
    expect(api.groups).toHaveBeenCalledWith(1, ChannelKind.MOVIE);
    localStorage.removeItem('browseKind:1');
  });

  it('changes sections in place and distinguishes filtered categories from an empty library', async () => {
    const view = renderBrowse();
    await view.findByText('Empty category');
    fireEvent.click(view.getByRole('button', { name: 'Movies 3' }));
    expect(await view.findByText('Action')).toBeTruthy();
    fireEvent.change(view.getByRole('searchbox'), { target: { value: 'missing category' } });
    expect(view.getByText('No matches')).toBeTruthy();
    fireEvent.click(view.getByRole('button', { name: 'Clear filter' }));
    expect(view.getByText('Action')).toBeTruthy();
    expect(view.getByTestId('query').textContent).toBe('?t=1');
  });

  it('keeps a long category title separate from view actions and returns to its own content kind', async () => {
    const title = 'International documentaries and independent films from around the world';
    localStorage.setItem('gridBrowse', '1');
    const view = renderBrowse(`/browse/1?t=1&g=${encodeURIComponent(title)}`);
    const heading = await view.findByRole('heading', { name: title });
    expect(heading.classList.contains('truncate')).toBe(false);
    const toggle = view.getByRole('button', { name: 'List view' });
    expect(toggle.closest('.topbar')).toBeNull();
    expect(toggle.closest('.browse-context-toolbar')).toBeTruthy();
    fireEvent.click(toggle);
    expect(view.getByRole('button', { name: 'Grid view' })).toBeTruthy();
    fireEvent.click(view.getByRole('button', { name: 'Back' }));
    await view.findByText('Action');
    expect(view.getByTestId('query').textContent).toBe('?t=1');
    expect(view.queryByRole('heading', { name: title })).toBeNull();
    localStorage.removeItem('gridBrowse');
  });

});
