// A stable starting point: recent viewing first, followed by the user's libraries.
import { useState } from 'react';
import { Link, useNavigate } from 'react-router';
import { api, Channel, ChannelKind, ChannelListItem, imgUrl, Playlist, ResumePoint } from '../api';
import { ApiError } from '../api/http';
import { asyncFallback, ChannelLogo, EmptyState } from '../components/Common';
import { Icon } from '../components/Icons';
import { ScreenHeader } from '../components/Primitives';
import { FeaturePending, HomePending, ShelfPending } from '../components/HomePending';
import { PlaylistDialog } from '../components/PlaylistDialog';
import { t } from '../i18n';
import { useAsync, useFavorites, useNowAiring } from '../hooks';
import { useLibrary } from '../library';
import { episodeTag, fmtDuration } from '../lib/format';
import { prefs } from '../preferences';
import { useAuth } from '../auth/AuthProvider';
import { resumeFraction } from '../watchProgress';
import { isWatched } from '../components/WatchProgress';
import './library-screens.css';
import './home.css';

export function HomeScreen() {
  const navigate = useNavigate();
  const { playlists, loading, error, reload, rememberPlaylist } = useLibrary();
  const [adding, setAdding] = useState(false);
  const { user } = useAuth();

  if (playlists === null && loading) return <HomePending />;
  if (playlists === null) {
    return <EmptyState title={t('playlists.loadFailedTitle')}
      subtitle={t('playlists.loadFailedSub', { message: error ?? '' })}
      action={<button className="btn tonal" onClick={() => void reload()}>
        <Icon name="refresh" />{t('common.retry')}</button>} />;
  }

  return (
    <>
      {!playlists.length && <ScreenHeader title={t('home.library')} />}
      {playlists.length > 0 ? <LibraryHome playlists={playlists} onAdd={user?.role === 'ADMIN' ? () => setAdding(true) : undefined} /> : (
        <EmptyState title={t('home.welcome')}
          subtitle={user?.role === 'ADMIN' ? t('home.welcomeSub') : t('playlists.assignmentRequired')}
          action={user?.role === 'ADMIN' ? <button className="btn" onClick={() => setAdding(true)}>
            {t('playlists.add')}</button> : undefined} />
      )}
      {adding && user?.role === 'ADMIN' && <PlaylistDialog editing={null} onDismiss={() => setAdding(false)}
        onDone={(saved) => {
          setAdding(false);
          prefs.activePlaylist = saved.id;
          rememberPlaylist(saved);
          void reload();
          navigate(`/browse/${saved.id}`);
        }} />}
    </>
  );
}

const ROW_LIMIT = 6;
type Title = Channel | ChannelListItem;

function titleDescription(title: Title) {
  return 'description' in title ? title.description : null;
}

function titleContext(title: Title) {
  if ('season' in title) return episodeTag(title) || title.groupTitle;
  return title.kind === ChannelKind.LIVE ? t('nav.live') : t('nav.movies');
}

async function firstGroup(playlistId: number, kind: number): Promise<ChannelListItem[]> {
  const group = (await api.groups(playlistId, kind)).find(group => group.count > 0);
  return group ? (await api.channels(playlistId, kind, group.groupTitle, 0, ROW_LIMIT)).items : [];
}

function detailsPath(channel: Title) {
  return `/${channel.kind === ChannelKind.SERIES ? 'episode' : 'movie'}/${channel.contentId}`;
}

function timeLeft(point: ResumePoint) {
  return point.durationMs > 0
    ? t('home.remaining', { time: fmtDuration(Math.max(0, point.durationMs - point.positionMs) / 1000) })
    : t('common.resume');
}

