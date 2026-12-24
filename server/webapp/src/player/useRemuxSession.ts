// The server-side remux: the file re-served as a VOD HLS playlist so every track is exposed,
// undecodable audio is normalized, and catch-up gets a seekable timeline.
//
// Non-live files (VOD, downloads, raw-TS VOD) and catch-up all go through it. A session is
// keyed by the audio track and the share group, so switching either re-requests one and
// releases the old read - this viewer never holds two of the provider's connections at once.

import { PLAYBACK_HISTORY_TIMEOUT_MS, resumePosition } from '../watchProgress';
import { MutableRefObject, RefObject, useCallback, useEffect, useRef, useState } from 'react';
import { api, ApiError, PlaybackLease } from '../api';
import { reportError } from '../errors';
import { t } from '../i18n';
import { isTerminalPlaybackStatus } from './mediaGrant';
import { matchingTrack, type TrackChoices } from './playbackChoices';
import { PlaybackStatusActions } from './playbackStatus';

/** Automatic retries after a failed prepare, then one more per track-menu opening. */
const MAX_AUTOMATIC_RETRIES = 3;

export interface RemuxSession {
  id: string;
  playlistUrl: string;
  duration: number | null;
  /** The resume/switch position hls.js opens the playlist at. */
  startAt: number;
  /** Video the browser claimed it can decode, so the server copied it instead of transcoding. */
  nativeCopy: boolean;
  /** The muxed-in audio track; switching re-requests the session. */
  audio: number;
}

export type RemuxState = 'idle' | 'loading' | 'none' | 'failed';

export interface RemuxController {
  session: RemuxSession | null;
  state: RemuxState;
  /** Reuse the pending history read if the probe selects direct playback. */
  takeDirectResume?: () => Promise<number> | undefined;
  /** null until the ffmpeg availability probe answers. */
  available: boolean | null;
  /** Both readable from inside the engine's closures. */
  ref: MutableRefObject<RemuxSession | null>;
  availableRef: MutableRefObject<boolean | null>;
  /** Prepare (or re-request) the session with [audio], opening at [startAt] seconds. Omit it to
   *  keep the current position, including while the element is between two attachments. */
  start: (audio: number, startAt?: number) => void;
  /** The remux is producing frames: never leave the menus stuck on "preparing". */
  markPlaying: () => void;
  /** The remux stream died; retry (transcoding if a copy was at fault). */
  markDied: () => void;
}

