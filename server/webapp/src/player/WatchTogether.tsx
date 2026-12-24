// Watch-together: viewers on the same content/source variant share a room, reached from the group icon in
// the player's top bar (no banner over the video). The host owns the room and can grant
// control; every controller drives play/pause/seek and the rest mirror it in real time.
// Handshake, roster and sync all ride the session command channel (useSessionReporter), so
// there is no second socket. When the provider's connections are all in use and this stream
// would need its own, playback is blocked with a clear message instead of cutting someone off.

import { MutableRefObject, RefObject, useCallback, useEffect, useRef, useState } from 'react';
import {
  api, RoomMember, SessionCommand, SessionCommandInput, SyncState, WatchIntentPeer,
} from '../api';
import { Icon } from '../components/Icons';
import { Sheet, toast } from '../components/Primitives';
import {
  errorMessage, GENERIC, reportError, reportSuccess,
} from '../errors';
import { t } from '../i18n';
import { createSeekBurst } from './seekBurst';
import { sessionCommandGeneration } from './sessionProtocol';

// The driver's state is pushed the instant it plays/pauses/seeks, plus this tick to catch a
// fresh joiner up and re-align after buffering.
const ANCHOR_MS = 2000;
// A deliberate seek is applied when off by more than this (small, so it feels tight)...
const SEEK_SNAP_SEC = 0.75;
// ...while the periodic anchor only corrects a real desync (a joiner, a long buffer), so
// keyframe-rounding between players never turns into a tug-of-war of little seeks.
const ANCHOR_DRIFT_SEC = 4;
// After a seek, a stream (especially a remuxed VOD) takes a moment to land on the new spot; for
// this long we treat its position as still settling, so no one broadcasts or trusts a stale one.
const SETTLE_MS = 4000;
const SETTLE_TOL_MS = 1500;
// Applying a peer's play/pause/rate fires the element's own event within a few ms.
const ECHO_MS = 800;

type Peer = { peerId: string; peerName: string };
type JoinPeer = Peer & { requestId: string };

export interface WatchTogether {
  selfId: string;
  /** Show the group icon in the top bar. */
  available: boolean;
  /** A request is waiting (badge on the icon). */
  hasPending: boolean;
  inRoom: boolean;
  members: RoomMember[];
  isHost: boolean;
  canControl: boolean;
  /** Viewers on this content we could join (when not yet in a room). */
  peers: WatchIntentPeer[];
  joinRequests: JoinPeer[];
  controlRequests: Peer[];
  /** Provider check in flight - hold playback so we never open a doomed connection. */
  checking: boolean;
  /** The provider is full and this stream needs its own connection: don't play. */
  blocked: boolean;
  /** Someone's already on this content: hold playback until the viewer picks alone or together. */
  choosing: boolean;
  /** This account already has an older lease for the content, so independent play is forbidden. */
  requiresJoin: boolean;
  /** Typed refusal shown inline after the viewer declines a required own-device join. */
  refusal: string | null;
  /** The room is reloading a changed track: lock controls and show loading until all are back. */
  loading: boolean;
  /** A membership transition is in flight; do not open a solo provider connection yet. */
  transitioning: boolean;
  /** Ask the server to admit independent play; required own-device duplicates are refused. */
  watchAlone: () => Promise<void>;
  ask: (peerId: string) => void;
  answerJoin: (requestId: string, accept: boolean) => Promise<void>;
  requestControl: () => Promise<void>;
  answerControl: (peerId: string, grant: boolean) => Promise<void>;
  /** Host hands a member control (or takes it back) directly. */
  setControl: (id: string, grant: boolean) => Promise<void>;
  kick: (id: string) => Promise<void>;
  leave: () => Promise<void>;
  /** Pass to useSessionReporter so room commands reach this hook. */
  onCommand: (command: SessionCommand) => void;
}