function FeaturedTitle({ active, titles, points, favoriteIds, toggle }: {
  active: Playlist;
  titles: Title[];
  points: Map<string, ResumePoint>;
  favoriteIds: Set<string> | null;
  toggle: (id: string) => void;
}) {
  const [selected, setSelected] = useState<string>();
  const [missing, setMissing] = useState<string>();
  const title: Title | undefined = titles.find(item => item.contentId === selected) ?? titles[0];
  const point = title && points.get(title.contentId);
  const favorite = title && favoriteIds?.has(title.contentId);
  const live = title?.kind === ChannelKind.LIVE;
  const logo = title?.logo;
  return (
    <section className={live ? 'home-feature live-feature' : 'home-feature'} aria-label={t('home.library')}>
      {logo && logo !== missing && <img key={logo} className="feature-art" src={imgUrl(logo)} fetchPriority="high" alt=""
        onLoad={event => event.currentTarget.classList.add('ready')}
        onError={() => setMissing(logo)} />}
      <Link to={`/search/${active.id}`} className="feature-search"><Icon name="search" />{t('home.search')}</Link>
      <div className="feature-body">
        <h1>{title?.name || t('home.library')}</h1>
        {title && <div className="feature-meta">
          {[titleContext(title), point && timeLeft(point)].filter(Boolean).join(' · ')}
        </div>}
        <p>{!title ? t('home.librarySub') : titleDescription(title)}</p>
        <div className="feature-actions">
          {title ? <>
            <Link to={`/watch/${title.contentId}`} className="btn">
              <Icon name="play" />{point ? t('common.resume') : t('common.play')}
            </Link>
            <Link className="btn tonal" to={live ? `/browse/${active.id}?t=${ChannelKind.LIVE}` : detailsPath(title)}>
              <Icon name="info" />{t(live ? 'home.guide' : 'home.details')}
            </Link>
            {title.kind !== ChannelKind.SERIES && <button type="button" className="icon-btn" aria-pressed={!!favorite}
              aria-label={t(favorite ? 'favorites.removeAria' : 'favorites.addAria')}
              disabled={!favoriteIds} onClick={() => toggle(title.contentId)}>
              <Icon name={favorite ? 'favorite' : 'favoriteBorder'} />
            </button>}
          </> : <Link className="btn" to={`/browse/${active.id}`}><Icon name="grid" />{t('nav.browse')}</Link>}
        </div>
      </div>
      {titles.length > 1 && <div className="feature-dots">
        {titles.map(item => <button key={item.contentId} type="button"
          aria-label={t('home.show', { title: item.name })} aria-pressed={title === item}
          onClick={() => setSelected(item.contentId)} />)}
      </div>}
    </section>
  );
}

function LiveShelf({ playlistId, channels }: { playlistId: number; channels: ChannelListItem[] }) {
  const ids = [...new Set(channels.flatMap(item => item.tvgId ? [item.tvgId] : []))];
  const airing = useNowAiring(playlistId, ids);
  if (!channels.length) return null;
  return <section className="library-section" aria-labelledby="live-title">
    <div className="library-section-heading">
      <h2 id="live-title">{t('home.onNow')}</h2>
      <Link to={`/browse/${playlistId}?t=${ChannelKind.LIVE}`}>{t('home.guide')}<Icon name="chevron" /></Link>
    </div>
    <div className="live-shelf home-shelf">
      {channels.map(channel => {
        const programme = channel.tvgId && airing[channel.tvgId];
        return <Link key={channel.contentId} to={`/watch/${channel.contentId}`} className="live-tile">
          <ChannelLogo url={channel.logo} kind={channel.kind} />
          <strong>{programme ? programme.title : channel.name}</strong>
          <span>{programme ? channel.name : t('nav.live')}</span>
        </Link>;
      })}
    </div>
  </section>;
}

