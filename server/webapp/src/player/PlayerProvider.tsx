// Fullscreen playback overlay; navigating away stops playback.
//
// This file owns the lease and wires the player's parts together: the remux session
// (useRemuxSession), the engine driving the media element (usePlaybackEngine), what the
// element reports back (useMediaElement), and the chrome (PlayerChrome). Engine choice per
// source and the remux policy live in those modules, not here.

import type { EpisodeNeighbor, EpisodeNeighbors } from '../api';
import {
  ReactNode, RefObject, useCallback, useEffect, useMemo, useRef, useState,
} from 'react';
import {
  api, ApiError, Channel, MediaGrant, PlaybackLease, SessionCommandInput,
} from '../api';
import { browserApiHttp } from '../api/http';
import { GuideSheet } from '../components/GuideSheet';
import { IconBtn, toast } from '../components/Primitives';
import { errorMessage } from '../errors';
import { createSeekBurst } from './seekBurst';
import { useSessionReporter } from './useSessionReporter';
import { useWatchTogether, WatchTogetherSheet } from './WatchTogether';
import { t } from '../i18n';
import { prefs } from '../preferences';
import { MenuSheet, SubtitleStyle, SubtitleStyleSheet } from './PlaybackSheets';
import {
  liveAudioTransportPending, playbackCapabilities, reportedEngine,
} from './playbackPolicy';
import { playbackSource, sourceKind } from './mediaSource';
import { isTerminalPlaybackStatus, mediaSourceIdentity, replaceMediaGrant } from './mediaGrant';
import { usePlaybackStatus } from './playbackStatus';
import { useRemuxSession } from './useRemuxSession';
import { readPlaybackChoices, savePlaybackChoices, seedSeriesPlaybackChoices, TrackChoices } from './playbackChoices';
import { usePlaybackEngine } from './usePlaybackEngine';
import { useMediaElement } from './useMediaElement';
import { usePlayerShortcuts } from './usePlayerShortcuts';
import { playbackClientInstanceId } from './playbackInstance';
import {
  PlayerControls, PlayerMenu, PlayerOverlays, useChromeVisibility,
} from './PlayerChrome';

const SPEEDS = [0.5, 0.75, 1, 1.25, 1.5, 2];
const SCALE_MODES = ['fit', 'zoom', 'stretch'] as const;
const GRANT_ROTATION_ATTEMPTS = 5;
const GRANT_RETRY_MS = 2000;
const PENDING_SEEK_TIMEOUT_MS = 8000;
const CLIENT_CAPABILITIES = playbackCapabilities(
  typeof MediaSource === 'undefined' ? undefined : MediaSource,
);
const CLIENT_INSTANCE_ID = playbackClientInstanceId();

const withMediaGrant = (lease: PlaybackLease, issued: MediaGrant): PlaybackLease => ({
  ...lease,
  mediaGrant: issued.token,
  mediaGrantExpiresAtMs: issued.expiresAtMs,
  streamUrl: replaceMediaGrant(lease.streamUrl, issued.token),
  sharedHlsUrl: replaceMediaGrant(lease.sharedHlsUrl, issued.token),
  relayUrl: replaceMediaGrant(lease.relayUrl, issued.token),
  transcodeUrl: replaceMediaGrant(lease.transcodeUrl, issued.token),
  remuxStartUrl: replaceMediaGrant(lease.remuxStartUrl, issued.token)!,
});

export interface PlayRequest {
  contentId: string;
  title: string;
  channelId?: number;
  live?: boolean;
  tvgId?: string | null;
  hasGuide?: boolean;
  mode?: 'play' | 'catchup' | 'download';
  catchupStartMs?: number;
  catchupDurationMs?: number;
  downloadId?: string;
  kind?: 'live' | 'movie' | 'series' | 'catchup' | 'download';
  logo?: string | null;
  seriesPreferenceKey?: string;
}

/** Isolates a known mpegts.js teardown race while the player feature is mounted. */
export function PlaybackErrorBoundary({ children }: { children: ReactNode }) {
  // Swallow the benign mpegts.js teardown race: destroying a player mid-stream
  // lets queued demux callbacks emit on a now-null emitter (TypeError naming null+emit).
  useEffect(() => {
    const swallow = (e: PromiseRejectionEvent) => {
      const message = (e.reason as Error | undefined)?.message ?? '';
      if (e.reason instanceof TypeError && /emit/.test(message) && /null/i.test(message)) {
        e.preventDefault();
      }
    };
    window.addEventListener('unhandledrejection', swallow);
    return () => window.removeEventListener('unhandledrejection', swallow);
  }, []);
  return <>{children}</>;
}