export function useWatchTogether(opts: {
  selfId: string;
  video: RefObject<HTMLVideoElement | null>;
  /** The player is up on real content (not an error), so an intent check is worthwhile. */
  active: boolean;
  live: boolean;
  /** The active source has a real room transport, so a room may clear provider-full. */
  sharesRoomRead: boolean;
  contentId: string;
  /** Sends a frame over the live socket (false when it's down); sync falls back to a POST. */
  send: MutableRefObject<((command: SessionCommandInput) => boolean) | null>;
  /** A controller changed the room's shared audio track: re-request the remux with it. */
  onRoomAudio?: (index: number) => void;
  /** The room moved this player: the target in seconds, before the stream lands there. */
  onRoomSeek?: (target: number) => void;
}): WatchTogether {
  const {
    selfId, video, active, live, sharesRoomRead, contentId, send,
  } = opts;
  const roomAudioRef = useRef(opts.onRoomAudio); roomAudioRef.current = opts.onRoomAudio;
  const roomSeekRef = useRef(opts.onRoomSeek); roomSeekRef.current = opts.onRoomSeek;

  const [members, setMembers] = useState<RoomMember[]>([]);
  const [inRoom, setInRoom] = useState(false);
  const inRoomRef = useRef(false);
  inRoomRef.current = inRoom;
  const [peers, setPeers] = useState<WatchIntentPeer[]>([]);
  const [joinRequests, setJoinRequests] = useState<JoinPeer[]>([]);
  const [controlRequests, setControlRequests] = useState<Peer[]>([]);
  const [checking, setChecking] = useState(true);
  const [recheckNonce, setRecheckNonce] = useState(0);
  const [blocked, setBlocked] = useState(false);
  const [requiresJoin, setRequiresJoin] = useState(false);
  const [refusal, setRefusal] = useState<string | null>(null);
  // 'pending' while someone is already on this content and the viewer hasn't said whether to watch
  // alone or together - playback is held until they choose, so a seat is never taken by surprise.
  const [choice, setChoice] = useState<'pending' | 'decided'>('decided');
  // True while the room reloads a changed track: everyone holds, controls lock, and playback only
  // resumes once every member has reloaded (or a safety timeout fires), so no one runs ahead.
  const [loading, setLoading] = useState(false);
  const [transitioning, setTransitioning] = useState(false);
  const [barrierGeneration, setBarrierGeneration] = useState<number | null>(null);
  const membersRef = useRef<RoomMember[]>([]);
  membersRef.current = members;
  const loadingRef = useRef(false);
  const barrierGenerationRef = useRef<number | null>(null);
  const resumeAfterBarrierRef = useRef(false);

  const self = members.find((m) => m.id === selfId);
  const isHost = !!self?.host;
  const canControl = !!self?.controller;

  const liveRef = useRef(live); liveRef.current = live;
  // The content the room was formed on, so navigating elsewhere drops us out of it.
  const roomContent = useRef<string | null>(null);
  // The content whose provider we've already checked, so we only ask once - reset on leaving a
  // room so a member dropped back to solo is re-checked (and blocked if there's no free seat).
  const checked = useRef<string | null>(null);
  // The last play/pause/rate we applied for the room (with when), so our own resulting events
  // aren't echoed straight back. Seeks are matched by target instead: see knownSeek.
  const lastApplied = useRef<{ paused: boolean; rate: number; atMs: number } | null>(null);
  // Target (ms) of the element's in-flight seek when the room already knows about it, because a
  // peer asked for it or we announced it. A slow provider can take many seconds to land a seek,
  // so no time window can tell an echo from a new jump.
  const knownSeek = useRef<number | null>(null);
  // From a source being (re)attached until it can play. The element sits at zero and then jumps
  // to its opening position; none of that is a viewer driving the room.
  const attaching = useRef(true);
  // The first jump goes out at once, a held key only once it settles.
  const [announcement] = useState(createSeekBurst);
  // Where a just-issued seek is heading. Until our stream lands there (or it times out) we neither
  // broadcast our transient position nor let a stale drift anchor rewind us.
  const pendingSeek = useRef<{ ms: number; atMs: number } | null>(null);
  // A roster-growth snap waits here if a newly promoted host is still landing its predecessor's
  // seek. The ordinary anchor loop sends it as soon as the local position is authoritative.
  const pendingHostSnap = useRef(false);
  // True while a seek is still landing; clears once we're within tolerance of the target.
  const settling = useCallback((v: HTMLVideoElement) => {
    const p = pendingSeek.current;
    if (!p) return false;
    if (performance.now() - p.atMs > SETTLE_MS || Math.abs((v.currentTime || 0) * 1000 - p.ms) < SETTLE_TOL_MS) {
      pendingSeek.current = null;
      return false;
    }
    return true;
  }, []);
  // Whether our position may speak for the room, rather than a stream still catching up.
  const authoritative = useCallback((v: HTMLVideoElement) =>
    !loadingRef.current && !attaching.current && !v.seeking && v.readyState >= 3 && !settling(v),
  [settling]);

  const resetRoom = useCallback(() => {
    roomContent.current = null;
    loadingRef.current = false;
    barrierGenerationRef.current = null;
    resumeAfterBarrierRef.current = false;
    pendingHostSnap.current = false;
    setBarrierGeneration(null);
    setLoading(false);
    // Dropped back to solo (left or kicked): re-check the provider - if it's full now, this viewer
    // gets the limit error instead of quietly holding a seat it no longer shares.
    checked.current = null;
    setChecking(true);
    setRecheckNonce((n) => n + 1);
    inRoomRef.current = false;
    setInRoom(false);
    setRequiresJoin(false);
    setRefusal(null);
    setMembers([]);
    membersRef.current = [];
    setJoinRequests([]);
    setControlRequests([]);
  }, []);

  const leave = useCallback(async () => {
    setTransitioning(true);
    try {
      await api.sessionLeave(selfId);
      resetRoom();
    } catch (cause) {
      reportError(cause, { [GENERIC]: () => t('watch.leaveFailed') });
      throw new Error(t('watch.leaveFailed'));
    } finally {
      setTransitioning(false);
    }
  }, [selfId, resetRoom]);

  // Ask a specific viewer to watch together (there can be several on the same variant).
  const ask = useCallback((peerId: string) => {
    toast(t('watch.requesting'));
    api.joinRequest(selfId, peerId)
      .catch((cause: unknown) => {
        // Another own-device request may atomically pull this lease into the same room first.
        // The losing request then gets 404 because it is already a member, which is success from
        // this client's point of view and must not surface as a contradictory failure toast.
        if (!inRoomRef.current) {
          reportError(cause, { [GENERIC]: () => t('watch.requestFailed') });
        }
      });
  }, [selfId]);

  const answerJoin = useCallback(async (requestId: string, accept: boolean) => {
    try {
      await api.joinAnswer(selfId, requestId, accept);
      setJoinRequests((list) => list.filter((r) => r.requestId !== requestId));
    } catch (cause) {
      reportError(cause, { [GENERIC]: () => t('watch.actionFailed') });
    }
  }, [selfId]);

  const requestControl = useCallback(async () => {
    try {
      await api.requestControl(selfId, true);
      toast(t('watch.controlAsked'));
    } catch (cause) {
      reportError(cause, { [GENERIC]: () => t('watch.actionFailed') });
    }
  }, [selfId]);

  const answerControl = useCallback(async (peerId: string, grant: boolean) => {
    try {
      await api.grantControl(selfId, peerId, grant);
      setControlRequests((list) => list.filter((r) => r.peerId !== peerId));
    } catch (cause) {
      reportError(cause, { [GENERIC]: () => t('watch.actionFailed') });
    }
  }, [selfId]);

  const kick = useCallback(async (id: string) => {
    try {
      await api.kick(selfId, id);
    } catch (cause) {
      reportError(cause, { [GENERIC]: () => t('watch.actionFailed') });
    }
  }, [selfId]);

  const setControl = useCallback(async (id: string, grant: boolean) => {
    try {
      await api.setControl(selfId, id, grant);
    } catch (cause) {
      reportError(cause, { [GENERIC]: () => t('watch.actionFailed') });
    }
  }, [selfId]);

  const applySync = useCallback((sync: NonNullable<SessionCommand['sync']>) => {
    const v = video.current;
    if (!v) return;
    lastApplied.current = { paused: sync.paused, rate: sync.rate, atMs: performance.now() };
    if (sync.paused && !v.paused) v.pause();
    else if (!sync.paused && v.paused) v.play().catch(() => {});
    if (sync.rate > 0 && v.playbackRate !== sync.rate) v.playbackRate = sync.rate;
    const target = sync.positionMs / 1000;
    if (liveRef.current || !isFinite(target)) return;
    if (sync.seek) {
      // The newest deliberate jump wins, even over a seek of ours that is still in flight:
      // dropping it would leave us reading the room's shared remux at an abandoned position.
      announcement.cancel();
      pendingSeek.current = { ms: sync.positionMs, atMs: performance.now() };
    } else {
      // While our own seek is still landing, ignore a peer's drift anchor: it's a stale position
      // reported by a stream that hasn't caught up, and would rewind us right off the new spot.
      const p = pendingSeek.current;
      if (v.seeking || (p && performance.now() - p.atMs < SETTLE_MS
          && Math.abs(sync.positionMs - p.ms) > SETTLE_TOL_MS)) return;
    }
    if (Math.abs(v.currentTime - target) <= (sync.seek ? SEEK_SNAP_SEC : ANCHOR_DRIFT_SEC)) return;
    v.currentTime = target;
    // Read back: the browser clamps a target past its own idea of the duration.
    knownSeek.current = v.currentTime * 1000;
    roomSeekRef.current?.(target);
  }, [announcement, video]);

  // Send our playback state to the room, over the live socket (falling back to a POST). Event
  // sends are guarded so applying a peer's state doesn't bounce straight back; the anchor always
  // sends. [seek] tells receivers this is a deliberate jump, not a drift correction.
  const broadcast = useCallback((guarded: boolean, seek: boolean) => {
    const v = video.current;
    if (!v) return;
    // Silent during a track-change reload or while a source attaches: the pauses, plays and
    // seeks those cause aren't real drives, and the element's position means nothing yet.
    if (loadingRef.current || attaching.current) return;
    // Hold back only the periodic anchor (never a real play/pause/rate/seek action) while our own
    // playback isn't settled - mid-seek, still buffering, or a seek still landing. A loading peer
    // that kept anchoring its stuck position would rewind everyone else again and again; but a
    // deliberate rate or pause change must always propagate, or peers drift apart.
    if (!guarded && !seek && !authoritative(v)) return;
    const state: SyncState = {
      positionMs: Math.floor((v.currentTime || 0) * 1000), paused: v.paused, rate: v.playbackRate || 1, seek,
    };
    if (seek) {
      pendingSeek.current = { ms: state.positionMs, atMs: performance.now() };
      knownSeek.current = v.seeking ? state.positionMs : null;
    } else if (guarded) {
      // Suppress only the echo of a just-applied room state. Once the viewer has really acted,
      // toggling back to that state is their action too.
      const last = lastApplied.current;
      if (last && performance.now() - last.atMs < ECHO_MS
          && last.paused === state.paused && last.rate === state.rate) return;
      lastApplied.current = null;
    }
    if (!send.current?.({ type: 'sync', sync: state })) api.sessionSync(selfId, state);
  }, [authoritative, selfId, video, send]);

  const onCommand = useCallback((command: SessionCommand) => {
    if (command.type === 'pause' || command.type === 'play') {
      // An admin command reaches every member directly; none of them needs to relay it.
      lastApplied.current = {
        paused: command.type === 'pause',
        rate: video.current?.playbackRate || 1,
        atMs: performance.now(),
      };
    }
    if (loadingRef.current && (command.type === 'pause' || command.type === 'play')) {
      // The reporter already applied the admin command to the element. Keep the barrier closed,
      // but remember which state room-go must restore instead of always forcing playback on.
      resumeAfterBarrierRef.current = command.type === 'play';
      video.current?.pause();
    } else if (command.type === 'join-request' && command.peerId && command.requestId) {
      const peer = {
        requestId: command.requestId,
        peerId: command.peerId,
        peerName: command.peerName || t('watch.someone'),
      };
      setJoinRequests((list) =>
        (list.some((r) => r.requestId === peer.requestId) ? list : [...list, peer]));
      if (!command.quiet) toast(t('watch.wantsToJoin', { name: peer.peerName }));
    } else if (command.type === 'control-request' && command.peerId) {
      const peer = { peerId: command.peerId, peerName: command.peerName || t('watch.someone') };
      setControlRequests((list) => (list.some((r) => r.peerId === peer.peerId) ? list : [...list, peer]));
      toast(t('watch.wantsControl', { name: peer.peerName }));
    } else if (command.type === 'join-response') {
      if (command.accepted) reportSuccess(t('watch.joined'));
      else toast(t('watch.declined'));
    } else if (command.type === 'control-response') {
      if (command.accepted) reportSuccess(t('watch.controlGranted'));
      else toast(t('watch.controlDenied'));
    } else if (command.type === 'room-state' && command.members) {
      const roster = command.members;
      const previousSize = membersRef.current.length;
      const ids = new Set(roster.map((m) => m.id));
      roomContent.current = contentId;
      inRoomRef.current = true;
      setInRoom(true);
      setMembers(roster);
      membersRef.current = roster;
      // Clear provider-full only when this lease advertised a transport that genuinely shares the
      // read. This keeps a newer client honest when connected to an older server without shared HLS.
      setChoice('decided');
      setRequiresJoin(false);
      setRefusal(null);
      if (sharesRoomRead) setBlocked(false);
      // Joining resolves an invitation. Control requests belong to viewers still waiting in the room.
      const nowHost = roster.some((member) => member.id === selfId && member.host);
      setJoinRequests((list) => list.filter((r) => nowHost && !ids.has(r.peerId)));
      setControlRequests((list) => list.filter((r) =>
        nowHost && roster.some((member) => member.id === r.peerId && !member.controller),
      ));
      // Catch a genuinely new member up from the established host. Becoming host because the old
      // host left is different: the replacement may still be landing the old host's last seek,
      // and broadcasting its stale local position as a deliberate seek would undo that command.
      if (!nowHost) pendingHostSnap.current = false;
      if (roster.length > previousSize && roster.length >= 2 && nowHost) {
        pendingHostSnap.current = true;
        const v = video.current;
        if (v && authoritative(v)) {
          pendingHostSnap.current = false;
          broadcast(false, true);
        }
      }
    } else if (command.type === 'sync' && command.sync) {
      if (loadingRef.current) resumeAfterBarrierRef.current = !command.sync.paused;
      applySync(command.sync);
      if (loadingRef.current) video.current?.pause();
    } else if (command.type === 'room-audio' && command.audioIndex != null) {
      const generation = sessionCommandGeneration(command);
      if (generation == null || barrierGenerationRef.current === generation) return;
      // Enter the reload barrier: hold here, reload the shared track, report in when ready.
      if (!loadingRef.current) resumeAfterBarrierRef.current = !(video.current?.paused ?? false);
      barrierGenerationRef.current = generation;
      setBarrierGeneration(generation);
      loadingRef.current = true;
      setLoading(true);
      video.current?.pause();
      roomAudioRef.current?.(command.audioIndex);
    } else if (command.type === 'room-go') {
      const generation = sessionCommandGeneration(command);
      if (generation == null || generation !== barrierGenerationRef.current) return;
      barrierGenerationRef.current = null;
      setBarrierGeneration(null);
      loadingRef.current = false;
      setLoading(false);
      const resume = resumeAfterBarrierRef.current;
      resumeAfterBarrierRef.current = false;
      if (resume) video.current?.play().catch(() => {});
    } else if (command.type === 'room-ended') {
      if (roomContent.current) toast(t('watch.ended'));
      resetRoom();
    }
  }, [applySync, authoritative, broadcast, contentId, resetRoom, selfId, sharesRoomRead, video]);

  // New content: clear stale prompts, and drop a room that belonged to the old content.
  useEffect(() => {
    setPeers([]);
    setBlocked(false);
    setRequiresJoin(false);
    setRefusal(null);
    setChecking(true);
    setChoice('decided');
    loadingRef.current = false;
    barrierGenerationRef.current = null;
    resumeAfterBarrierRef.current = false;
    pendingHostSnap.current = false;
    setBarrierGeneration(null);
    setLoading(false);
    if (roomContent.current && roomContent.current !== contentId) {
      void leave().catch(() => {});
    }
  }, [contentId, leave]);

  const watchAlone = useCallback(async () => {
    if (!requiresJoin) {
      setChoice('decided');
      return;
    }
    setTransitioning(true);
    try {
      // This is an enforcement endpoint, not client-side copy: an older or scripted client that
      // skips the prompt is refused by the same policy at the media-grant boundary.
      await api.watchAlone(selfId);
      setRequiresJoin(false);
      setChoice('decided');
    } catch (cause) {
      setChoice('decided');
      setBlocked(true);
      setRefusal(errorMessage(cause));
    } finally {
      setTransitioning(false);
    }
  }, [requiresJoin, selfId]);

  // Ask the server who else is here and whether the provider is full - once per content.
  useEffect(() => {
    if (!active || !contentId || inRoom || checked.current === contentId) return;
    checked.current = contentId;
    let cancelled = false;
    let timedOut = false;
    // Never hold playback on the check for long: fail open if it's slow.
    const failOpen = setTimeout(() => {
      if (!cancelled) {
        timedOut = true;
        setChecking(false);
      }
    }, 4000);
    api.playbackIntent(selfId).then((intent) => {
      if (cancelled || timedOut) return;
      clearTimeout(failOpen);
      // A mandatory join must resolve the account's duplicate specifically. Joining an unrelated
      // viewer would still leave the older own-device lease outside the room and therefore could
      // not satisfy independent-play admission.
      const offeredPeers = intent.requiresJoin
        ? intent.sameContent.filter((peer) => peer.sameAccount)
        : intent.sameContent;
      setPeers(offeredPeers);
      setRequiresJoin(intent.requiresJoin);
      // A solo viewer needs its own connection even on the same content. A room shares live and
      // converted VOD reads; fully capable direct-play VOD deliberately keeps one seat per member,
      // so its media request may still return provider_capacity after the join.
      setBlocked(intent.full);
      setChecking(false);
      // Someone's already here: don't just start streaming (and maybe take the last seat) - hold
      // and ask whether to watch alone or together.
      if (offeredPeers.length > 0) setChoice('pending');
    }).catch(() => {
      if (!cancelled && !timedOut) {
        clearTimeout(failOpen);
        setChecking(false);
      }
    });
    return () => { cancelled = true; clearTimeout(failOpen); };
  }, [active, contentId, inRoom, selfId, recheckNonce]);

  // The host anchors the shared timeline. Room-state marks a roster-growth snap; this loop sends
  // it once the host has settled, then continues gentle ticks that fix a real desync.
  useEffect(() => {
    if (!isHost || members.length < 2) return;
    const v = video.current;
    if (!v) return;
    const timer = setInterval(() => {
      if (pendingHostSnap.current) {
        if (!authoritative(v)) return;
        pendingHostSnap.current = false;
        broadcast(false, true);
        return;
      }
      broadcast(false, false);
    }, ANCHOR_MS);
    return () => clearInterval(timer);
  }, [isHost, members.length, authoritative, broadcast, video]);

  // Track-change barrier: report in once the reloaded track can play, staying paused until the
  // room resumes together. A floor covers a missed event; a longer timeout fails open so one
  // stuck member can't freeze everyone.
  useEffect(() => {
    if (!loading || barrierGeneration == null) return;
    const v = video.current;
    if (!v) return;
    let done = false;
    const report = () => {
      if (done || barrierGenerationRef.current !== barrierGeneration) return;
      done = true;
      api.sessionReady(selfId, barrierGeneration);
    };
    const onReady = () => { v.pause(); report(); };
    v.addEventListener('canplay', onReady);
    const floor = setTimeout(report, 4000);
    const failOpen = setTimeout(() => {
      if (barrierGenerationRef.current !== barrierGeneration) return;
      barrierGenerationRef.current = null;
      setBarrierGeneration(null);
      loadingRef.current = false;
      setLoading(false);
      const resume = resumeAfterBarrierRef.current;
      resumeAfterBarrierRef.current = false;
      if (resume) v.play().catch(() => {});
    }, 12000);
    return () => { v.removeEventListener('canplay', onReady); clearTimeout(floor); clearTimeout(failOpen); };
  }, [barrierGeneration, loading, selfId, video]);

  // Follow the element whatever our rights, so control granted mid-attach starts from the truth.
  useEffect(() => {
    const v = video.current;
    if (!v) return;
    attaching.current = v.readyState < 3;
    const onEmptied = () => { attaching.current = true; knownSeek.current = null; };
    // A newer seek may already have replaced the one this event reports.
    const onSeeked = () => { if (!v.seeking) knownSeek.current = null; };
    const onCanPlay = () => { attaching.current = false; onSeeked(); };
    v.addEventListener('emptied', onEmptied);
    v.addEventListener('canplay', onCanPlay);
    v.addEventListener('seeked', onSeeked);
    return () => {
      v.removeEventListener('emptied', onEmptied);
      v.removeEventListener('canplay', onCanPlay);
      v.removeEventListener('seeked', onSeeked);
    };
  }, [video]);

  // Anyone with control drives: their play/pause/seek/rate reaches the rest of the room at once.
  // A seek is flagged so receivers apply it exactly instead of treating it as drift. It is
  // announced when it starts, not when it lands: members still reading the old position would
  // pull the room's one shared remux back there and starve the seek of its segments.
  useEffect(() => {
    if (!canControl) return;
    const v = video.current;
    if (!v) return;
    const onSeeking = () => {
      if (liveRef.current || attaching.current) return;
      const known = knownSeek.current;
      if (known != null && Math.abs(v.currentTime * 1000 - known) <= SEEK_SNAP_SEC * 1000) return;
      announcement.request(() => broadcast(true, true));
    };
    const onEvt = () => broadcast(true, false);
    v.addEventListener('seeking', onSeeking);
    ['play', 'pause', 'ratechange'].forEach((e) => v.addEventListener(e, onEvt));
    return () => {
      announcement.cancel();
      v.removeEventListener('seeking', onSeeking);
      ['play', 'pause', 'ratechange'].forEach((e) => v.removeEventListener(e, onEvt));
    };
  }, [announcement, canControl, broadcast, video]);

  return {
    selfId,
    available: inRoom || peers.length > 0 || joinRequests.length > 0,
    hasPending: joinRequests.length > 0 || controlRequests.length > 0,
    inRoom, members, isHost, canControl, peers, joinRequests, controlRequests, checking, blocked,
    choosing: choice === 'pending', requiresJoin, refusal, loading, transitioning, watchAlone,
    ask, answerJoin, requestControl, answerControl, setControl, kick, leave, onCommand,
  };
}