export function useRemuxSession(opts: {
  lease: PlaybackLease;
  leaseRef: MutableRefObject<PlaybackLease>;
  contentId: string;
  /** Identity of the mounted source; a change releases the session it belonged to. */
  sourceKey: string;
  catchup: boolean;
  /** Non-live content is served through the remux. */
  eligible: boolean;
  /** Provider check in flight: don't open a read that is about to be refused. */
  checking: boolean;
  /** The provider is full and this stream would need its own connection. */
  blocked: boolean;
  inRoom: boolean;
  /** An open track menu earns one extra retry after the automatic ones are used up. */
  trackMenuOpen: boolean;
  videoRef: RefObject<HTMLVideoElement | null>;
  chosenTracks: MutableRefObject<TrackChoices>;
  actions: PlaybackStatusActions;
  recoverMediaGrant: () => Promise<boolean>;
  onTerminate: (status: number) => void;
}): RemuxController {
  const {
    lease, leaseRef, contentId, sourceKey, catchup, eligible, checking, blocked, inRoom,
    trackMenuOpen, videoRef, chosenTracks, actions, recoverMediaGrant, onTerminate,
  } = opts;
  const { setError, setTracks } = actions;

  const [session, setSession] = useState<RemuxSession | null>(null);
  const [state, setState] = useState<RemuxState>('idle');
  const [available, setAvailable] = useState<boolean | null>(null);
  const ref = useRef(session);
  useEffect(() => { ref.current = session; }, [session]);
  const requestSequence = useRef(0);
  // A lease has one attachment per remux ID, even when two starts returned it.
  // Defer cleanup until the newest response identifies the attachment it needs.
  const pendingRequest = useRef<number | null>(null);
  const displaced = useRef(new Set<string>());
  const directResume = useRef<Promise<number> | undefined>(undefined);
  const takeDirectResume = useCallback(() => {
    // A later reattach needs fresh history, never this opening position.
    const pending = directResume.current;
    directResume.current = undefined;
    return pending;
  }, []);
  const availableRef = useRef(available);
  useEffect(() => { availableRef.current = available; }, [available]);
  const lastStartAt = useRef(0);
  const reopenAt = useCallback(
    () => videoRef.current?.currentTime || lastStartAt.current,
    [videoRef],
  );

  const release = useCallback((id: string) => {
    const current = leaseRef.current;
    api.remuxStop(id, current.id, current.mediaGrant);
  }, [leaseRef]);

  useEffect(() => {
    // Switching files: release the old session (frees its provider connection).
    requestSequence.current++;
    const previous = ref.current;
    if (previous) release(previous.id);
    ref.current = null;
    setSession(null);
    setState('idle');
    lastStartAt.current = 0;
    directResume.current = undefined;
    setError(null);
  }, [sourceKey, lease.id, release, setError]);

  useEffect(() => {
    let active = true;
    api.remuxAvailable()
      .then((r) => { if (active) setAvailable(r.available); })
      .catch(() => { if (active) setAvailable(false); });
    return () => { active = false; };
  }, []);

  // Closing releases the session so nothing keeps reading the provider.
  useEffect(() => () => {
    requestSequence.current++;
    const current = ref.current;
    ref.current = null;
    if (current) release(current.id);
  }, [release]);

  const startRemux = useCallback(async (
    audio: number, position: number | Promise<number>, audioLabel?: string, retryGrant = true,
  ) => {
    const request = ++requestSequence.current;
    pendingRequest.current = request;
    const audioIndex = Math.max(0, audio);
    const previousId = ref.current?.id;
    const openingPosition = videoRef.current?.currentTime;
    const requestLease = leaseRef.current;
    setState('loading');
    try {
      // The tab id lets the server group this read: alone it's ours, in a room it's shared, and
      // there the room's audio track overrides what we asked - result.audio is what it used.
      const result = await (audioLabel == null
        ? api.remuxStart(requestLease.remuxStartUrl, audioIndex, catchup)
        : api.remuxStart(requestLease.remuxStartUrl, audioIndex, catchup, audioLabel));
      const requestedStart = await position;
      const currentLease = leaseRef.current;
      if (request !== requestSequence.current || currentLease.id !== requestLease.id) {
        if (currentLease.id === requestLease.id && pendingRequest.current === requestSequence.current) {
          displaced.current.add(result.id);
        } else if (ref.current?.id !== result.id) {
          api.remuxStop(
            result.id,
            requestLease.id,
            currentLease.id === requestLease.id
              ? currentLease.mediaGrant
              : requestLease.mediaGrant,
          );
        }
        return;
      }
      // The old engine stays interactive during a track switch or recovery.
      // Follow a later seek (including a rewind to zero) into the new playlist.
      const video = videoRef.current;
      const startAt = video && video.readyState >= 1 && video.currentTime !== openingPosition
        ? video.currentTime : requestedStart;
      lastStartAt.current = startAt;
      // Switching audio or share group makes a new session; release the old one so this viewer
      // never holds two of the provider's connections at once.
      if (previousId && previousId !== result.id) {
        api.remuxStop(previousId, currentLease.id, currentLease.mediaGrant);
      }
      chosenTracks.current.audio = result.audio;
      const next = {
        id: result.id,
        playlistUrl: result.playlistUrl,
        duration: result.duration ?? ref.current?.duration ?? null,
        startAt,
        nativeCopy: result.nativeVideoCopy,
        audio: result.audio,
      };
      ref.current = next;
      setSession(next);
      const subtitles = result.subtitleTracks ?? [];
      const chosen = chosenTracks.current;
      setTracks({
        audio: { names: result.audioTracks, current: result.audio },
        subs: { names: subtitles, current: matchingTrack(chosen.subs, chosen.subtitleLabel, subtitles) ?? -1 },
      });
    } catch (cause) {
      if (request !== requestSequence.current) return;
      if (retryGrant && cause instanceof ApiError && cause.status === 410) {
        const recovered = await recoverMediaGrant();
        if (recovered && request === requestSequence.current) {
          void startRemux(audio, position, audioLabel, false);
        }
        return;
      }
      if (cause instanceof ApiError && isTerminalPlaybackStatus(cause.status)) {
        onTerminate(cause.status);
        return;
      }
      if (cause instanceof ApiError && cause.code === 'no_extra_tracks') {
        // A directly playable source can attach immediately. Its normal
        // loadedmetadata handler will apply history unless a seek wins first.
        directResume.current = Promise.resolve(position);
        setState('none');
        setSession(null);
        return;
      }
      const startAt = await position;
      if (request !== requestSequence.current) return;
      lastStartAt.current = startAt;
      // Provider connection limit reached: surface it as a player error like the
      // decode failure, not a passing toast.
      if ((cause as ApiError).status === 429) {
        setState('failed');
        setSession(null);
        setError(t('player.connectionLimit'));
        return;
      }
      setState('failed');
      setSession(null);
      reportError(cause);
    } finally {
      if (request === pendingRequest.current) {
        pendingRequest.current = null;
        for (const id of displaced.current) {
          if (id !== ref.current?.id && id !== previousId) release(id);
        }
        displaced.current.clear();
      }
    }
  }, [
    catchup, chosenTracks, leaseRef, release, onTerminate, recoverMediaGrant, setError, setTracks, videoRef,
  ]);

  // Engine closures re-request the session without re-running on every prepare.
  const startRef = useRef(startRemux);
  startRef.current = startRemux;
  const start = useCallback((audio: number, startAt = reopenAt()) => {
    void startRef.current(audio, startAt);
  }, [reopenAt]);

  // Prepare when the file opens, at the saved resume position so hls.js starts there and the
  // track menus are populated early. Held off until the connection check clears, so a full
  // provider isn't opened just to be refused.
  useEffect(() => {
    if (!eligible || available !== true || session || state !== 'idle') return;
    if (checking || blocked) return;
    // The server probes the media independently of the playhead. Overlap the two
    // reads and bound the optional history lookup before attaching the playlist.
    const current = reopenAt();
    const position = catchup || inRoom || current > 0 ? current : api.resumeAll(PLAYBACK_HISTORY_TIMEOUT_MS)
      .then(points => resumePosition(points.find(point => point.contentId === contentId)) / 1000)
      .catch(() => 0);
    const chosen = chosenTracks.current;
    void startRemux(chosen.audio, position, inRoom ? undefined : chosen.audioLabel);
  }, [
    eligible, available, session, state, sourceKey, catchup,
    startRemux, reopenAt, checking, blocked, contentId, chosenTracks, inRoom,
  ]);

  // Joining always sends room-audio after the roster. That command owns the switch
  // to the shared stream. Starting another prepare here races the same attachment.
  // Leaving has no such command, so release the shared source and recheck admission.
  const wasInRoom = useRef(false);
  useEffect(() => {
    const left = wasInRoom.current && !inRoom;
    wasInRoom.current = inRoom;
    if (!left || !ref.current) return;
    lastStartAt.current = reopenAt();
    release(ref.current.id);
    ref.current = null;
    setSession(null);
    setState('idle');
  }, [inRoom, reopenAt, release]);

  // The remux is the only path to sound for undecodable audio (AC3/E-AC3/DTS), so a failed
  // prepare can't be left as silent direct playback. Usual cause: a single-connection provider
  // where the first ffprobe still holds the connection; the probe is then cached, so retries
  // (with backoff) generally get in.
  const retries = useRef(0);
  useEffect(() => { retries.current = 0; }, [sourceKey]);
  useEffect(() => {
    if (checking || blocked || state !== 'failed' || !eligible || available !== true) return;
    if (retries.current >= MAX_AUTOMATIC_RETRIES) return;
    retries.current += 1;
    const timer = setTimeout(
      () => void startRemux(chosenTracks.current.audio, reopenAt(), ref.current || inRoom ? undefined : chosenTracks.current.audioLabel),
      1500 * retries.current,
    );
    return () => clearTimeout(timer);
  }, [state, eligible, available, startRemux, reopenAt, chosenTracks, inRoom, checking, blocked]);

  // One extra retry per track-menu opening, after the automatic ones are used up.
  const menuRetried = useRef(false);
  useEffect(() => {
    if (!trackMenuOpen) { menuRetried.current = false; return; }
    if (menuRetried.current || state !== 'failed' || !eligible || available !== true) return;
    menuRetried.current = true;
    void startRemux(Math.max(0, chosenTracks.current.audio), reopenAt());
  }, [trackMenuOpen, state, eligible, available, startRemux, reopenAt, chosenTracks]);

  const markPlaying = useCallback(() => {
    setState((current) => (current === 'loading' ? 'idle' : current));
  }, []);

  const markDied = useCallback(() => {
    requestSequence.current++;
    ref.current = null;
    setSession(null);
    setState('failed');
  }, []);

  return {
    session, state, available, ref, availableRef, start, markPlaying, markDied,
    takeDirectResume: state === 'none' ? takeDirectResume : undefined,
  };
}