interface PlayerSurfaceProps {
  request: PlayRequest;
  fullscreenHost?: RefObject<HTMLDivElement | null>;
  episodeNeighbors?: EpisodeNeighbors | null;
  onPlayEpisode?: (contentId: string) => void;
  onClose: () => void;
  onPlayCatchup: (contentId: string, startMs: number, endMs: number) => void;
}

export function PlayerLoading({ onClose }: { onClose: () => void }) {
  return (
    <div className="player-frame">
      <div className="player-ui">
        <div className="top">
          <IconBtn name="back" label={t('common.back')} onClick={onClose} />
        </div>
      </div>
      <div className="player-spinner" role="status" aria-label={t('common.working')} />
    </div>
  );
}

export function PlayerSurface(props: PlayerSurfaceProps) {
  const { request, onClose } = props;
  const [lease, setLease] = useState<PlaybackLease | null>(null);
  const [leaseError, setLeaseError] = useState<string | null>(null);
  const leaseRef = useRef<PlaybackLease | null>(lease);
  leaseRef.current = lease;
  const grantRefresh = useRef<{ leaseId: string; request: Promise<MediaGrant> } | null>(null);
  const endingLease = useRef<{ id: string; request: ReturnType<typeof api.playbackEnd> } | null>(null);
  const endLease = useCallback((id: string) => {
    if (endingLease.current?.id === id) return endingLease.current.request;
    const request = api.playbackEnd(id);
    endingLease.current = { id, request };
    return request;
  }, []);

  const requestMediaGrant = useCallback((leaseId: string): Promise<MediaGrant> => {
    const existing = grantRefresh.current;
    if (existing?.leaseId === leaseId) return existing.request;
    const request = api.refreshMediaGrant(leaseId).then((issued) => {
      const current = leaseRef.current;
      if (current?.id === leaseId) leaseRef.current = withMediaGrant(current, issued);
      setLease((value) => value?.id === leaseId ? withMediaGrant(value, issued) : value);
      return issued;
    });
    const tracked = request.finally(() => {
      if (grantRefresh.current?.request === tracked) grantRefresh.current = null;
    });
    grantRefresh.current = { leaseId, request: tracked };
    return tracked;
  }, []);

  const refreshCurrentMediaGrant = useCallback(() => {
    const current = leaseRef.current;
    return current
      ? requestMediaGrant(current.id)
      : Promise.reject(new Error('Playback lease is no longer active'));
  }, [requestMediaGrant]);

  useEffect(() => {
    let cancelled = false;
    let created: PlaybackLease | null = null;
    setLease(null);
    setLeaseError(null);
    api.createPlayback({
      contentId: request.contentId,
      mode: request.mode ?? 'play',
      clientInstanceId: CLIENT_INSTANCE_ID,
      catchupStartMs: request.catchupStartMs,
      catchupDurationMs: request.catchupDurationMs,
      downloadId: request.downloadId,
      capabilities: CLIENT_CAPABILITIES,
    }).then((next) => {
      created = next;
      if (cancelled) api.playbackEnd(next.id);
      else setLease(next);
    }).catch((cause: unknown) => {
      if (cancelled) return;
      const error = cause as ApiError;
      if (isTerminalPlaybackStatus(error.status)) onClose();
      else setLeaseError(errorMessage(cause));
    });
    let unloading = false;
    // A real page exit need not unmount React. Release the provider slot via
    // keepalive, letting the server preserve room members across a reload.
    const onPageHide = (event: PageTransitionEvent) => {
      if (event.persisted || unloading) return;
      unloading = true;
      if (created && endingLease.current?.id !== created.id) void api.playbackEnd(created.id, 'solo');
    };
    window.addEventListener('pagehide', onPageHide);
    return () => {
      cancelled = true;
      window.removeEventListener('pagehide', onPageHide);
      if (created && !unloading) void endLease(created.id);
    };
  }, [
    request.contentId, request.mode, request.catchupStartMs,
    request.catchupDurationMs, request.downloadId, onClose, endLease,
  ]);

  useEffect(() => {
    if (!lease) return;
    let timer = 0;
    let attempt = 0;
    let active = true;
    const rotate = () => {
      requestMediaGrant(lease.id).catch((cause: unknown) => {
        if (!active) return;
        const error = cause as ApiError;
        if (isTerminalPlaybackStatus(error.status)) {
          onClose();
          return;
        }
        attempt += 1;
        const expired = Date.now() >= lease.mediaGrantExpiresAtMs;
        if (expired || attempt > GRANT_ROTATION_ATTEMPTS) setLeaseError(errorMessage(cause));
        else timer = window.setTimeout(rotate, GRANT_RETRY_MS * 2 ** (attempt - 1));
      });
    };
    timer = window.setTimeout(
      rotate,
      Math.max(0, lease.mediaGrantExpiresAtMs - Date.now() - 60_000),
    );
    return () => {
      active = false;
      window.clearTimeout(timer);
    };
  }, [lease, onClose, requestMediaGrant]);

  if (leaseError) {
    return (
      <div className="player-frame">
        <div className="player-error">
          <h3>{t('player.errorTitle')}</h3>
          <p>{leaseError}</p>
          <button className="btn tonal w-auto" onClick={onClose}>{t('common.close')}</button>
        </div>
      </div>
    );
  }
  if (!lease) return <PlayerLoading onClose={onClose} />;
  return (
    <LeasedPlayerSurface
      key={lease.id}
      {...props}
      lease={lease}
      refreshMediaGrant={refreshCurrentMediaGrant}
      endLease={endLease}
    />
  );
}

