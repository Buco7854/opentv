// Player as a real route: each screen resolves content by id and renders the
// shared PlayerSurface, keeping tokens and provider URLs out of the address bar.

import { ReactNode, RefObject, useCallback, useRef } from 'react';
import { useLocation, useNavigate, useParams } from 'react-router';
import { api, ChannelKind } from '../api';
import { t } from '../i18n';
import { useAsync } from '../hooks';
import { PlaybackErrorBoundary, PlayerSurface, PlayRequest } from '../player/PlayerProvider';

// Player's own surface while resolving, so it reads as the player loading.
function WatchLoading() {
  return (
    <div className="player-frame" role="status" aria-label={t('common.working')}>
      <div className="player-spinner" aria-hidden />
    </div>
  );
}

// Close returns back, falling back to home for deep-links.
function useClose() {
  const navigate = useNavigate();
  return useCallback(
    () => (window.history.length > 1 ? navigate(-1) : navigate('/')),
    [navigate],
  );
}

/** A stale deep link must say so and offer a way out, not spin forever. */
function WatchUnavailable({ title, subtitle }: { title: string; subtitle: string }) {
  const close = useClose();
  return (
    <div className="player-frame">
      <div className="player-error">
        <h3>{title}</h3>
        <p>{subtitle}</p>
        <button className="btn tonal w-auto" onClick={close}>{t('common.close')}</button>
      </div>
    </div>
  );
}

/** Renders [children] once the route's content resolves; loading and failure are handled here. */
function Resolved<T>({ state, title, subtitle, children }: {
  state: { data: T | null; loading: boolean; error: string | null };
  title: string;
  subtitle: string;
  children: (value: T) => ReactNode;
}) {
  if (state.loading) return <WatchLoading />;
  if (state.data == null) return <WatchUnavailable title={title} subtitle={state.error ?? subtitle} />;
  return <>{children(state.data)}</>;
}

function Stage({ request, fullscreenHost }: {
  request: PlayRequest;
  fullscreenHost?: RefObject<HTMLDivElement | null>;
}) {
  const navigate = useNavigate();
  const close = useClose();
  const { key, state } = useLocation();
  const episode = request.kind === 'series' && request.mode == null;
  const { data: neighbors } = useAsync(
    () => episode ? api.episodeNeighbors(request.contentId).catch(() => null) : Promise.resolve(null),
    [episode, request.contentId],
  );
  return (
    <PlaybackErrorBoundary>
      <PlayerSurface
        request={request}
        onClose={close}
        episodeNeighbors={neighbors}
        fullscreenHost={fullscreenHost}
        onPlayEpisode={(contentId) => navigate(`/watch/${encodeURIComponent(contentId)}`, {
          replace: true, state: { episodePlaybackKey: state?.episodePlaybackKey ?? key },
        })}
        onPlayCatchup={(id, startMs, endMs) => navigate(`/watch/catchup/${id}/${startMs}/${endMs}`)}
      />
    </PlaybackErrorBoundary>
  );
}

export function WatchChannelScreen() {
  const channelId = useParams().channelId ?? '';
  // Keep the fullscreen element mounted while one episode's player replaces another.
  const fullscreenHost = useRef<HTMLDivElement>(null);
  return <div ref={fullscreenHost} className="player-host">
    <WatchChannelContent key={channelId} channelId={channelId} fullscreenHost={fullscreenHost} />
  </div>;
}

function WatchChannelContent({ channelId, fullscreenHost }: {
  channelId: string;
  fullscreenHost: RefObject<HTMLDivElement | null>;
}) {
  const state = useAsync(() => api.channel(channelId), [channelId]);
  return (
    <Resolved state={state} title={t('player.unavailableTitle')} subtitle={t('player.unavailableSub')}>
      {(channel) => (
        <Stage fullscreenHost={fullscreenHost} request={{
          contentId: channel.contentId,
          title: channel.name,
          channelId: channel.id,
          live: channel.kind === ChannelKind.LIVE,
          tvgId: channel.tvgId,
          hasGuide: channel.tvgId != null || channel.xtreamStreamId != null,
          kind: channel.kind === ChannelKind.LIVE ? 'live'
            : channel.kind === ChannelKind.SERIES ? 'series' : 'movie',
          logo: channel.logo,
          seriesPreferenceKey: channel.kind === ChannelKind.SERIES && channel.seriesKey
            ? `series:${JSON.stringify([channel.playlistId, channel.seriesKey])}` : undefined,
        }} />
      )}
    </Resolved>
  );
}

export function WatchCatchupScreen() {
  const p = useParams();
  const channelId = p.channelId ?? '';
  const startMs = Number(p.startMs);
  const endMs = Number(p.endMs);
  const state = useAsync(async () => {
    const [channel, guide] = await Promise.all([
      api.channel(channelId),
      api.guide(channelId).catch(() => []),
    ]);
    return { channel, title: guide.find((g) => g.startMs === startMs)?.title };
  }, [channelId, startMs, endMs]);
  return (
    <Resolved state={state} title={t('player.unavailableTitle')} subtitle={t('player.unavailableSub')}>
      {({ channel, title }) => (
        <Stage request={{
          contentId: channel.contentId,
          title: title ? `${channel.name} · ${title}` : channel.name,
          channelId: channel.id,
          live: false,
          mode: 'catchup',
          catchupStartMs: startMs,
          catchupDurationMs: endMs - startMs,
          kind: 'catchup',
          logo: channel.logo,
        }} />
      )}
    </Resolved>
  );
}

export function WatchDownloadScreen() {
  const downloadId = useParams().downloadId ?? '';
  const state = useAsync(
    async () => (await api.downloads()).find((d) => d.id === downloadId) ?? null,
    [downloadId],
  );
  return (
    <Resolved
      state={state}
      title={t('downloads.unavailableTitle')}
      subtitle={t('downloads.unavailableSub')}
    >
      {(item) => (
        <Stage request={{
          contentId: item.contentId,
          title: item.title,
          mode: 'download',
          downloadId: item.id,
          kind: 'download',
        }} />
      )}
    </Resolved>
  );
}