function LibraryHome({ playlists, onAdd }: { playlists: Playlist[]; onAdd?: () => void }) {
  const [expanded, setExpanded] = useState(false);
  // Content reads resolve the local catalog only. Opening Home never refreshes a provider.
  const recent = useAsync(async () => {
    const points = (await api.resumeAll())
      .filter((point) => point.positionMs > 0 && !isWatched(resumeFraction(point)))
      .sort((left, right) => right.updatedMs - left.updatedMs)
      .slice(0, ROW_LIMIT);
    const rows = await Promise.allSettled(points.map(async (point) => ({
      point, channel: await api.channel(point.contentId),
    })));
    // A removed title is expected after a catalog update; a failed request is not
    // an empty library. Keep a recoverable error rather than hiding a network outage.
    const failure = rows.find((row) => row.status === 'rejected' &&
      !(row.reason instanceof ApiError && [404, 410].includes(row.reason.status)));
    const available = rows.flatMap((row) => row.status === 'fulfilled' ? [row.value] : []);
    if (!available.length && failure?.status === 'rejected') throw failure.reason;
    return available;
  }, [playlists.map(({ id }) => id).join(':')]);
  const active = playlists.find(({ id }) => id === prefs.activePlaylist) ?? playlists[0]!;
  const { favoriteContentIds, toggleFavorite, live: favoriteLive, ready } = useFavorites(active.id, true);
  const activeRecent = recent.data?.filter(row => row.channel.playlistId === active.id).map(row => row.channel) ?? [];
  const needMovies = !recent.loading && !activeRecent.length;
  const movies = useAsync(async () => needMovies ? firstGroup(active.id, ChannelKind.MOVIE) : null,
    [active.id, needMovies]);
  const live = useAsync(async () => favoriteLive?.length === 0
    ? firstGroup(active.id, ChannelKind.LIVE) : null, [active.id, favoriteLive]);
  const channels = favoriteLive?.length ? favoriteLive : live.data ?? [];
  const livePending = !channels.length && live.data === null && !live.error;
  const points = new Map(recent.data?.map(({ channel, point }) => [channel.contentId, point]));
  const candidates = activeRecent.length ? activeRecent : movies.data?.length ? movies.data
    : needMovies && (movies.data || movies.error) ? channels : [];
  const ordered = [active, ...playlists.filter(({ id }) => id !== active.id)];
  const featurePending = !candidates.length && (recent.loading ||
    (needMovies && movies.data === null && !movies.error) || livePending);

  return (
    <div className="library-home" aria-busy={featurePending || livePending}>
      {featurePending ? <FeaturePending /> :
        <FeaturedTitle key={active.id} active={active} titles={candidates.slice(0, 3)}
          points={points} favoriteIds={ready ? favoriteContentIds : null} toggle={toggleFavorite} />}
      <section className="library-section" aria-labelledby="continue-title">
        <div className="library-section-heading">
          <h2 id="continue-title">{t('home.continue')}</h2>
          {(recent.data?.length ?? 0) > 1 && <button type="button" aria-expanded={expanded}
            onClick={() => setExpanded(!expanded)}>
            {t(expanded ? 'common.showLess' : 'home.viewAll')}<Icon name={expanded ? 'expandLess' : 'chevron'} />
          </button>}
        </div>
        {recent.loading ? <ShelfPending heading={false} /> : asyncFallback(recent) ?? (recent.data?.length ? (
          <div className={expanded ? 'continue-grid home-shelf expanded' : 'continue-grid home-shelf'}>{recent.data.map(({ channel, point }) => (
            <Link className="continue-card" key={channel.contentId}
              to={detailsPath(channel)}>
              <div className="continue-image">
                <ChannelLogo url={channel.logo} kind={channel.kind} />
                <Icon name="play" />
                {point.durationMs > 0 && <progress max={point.durationMs} value={point.positionMs}
                  aria-label={t('home.progress', { title: channel.name })} />}
              </div>
              <div className="continue-copy"><strong>{channel.name}</strong>
                <span>{[titleContext(channel), timeLeft(point)].filter(Boolean).join(' · ')}</span>
              </div>
            </Link>
          ))}</div>
        ) : <p className="library-inline-empty">{t('home.continueEmpty')}</p>)}
      </section>

      {livePending ? <ShelfPending live /> : <LiveShelf playlistId={active.id} channels={channels} />}
      <section className="library-section library-sources" aria-labelledby="libraries-title">
        <div className="library-section-heading"><h2 id="libraries-title">{t('home.sources')}</h2></div>
        <div className="library-source-list">{ordered.map((playlist) => (
          <div className="library-source" key={playlist.id}>
            <Link to={`/browse/${playlist.id}?t=0`} className="library-source-open"
              onClick={() => { prefs.activePlaylist = playlist.id; }}>
              <span className="library-source-icon"><Icon name="playlist" /></span>
              <div><h3>{playlist.name}</h3><p>{t('home.catalogCount', { count: playlist.channelCount })}</p></div>
            </Link>
            <Link to={`/search/${playlist.id}`} aria-label={t('home.searchSource', { name: playlist.name })}
              className="icon-btn muted library-source-search"><Icon name="search" /></Link>
          </div>
        ))}</div>
        {onAdd && <button type="button" className="btn tonal library-add" onClick={onAdd}>
          <Icon name="add" />{t('playlists.add')}
        </button>}
      </section>
    </div>
  );
}