function RoomAvatar({ name, host, self }: { name: string; host?: boolean; self?: boolean }) {
  const initial = name.trim().codePointAt(0);
  return (
    <span aria-hidden="true" className={`watch-avatar${host ? ' watch-host' : ''}`}>
      {self || initial == null ? <Icon name="person" /> : String.fromCodePoint(initial).toUpperCase()}
    </span>
  );
}

function RoomRequest({ name, join, onAnswer }: {
  name: string;
  join?: boolean;
  onAnswer: (accepted: boolean) => Promise<void>;
}) {
  const label = name || t('watch.someone');
  return (
    <div className="watch-request" role="group" aria-label={label}>
      <div className="mb-3.5 flex items-center gap-3">
        <RoomAvatar name={name} />
        <div className="min-w-0">
          <div className="truncate font-semibold">{label}</div>
          <div className="type-body-medium text-on-surface-variant">
            {join ? t('watch.joinRequest') : t('watch.controlRequest')}
          </div>
        </div>
      </div>
      <div className="grid grid-cols-2 gap-2.5">
        <button className="btn tonal" onClick={() => void onAnswer(false)}>{t('watch.decline')}</button>
        <button className="btn" onClick={() => void onAnswer(true)}>{join ? t('watch.accept') : t('watch.allow')}</button>
      </div>
    </div>
  );
}