// Zoom is useful for a landscape display but crops most of a film in portrait.
// Manual portrait overrides last until rotation or the next title.
function useVideoScale() {
  const orientation = useMemo(() => window.matchMedia('(orientation: portrait)'), []);
  const [scale, setScale] = useState(() => orientation.matches ? 'fit' : prefs.resizeMode);
  useEffect(() => {
    const reset = () => setScale(orientation.matches ? 'fit' : prefs.resizeMode);
    orientation.addEventListener('change', reset);
    return () => orientation.removeEventListener('change', reset);
  }, [orientation]);
  return [scale, (mode: string) => {
    if (!orientation.matches) prefs.resizeMode = mode;
    setScale(mode);
  }] as const;
}

function LeasedPlayerSurface({
  request, lease, onClose, onPlayCatchup, episodeNeighbors, onPlayEpisode, fullscreenHost, refreshMediaGrant, endLease,
}: PlayerSurfaceProps & {
  lease: PlaybackLease;
  endLease: (id: string) => ReturnType<typeof api.playbackEnd>;
  refreshMediaGrant: () => Promise<MediaGrant>;
}) {
  const { title, channelId, live = false, tvgId, hasGuide } = request;
  const catchup = request.mode === 'catchup';
  const direct = request.mode === 'download';
  const downloadId = request.downloadId ?? null;
  const sourceKey = mediaSourceIdentity(lease.streamUrl ?? lease.remuxStartUrl);
  const leaseRef = useRef(lease);
  leaseRef.current = lease;

  const episodeSwitch = useRef<AbortController | null>(null);
  useEffect(() => () => episodeSwitch.current?.abort(), []);
  const switchEpisode = (episode: EpisodeNeighbor) => {
    if (!onPlayEpisode || episodeSwitch.current) return;
    const transition = new AbortController();
    episodeSwitch.current = transition;
    videoRef.current?.pause();
    void endLease(lease.id).then(() => {
      if (!transition.signal.aborted) onPlayEpisode(episode.contentId);
    });
  };

  const rootRef = useRef<HTMLDivElement>(null);
  const videoRef = useRef<HTMLVideoElement>(null);

  const { status, actions } = usePlaybackStatus();
  const { setError, setTracks } = actions;

  const [menu, setMenu] = useState<PlayerMenu | null>(null);
  const [wtMenu, setWtMenu] = useState(false);
  const [guideChannel, setGuideChannel] = useState<Channel | null>(null);
  const [scale, setScale] = useVideoScale();
  const [subStyle, setSubStyle] = useState<SubtitleStyle>({
    scale: prefs.subScale, style: prefs.subStyle, bold: prefs.subBold,
  });
  const { uiVisible, setUiVisible, poke } = useChromeVisibility(videoRef);

  /* Full-file target of an in-flight seek; the bar shows this until playback reaches it. */
  const [pendingSeek, setPendingSeek] = useState<number | null>(null);
  // Held-seek target for the seek closures, so a relative nudge starts from where
  // the bar is heading, not stale media time.
  const pendingSeekRef = useRef(pendingSeek);
  const holdSeek = useCallback((target: number | null) => {
    // Media keys can arrive in a burst before React commits the next position.
    pendingSeekRef.current = target;
    setPendingSeek(target);
  }, []);

  const choiceKey = live || catchup ? null : request.contentId;
  const seriesKey = choiceKey == null ? undefined : request.seriesPreferenceKey;
  const [initialChoices] = useState(() => readPlaybackChoices(choiceKey, seriesKey));
  // audio -1 = untouched; subs null = untouched, -1 = explicitly off.
  const chosenTracks = useRef<TrackChoices>({ ...initialChoices });
  useEffect(() => {
    if (choiceKey != null && seriesKey != null) seedSeriesPlaybackChoices(choiceKey, seriesKey);
  }, [choiceKey, seriesKey]);
  useEffect(() => {
    const video = videoRef.current!;
    video.defaultPlaybackRate = initialChoices.speed;
    video.playbackRate = initialChoices.speed;
  }, [initialChoices]);

  const finishPlayback = useCallback((httpStatus: number) => {
    if (episodeSwitch.current) return;
    toast(httpStatus === 403 ? t('player.forbidden') : t('player.revoked'), { tone: 'error' });
    if (httpStatus === 401) browserApiHttp.notifyUnauthorized();
    onClose();
  }, [onClose]);
  const grantRecovery = useRef<Promise<boolean> | null>(null);
  const recoverMediaGrant = useCallback((): Promise<boolean> => {
    if (grantRecovery.current) return grantRecovery.current;
    const attempt = refreshMediaGrant()
      .then((issued) => {
        leaseRef.current = withMediaGrant(leaseRef.current, issued);
        return true;
      })
      .catch((cause: unknown) => {
        finishPlayback((cause as ApiError).status ?? 410);
        return false;
      })
      .finally(() => {
        if (grantRecovery.current === attempt) grantRecovery.current = null;
      });
    grantRecovery.current = attempt;
    return attempt;
  }, [finishPlayback, leaseRef, refreshMediaGrant]);
  const terminatePlayback = useCallback((httpStatus: number) => {
    if (httpStatus === 410) {
      void recoverMediaGrant();
      return;
    }
    finishPlayback(httpStatus);
  }, [finishPlayback, recoverMediaGrant]);

  // Non-live files (VOD, downloads, raw-TS VOD) and catch-up go through the remux; live `.ts`
  // is excluded. Watch-together needs the same fact: a same-variant viewer shares its read.
  const remuxEligible = !live;
  // Whether this stream draws on the provider at all (downloads are local).
  const providerBacked = !direct;
  const liveKind = sourceKind(lease.streamUrl);
  // A room may retry a provider-full result when it has a shared transport or may negotiate a
  // shared remux. Fully capable direct-play VOD is the deliberate exception: after negotiation
  // says no remux is needed, each member retains a seat and the newcomer may receive 429.
  const sharesRoomRead = remuxEligible || (
    liveKind === 'hls' ? lease.sharedHlsUrl != null : lease.relayUrl != null
  );

  // Filled by useSessionReporter with a sender over its live socket, so watch-together sync
  // rides that socket in real time (with a POST fallback) instead of a request per event.
  const wsSend = useRef<((command: SessionCommandInput) => boolean) | null>(null);
  // startRemux is defined below; the room-audio command only fires later.
  const startRemuxRef = useRef<(audio: number) => void>(() => {});
  const wt = useWatchTogether({
    selfId: lease.id,
    video: videoRef,
    active: !status.error,
    live,
    sharesRoomRead,
    contentId: request.contentId,
    send: wsSend,
    // A controller changed the room's shared track: re-request the remux with it.
    onRoomAudio: (index) => {
      if (!remuxEligible) return;
      chosenTracks.current.audio = index;
      startRemuxRef.current(index);
    },
    // Show where the room is going, and count the next relative jump from there rather than
    // from an older local target.
    onRoomSeek: holdSeek,
  });
  // Room rights read from inside pickAudio without rebuilding it each roster change.
  const wtRef = useRef({ inRoom: false, canControl: false });
  wtRef.current = { inRoom: wt.inRoom, canControl: wt.canControl };
  // Live watched together uses the source-appropriate shared transport: untouched HLS resources
  // for an HLS channel, or the byte tee relay for raw TS.
  const roomLive = live && wt.inRoom;

  // Preparing a remux is itself a media request. Wait for the same admission
  // decision as the player, including the user's choice on the Join sheet.
  const holdForChoice = wt.checking || wt.choosing || wt.refusal != null;
  const remux = useRemuxSession({
    lease,
    leaseRef,
    contentId: request.contentId,
    sourceKey,
    catchup,
    eligible: remuxEligible,
    checking: holdForChoice,
    blocked: wt.blocked,
    inRoom: wt.inRoom,
    trackMenuOpen: menu === 'audio' || menu === 'subs',
    videoRef,
    chosenTracks,
    actions,
    recoverMediaGrant,
    // Remux preparation already performs its one grant refresh internally.
    onTerminate: finishPlayback,
  });
  startRemuxRef.current = remux.start;

  const activeSource = playbackSource({
    lease,
    remuxPlaylistUrl: remux.session?.playlistUrl ?? null,
    downloadId,
  });
  const activeUrl = activeSource?.url ?? '';
  const activeSourceKey = mediaSourceIdentity(activeUrl);
  const activeDirect = remux.session ? true : direct;
  const activeUrlRef = useRef(activeUrl);
  activeUrlRef.current = activeUrl;

  // Hold the engine while the provider check is in flight, and keep it off (with a clear
  // message) when the provider is full - so a blocked stream never plays in the background
  // or steals the connection from whoever is already watching.
  // The alone/together choice (and the check that precedes it) holds any content, downloads
  // included - there's no seat there, but the viewer still chooses whether to sync. A full
  // provider only blocks provider-backed streams.
  const holdForConnection = holdForChoice || (providerBacked && wt.blocked);
  // Live browser playback chooses between the compatible AAC transport and the original source
  // from the same ffmpeg availability result as remux. Do not race the probe and accidentally
  // mount pass-through HLS for the lifetime of the page.
  const holdForLiveAudioChoice = liveAudioTransportPending(live, roomLive, remux.available);
  const holdEngine = wt.transitioning || holdForConnection || (remuxEligible && !remux.session &&
    (remux.available == null ||
      (remux.available && (remux.state === 'idle' || remux.state === 'loading')))) ||
    holdForLiveAudioChoice;
  useEffect(() => {
    // Don't surface the limit error while the viewer is still choosing alone vs together - only
    // once they've picked alone and the provider really is full.
    if (wt.blocked && !wt.choosing) setError((old) => old ?? t('player.connectionLimit'));
    else if (!wt.blocked) setError((old) => (old === t('player.connectionLimit') ? null : old));
  }, [wt.blocked, wt.choosing, setError]);

  // Native <video> failures give no reason; probe the URL to surface an upstream
  // HTTP error instead of a misleading "cannot decode".
  const diagnoseNativeError = useCallback(async () => {
    const url = activeUrlRef.current;
    try {
      const response = await fetch(url, { headers: { Range: 'bytes=0-0' }, signal: AbortSignal.timeout(2_500) });
      if (!response.ok) {
        if (response.status === 409) {
          setError(t('error.sameContentAlreadyPlaying'));
          return;
        }
        if (response.status === 429) {
          setError(t('player.connectionLimit'));
          return;
        }
        if (isTerminalPlaybackStatus(response.status)) {
          terminatePlayback(response.status);
          return;
        }
        let message = `HTTP ${response.status}`;
        try { message = ((await response.json()) as { message?: string }).message || message; } catch { /* not json */ }
        setError(t('player.upstreamFailed', { message }));
        return;
      }
      try { await response.body?.cancel(); } catch { /* stream already closed */ }
    } catch { /* network failed; keep the generic message */ }
    setError((old) => old ?? t('player.decodeFailed'));
  }, [setError, terminatePlayback]);

  const { hlsRef, mpegtsRef } = usePlaybackEngine({
    lease,
    leaseRef,
    live,
    catchup,
    roomLive,
    hold: holdEngine,
    contentId: request.contentId,
    downloadId,
    activeUrl,
    activeSourceKey,
    sourceKey,
    videoRef,
    externalFullscreenHost: fullscreenHost != null,
    remux,
    chosenTracks,
    actions,
    recoverMediaGrant,
    onTerminate: terminatePlayback,
  });

  const nativeTracks = useMediaElement({
    videoRef,
    hlsRef,
    mpegtsRef,
    remuxRef: remux.ref,
    activeUrl,
    chosenTracks,
    actions,
    onEnded: onClose,
    onPlaying: remux.markPlaying,
    onRemuxDied: remux.markDied,
    onNativeError: diagnoseNativeError,
  });

  // ---- viewer actions ----

  const pickAudio = useCallback((index: number) => {
    // In a room the audio is shared: only a controller can change it, and the switch comes back
    // as a room-audio command that re-requests the remux for everyone, so don't touch local state.
    if (remux.ref.current && wtRef.current.inRoom) {
      if (wtRef.current.canControl) api.roomAudio(lease.id, index).catch(() => {});
      return;
    }
    const audioLabel = status.tracks.audio.names[index]?.slice(0, 256);
    chosenTracks.current.audio = index;
    chosenTracks.current.audioLabel = audioLabel;
    savePlaybackChoices(choiceKey, { audio: index, audioLabel }, seriesKey);
    setTracks((old) => ({ ...old, audio: { ...old.audio, current: index } }));
    if (remux.ref.current) {
      // Switching audio re-requests the playlist muxed with that track, reopened at
      // the current position.
      remux.start(index, pendingSeekRef.current ?? videoRef.current!.currentTime);
      return;
    }
    if (hlsRef.current) { hlsRef.current.audioTrack = index; return; }
    nativeTracks.current.audio.forEach((track, i) => { track.enabled = i === index; });
  }, [lease.id, remux.ref, remux.start, hlsRef, nativeTracks, setTracks, choiceKey, seriesKey, status.tracks.audio.names]);

  const pickSubtitle = useCallback((index: number) => {
    const subtitleLabel = status.tracks.subs.names[index]?.slice(0, 256);
    chosenTracks.current.subs = index;
    chosenTracks.current.subtitleLabel = subtitleLabel;
    savePlaybackChoices(choiceKey, { subs: index, subtitleLabel }, seriesKey);
    setTracks((old) => ({ ...old, subs: { ...old.subs, current: index } }));
    // hls.js aligns the cues to the video's timeline. Switching straight to another track
    // leaves the already-buffered stretch on the old track, so the new one shows nothing
    // until playback passes it; deselect first so it reloads from the current position.
    if (hlsRef.current) {
      const hls = hlsRef.current;
      hls.subtitleTrack = -1;
      if (index >= 0) requestAnimationFrame(() => {
        if (hlsRef.current === hls && chosenTracks.current.subs === index) hls.subtitleTrack = index;
      });
      return;
    }
    // 'hidden' not 'showing': cues fire for our overlay without browser rendering.
    nativeTracks.current.text.forEach((track, i) => { track.mode = i === index ? 'hidden' : 'disabled'; });
  }, [hlsRef, nativeTracks, setTracks, choiceKey, seriesKey, status.tracks.subs.names]);

  // The room's lock overlay stops pointers; keyboard and media keys arrive here regardless.
  const roomLocked = wt.loading;
  const togglePlay = useCallback(() => {
    if (roomLocked) return;
    const video = videoRef.current!;
    if (video.paused) video.play().catch(() => {});
    else video.pause();
  }, [roomLocked]);

  // hls.js (remux) and native players both seek in place; the whole file is addressable.
  const fullDuration = remux.session?.duration ?? status.time.duration;
  const [seekBurst] = useState(createSeekBurst);
  const batchSeeks = providerBacked && !!remux.session && !catchup && !wt.inRoom;
  const seekTo = useCallback((target: number) => {
    const video = videoRef.current;
    if (roomLocked || !video || !Number.isFinite(target)) return;
    // Never accumulate a virtual position past the end. The next rewind needs
    // to move immediately, even while the browser is still settling the seek.
    const duration = Number.isFinite(fullDuration) ? fullDuration : video.duration;
    const clamped = Math.max(0, duration > 0 ? Math.min(duration, target) : target);
    if (pendingSeekRef.current === clamped) return;
    holdSeek(clamped);
    const apply = () => { video.currentTime = clamped; };
    if (batchSeeks) seekBurst.request(apply);
    else apply();
  }, [batchSeeks, fullDuration, holdSeek, roomLocked, seekBurst]);

  const seekBy = useCallback((delta: number) => {
    // Start from the held target if any, else media time: a seek still buffering
    // would otherwise nudge from a stale position.
    const base = pendingSeekRef.current ?? videoRef.current!.currentTime;
    seekTo(base + delta);
  }, [seekTo]);

  const toggleMute = useCallback(() => {
    const video = videoRef.current!;
    video.muted = !video.muted;
  }, []);

  const changeVolume = useCallback((level: number) => {
    const video = videoRef.current!;
    video.volume = Math.min(1, Math.max(0, level));
    if (video.volume > 0 && video.muted) video.muted = false;
  }, []);

  const toggleFullscreen = useCallback(() => {
    const host = fullscreenHost?.current ?? rootRef.current;
    if (document.fullscreenElement) {
      document.exitFullscreen().catch(() => {});
    } else if (document.fullscreenEnabled !== false && host?.requestFullscreen) {
      host.requestFullscreen().catch(() => {});
    } else {
      // Some iPhones expose fullscreen only on the video element.
      const video = videoRef.current as (HTMLVideoElement & { webkitEnterFullscreen?: () => void }) | null;
      try { video?.webkitEnterFullscreen?.(); } catch { /* No video metadata yet. */ }
    }
  }, [fullscreenHost]);

  // Rotation lock only meaningful on touch devices.
  const canRotate = useMemo(
    () => typeof screen !== 'undefined' && !!screen.orientation
      && 'lock' in screen.orientation && window.matchMedia('(pointer: coarse)').matches,
    [],
  );
  const rotateScreen = useCallback(async () => {
    try {
      if (!document.fullscreenElement) await (fullscreenHost?.current ?? rootRef.current)?.requestFullscreen();
      const landscape = screen.orientation.type.startsWith('landscape');
      await (screen.orientation as unknown as { lock: (o: string) => Promise<void> })
        .lock(landscape ? 'portrait' : 'landscape');
    } catch { /* not supported here */ }
  }, [fullscreenHost]);

  usePlayerShortcuts({
    title, live, menu, guideOpen: !!guideChannel, watchTogetherOpen: wtMenu || wt.choosing, videoRef,
    onClose, poke, togglePlay, toggleMute, seekBy, changeVolume, toggleFullscreen,
  });

  // ---- derived playback view ----

  useEffect(() => {
    holdSeek(null);
    return seekBurst.cancel;
  }, [sourceKey, activeSourceKey, status.error, holdSeek, batchSeeks, seekBurst]);
  // Release the held seek target once media reaches it (within ~1.5s).
  useEffect(() => {
    if (pendingSeek == null || seekBurst.pending) return;
    const position = status.time.position;
    if (isFinite(position) && Math.abs(position - pendingSeek) < 1.5) {
      holdSeek(null);
    }
  }, [status.time.position, pendingSeek, holdSeek, seekBurst]);
  // Time updates can continue indefinitely after a browser snaps to a nearby
  // keyframe. Only another seek should extend the deadline.
  useEffect(() => {
    if (pendingSeek == null) return;
    const timer = window.setTimeout(() => holdSeek(null), PENDING_SEEK_TIMEOUT_MS);
    return () => window.clearTimeout(timer);
  }, [pendingSeek, holdSeek]);

  // Report playback to the activity dashboard. Engine mirrors the wiring module's choice;
  // remux takes precedence since it re-serves the source as HLS.
  const reportEngine = status.audioTranscoded
    ? 'mpegts'
    : reportedEngine(liveKind, roomLive, remux.session != null);
  useSessionReporter(lease.id, {
    title,
    kind: request.kind ?? (catchup ? 'catchup' : live ? 'live' : 'movie'),
    logo: request.logo ?? null,
    live,
    durationSec: fullDuration,
    engine: reportEngine,
    direct: activeDirect,
    audioTranscoded: status.audioTranscoded,
    // Engine is held while ffmpeg probes the file; report "preparing" so the
    // dashboard shows that, not the transient pre-remux (proxied) mode.
    preparing: holdEngine,
    remuxId: remux.session?.id ?? null,
  }, videoRef, wt.onCommand, wsSend, () => {
    toast(t('player.revoked'), { tone: 'error' });
    onClose();
  });

  // Buffering means we're waiting on data (initial load, a seek, a stall) - show the spinner even
  // while paused, so a loading player never shows a resting play icon. A deliberate pause clears
  // buffering (the media has data), so it correctly shows play then.
  const busy = holdEngine || remux.state === 'loading' || status.buffering || wt.loading;
  const visibleError = status.error ?? wt.refusal;
  const tracksEmptyText =
    remux.state === 'loading' || holdEngine ? t('player.remuxPreparing')
      : remux.session || remux.state === 'none' ? t('player.noExtraTracks')
        : t('player.noTracks');

  const chromeTarget = (e: { target: EventTarget }) => {
    const target = e.target as HTMLElement;
    // The frame, the video, or the chrome overlay's empty area.
    return target === rootRef.current || target === videoRef.current
      || target.classList.contains('player-ui');
  };

  return (
    <div ref={rootRef} className={`player-frame${uiVisible ? '' : ' chrome-hidden'}`}
         onPointerMove={poke}
         onClick={(e) => {
           if (chromeTarget(e)) {
             if (uiVisible) setUiVisible(false); else poke();
           }
         }}
         onDoubleClick={(e) => {
           if (!chromeTarget(e)) return;
           const zone = e.clientX / window.innerWidth;
           if (!live && zone < 1 / 3) { seekBy(-prefs.seekSeconds); poke(); }
           else if (!live && zone > 2 / 3) { seekBy(prefs.seekSeconds); poke(); }
           else toggleFullscreen();
         }}>
      <video ref={videoRef} autoPlay playsInline
             className={scale === 'zoom' ? 'zoom' : scale === 'stretch' ? 'stretch' : undefined} />

      <PlayerOverlays
        error={visibleError}
        busy={busy}
        uiVisible={uiVisible}
        cueText={status.cueText}
        subStyle={subStyle}
        wt={wt}
        onClose={onClose}
      />

      {!visibleError && !wt.choosing && (
        <PlayerControls
          title={title}
          live={live}
          catchup={catchup}
          channelId={channelId}
          guideAvailable={hasGuide ?? !!tvgId}
          wt={wt}
          uiVisible={uiVisible}
          paused={status.paused}
          busy={busy}
          duration={fullDuration}
          // Bar position: the held seek target, else live media.
          position={pendingSeek ?? status.time.position}
          bufferedEnd={status.bufferedEnd}
          canRotate={canRotate}
          previousEpisode={wt.inRoom ? null : episodeNeighbors?.previous}
          nextEpisode={wt.inRoom ? null : episodeNeighbors?.next}
          onPlayEpisode={switchEpisode}
          onTogglePlay={togglePlay}
          onSeekBy={seekBy}
          onSeekTo={seekTo}
          onOpenMenu={setMenu}
          onOpenWatchTogether={() => setWtMenu(true)}
          onGuideChannel={setGuideChannel}
          onRotate={rotateScreen}
          onPip={() => videoRef.current?.requestPictureInPicture?.().catch(() => {})}
          onToggleFullscreen={toggleFullscreen}
          onClose={onClose}
          poke={poke}
        />
      )}

      {menu === 'speed' && (
        <MenuSheet title={t('player.speed')} options={SPEEDS.map((s) => `${s}×`)}
                   selected={SPEEDS.indexOf(videoRef.current?.playbackRate ?? 1)}
                   onPick={(i) => {
                     const speed = SPEEDS[i] ?? 1;
                     const video = videoRef.current!;
                     video.defaultPlaybackRate = speed;
                     video.playbackRate = speed;
                     savePlaybackChoices(choiceKey, { speed }, seriesKey);
                   }}
                   onDismiss={() => setMenu(null)} container={rootRef.current} />
      )}
      {menu === 'scale' && (
        <MenuSheet title={t('player.scaling')}
                   options={[t('settings.scaleFit'), t('settings.scaleZoom'), t('settings.scaleStretch')]}
                   selected={SCALE_MODES.indexOf(scale as typeof SCALE_MODES[number])}
                   onPick={(i) => {
                     const mode = SCALE_MODES[i] ?? 'fit';
                     setScale(mode);
                   }}
                   onDismiss={() => setMenu(null)} container={rootRef.current} />
      )}
      {menu === 'audio' && (
        <MenuSheet title={t('player.audio')} options={status.tracks.audio.names}
                   selected={status.tracks.audio.current}
                   onPick={pickAudio} emptyText={tracksEmptyText}
                   onDismiss={() => setMenu(null)} container={rootRef.current} />
      )}
      {menu === 'subs' && (
        <MenuSheet title={t('player.subtitles')}
                   options={status.tracks.subs.names.length ? [t('player.off'), ...status.tracks.subs.names] : []}
                   selected={status.tracks.subs.current + 1}
                   onPick={(i) => pickSubtitle(i - 1)} emptyText={tracksEmptyText}
                   headerAction={
                     <IconBtn name="settings" label={t('player.subtitleStyle')} className="self-center"
                              onClick={() => setMenu('subStyle')} />
                   }
                   onDismiss={() => setMenu(null)} container={rootRef.current} />
      )}
      {menu === 'subStyle' && (
        <SubtitleStyleSheet
          value={subStyle}
          onChange={(next) => {
            setSubStyle(next);
            prefs.subScale = next.scale; prefs.subStyle = next.style; prefs.subBold = next.bold;
          }}
          onDismiss={() => setMenu('subs')} container={rootRef.current} />
      )}
      {guideChannel && (
        <GuideSheet
          channel={guideChannel}
          container={rootRef.current}
          onDismiss={() => setGuideChannel(null)}
          onPlayCatchup={(cid, startMs, endMs) => { setGuideChannel(null); onPlayCatchup(cid, startMs, endMs); }}
        />
      )}
      {(wtMenu || (wt.choosing && !visibleError)) && (
        <WatchTogetherSheet wt={wt} container={rootRef.current}
                            onDismiss={wt.choosing ? onClose : () => setWtMenu(false)} />
      )}
    </div>
  );
}