/** Keep host actions in the sheet's own scroll area, including in short landscape windows. */
function RoomRoster({ wt }: { wt: WatchTogether }) {
  const [expandedId, setExpandedId] = useState<string | null>(null);
  return (
    <>
      <div className="watch-count"><Icon name="users" />{t('watch.participants', { count: wt.members.length })}</div>
      {wt.members.map((member) => {
        const { id, name, host, controller } = member;
        const self = id === wt.selfId;
        const manage = wt.isHost && !self && !host;
        const expanded = manage && expandedId === id;
        const role = host ? t('watch.roleHost') : controller ? t('watch.roleController') : t('watch.roleViewer');
        return (
          <div key={id} className="watch-member">
            <div className="watch-row">
              <RoomAvatar name={name} host={host} self={self} />
              <span className="min-w-0 flex-1 truncate font-medium">{self ? t('watch.you') : name}</span>
              {manage ? (
                <button className="watch-role" aria-label={`${name}, ${role}`} aria-expanded={expanded}
                        onClick={() => setExpandedId(expanded ? null : id)}>
                  {role}<Icon name={expanded ? 'expandLess' : 'expandMore'} />
                </button>
              ) : (
                <span className={`watch-role ${host ? 'watch-host' : 'text-on-surface-variant'}`}>{role}</span>
              )}
            </div>
            {expanded && (
              <div className="watch-actions">
                <button className="btn tonal" onClick={() => { setExpandedId(null); void wt.setControl(id, !controller); }}>
                  {controller ? t('watch.revoke') : t('watch.grant')}
                </button>
                <button className="btn danger-text" onClick={() => { setExpandedId(null); void wt.kick(id); }}>
                  {t('watch.kick')}
                </button>
              </div>
            )}
          </div>
        );
      })}
    </>
  );
}

export function WatchTogetherSheet({ wt, onDismiss, container }: {
  wt: WatchTogether;
  onDismiss: () => void;
  container?: Element | null;
}) {
  return (
    <Sheet onDismiss={onDismiss} container={container}
           header={<h3 className="sheet-title watch-title">{t('watch.title')}</h3>}>
      {wt.joinRequests.map((r) => (
        <RoomRequest key={r.requestId} name={r.peerName} join onAnswer={(accept) => wt.answerJoin(r.requestId, accept)} />
      ))}
      {wt.controlRequests.map((r) => (
        <RoomRequest key={r.peerId} name={r.peerName} onAnswer={(accept) => wt.answerControl(r.peerId, accept)} />
      ))}
      {!wt.inRoom && wt.peers.length > 0 && (
        <>
          <p className="pb-3 type-body-medium text-on-surface-variant">
            {t(wt.requiresJoin ? 'watch.chooseRequiredPrompt' : wt.choosing ? 'watch.choosePrompt' : 'watch.offerBody')}
          </p>
          {wt.peers.map((peer) => {
            const name = peer.sameAccount ? t('watch.yourOtherDevice') : peer.name;
            return (
              <div className="watch-row" key={peer.id}>
                <RoomAvatar name={name} self={peer.sameAccount} />
                <span className="min-w-0 flex-1 truncate">{name}</span>
                <button className="btn w-auto shrink-0" disabled={wt.transitioning}
                        onClick={() => { wt.ask(peer.id); if (!wt.choosing) onDismiss(); }}>
                  {t('watch.joinPeer')}
                </button>
              </div>
            );
          })}
        </>
      )}
      {wt.choosing && (
        <button className="btn tonal mt-3" disabled={wt.transitioning} onClick={() => void wt.watchAlone()}>
          {t(wt.requiresJoin ? 'watch.dontJoin' : 'watch.watchAlone')}
        </button>
      )}
      {wt.inRoom && (
        <>
          <RoomRoster wt={wt} />
          <div className="watch-footer">
            {!wt.canControl && (
              <button className="btn tonal" onClick={() => { void wt.requestControl(); onDismiss(); }}>{t('watch.requestControl')}</button>
            )}
            <button className="btn text" disabled={wt.transitioning}
                    onClick={() => { void wt.leave().then(onDismiss).catch(() => {}); }}>
              <Icon name="logout" />{t('watch.leave')}
            </button>
          </div>
        </>
      )}
    </Sheet>
  );
}
