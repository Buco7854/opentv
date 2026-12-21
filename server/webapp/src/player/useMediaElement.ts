// Reflects the <video> element into React: playback state, the tracks the browser exposes
// itself, and the active subtitle cue. Everything here reads the element, never the engine.

import type Hls from 'hls.js';
import type mpegts from 'mpegts.js';
import { MutableRefObject, RefObject, useEffect, useRef } from 'react';
import { createCueReader } from './cueReader';
import { matchingTrack, type TrackChoices } from './playbackChoices';
import { t } from '../i18n';
import { prefs } from '../preferences';
import { PlaybackStatusActions } from './playbackStatus';
import { RemuxSession } from './useRemuxSession';

const VTT_TAG = /<\/?(?:[biu]|c|v|lang|ruby|rt)(?:\.[^\s.<>]+)*(?:[ \t]+[^<>\r\n]*)?>|<\d{2,}:(?:\d{2}:)?\d{2}\.\d{3}>/gi;
const VTT_ENTITIES: Record<string, string> = {
  '&amp;': '&', '&lt;': '<', '&gt;': '>', '&nbsp;': '\u00a0', '&lrm;': '\u200e', '&rlm;': '\u200f',
};

function subtitleText(text: string): string {
  return text.replace(VTT_TAG, '')
    .replace(/&(?:amp|lt|gt|nbsp|lrm|rlm);/g, (entity) => VTT_ENTITIES[entity] ?? entity)
    // Some tracks escape emphasis tags or omit their opening angle bracket.
    .replace(/<\/?[biu]>|^[ \t]*(?:\/?[biu]>)+|(?:\/[biu]>)+[ \t]*$/gim, '');
}

/** Tracks the browser owns (native HLS, mp4/webm), so the pickers can drive them directly. */
export interface NativeTracks {
  text: TextTrack[];
  audio: { enabled: boolean }[];
}

export function useMediaElement(opts: {
  videoRef: RefObject<HTMLVideoElement | null>;
  hlsRef: MutableRefObject<Hls | null>;
  mpegtsRef: MutableRefObject<mpegts.Player | null>;
  remuxRef: MutableRefObject<RemuxSession | null>;
  /** Cue scanning restarts when the mounted source changes. */
  activeUrl: string;
  chosenTracks?: MutableRefObject<TrackChoices>;
  actions: PlaybackStatusActions;
  onEnded: () => void;
  /** The remux is playing: clear any "preparing" state. */
  onPlaying: () => void;
  /** The remux stream died and must be re-requested. */
  onRemuxDied: () => void;
  /** Native <video> failed with no engine attached; probe the URL for a real reason. */
  onNativeError: () => void;
}): MutableRefObject<NativeTracks> {
  const {
    videoRef, hlsRef, mpegtsRef, remuxRef, activeUrl, chosenTracks, actions,
    onEnded, onPlaying, onRemuxDied, onNativeError,
  } = opts;
  const {
    setPaused, setBuffering, setBufferedEnd, setTime, setTracks, setCueText,
  } = actions;

  const nativeTracks = useRef<NativeTracks>({ text: [], audio: [] });

  useEffect(() => {
    const video = videoRef.current!;
    video.volume = prefs.volume;
    video.muted = prefs.muted;
    // Reflect the element's real state now, so a reload (or autoplay being blocked) can't
    // leave the play/pause button showing the wrong icon until the next event.
    setPaused(video.paused);
    const onTime = () => setTime({ position: video.currentTime, duration: video.duration });
    const onPlay = () => setPaused(false);
    const onPause = () => setPaused(true);
    const onWaiting = () => setBuffering(true);
    const onReady = () => {
      setBuffering(false);
      setPaused(video.paused);
      if (remuxRef.current) onPlaying();
    };
    const onVolume = () => {
      prefs.volume = video.volume;
      prefs.muted = video.muted;
    };
    const onProgress = () => {
      const ranges = video.buffered;
      let end = 0;
      for (let i = 0; i < ranges.length; i++) {
        if (ranges.start(i) <= video.currentTime + 0.5 && ranges.end(i) > end) end = ranges.end(i);
      }
      setBufferedEnd(end);
    };
    const onError = () => {
      if (hlsRef.current || mpegtsRef.current) return;
      if (remuxRef.current) { onRemuxDied(); return; }
      onNativeError();
    };
    // iPhone's native fullscreen presents only the video, outside our cue overlay.
    let nativeFullscreen = false;
    const setNativeFullscreen = (enabled: boolean) => {
      nativeFullscreen = enabled;
      if (hlsRef.current) hlsRef.current.subtitleDisplay = enabled;
      for (const track of Array.from(video.textTracks)) {
        if (track.kind !== 'captions' && track.kind !== 'subtitles') continue;
        if (track.mode !== 'disabled') track.mode = enabled ? 'showing' : 'hidden';
      }
    };
    // Browser-exposed tracks (native HLS, mp4/webm); hls.js reports its own instead.
    const readNativeTracks = () => {
      if (hlsRef.current || nativeFullscreen) return;
      const text = Array.from(video.textTracks ?? []).filter(
        (track) => track.kind === 'subtitles' || track.kind === 'captions',
      );
      type NativeAudioTrack = { enabled: boolean; label?: string; language?: string };
      const audioList = (video as HTMLVideoElement & { audioTracks?: ArrayLike<NativeAudioTrack> }).audioTracks;
      const audio = audioList ? Array.from(audioList) : [];
      nativeTracks.current = { text, audio };
      const audioNames = audio.map((track, i) => track.label || track.language || t('player.audioN', { n: i + 1 }));
      const subtitleNames = text.map((track, i) => track.label || track.language || t('player.subtitlesN', { n: i + 1 }));
      const chosen = chosenTracks?.current;
      const selectedSubtitle = matchingTrack(chosen?.subs ?? null, chosen?.subtitleLabel, subtitleNames);
      if (selectedSubtitle != null) {
        text.forEach((track, i) => {
          const mode = i === selectedSubtitle ? 'hidden' : 'disabled';
          if (track.mode !== mode) track.mode = mode;
        });
      } else {
        // A late browser default can start in showing mode and paint a second
        // copy over our styled overlay. Native fullscreen owns rendering there.
        for (const track of text) if (track.mode === 'showing') track.mode = 'hidden';
      }
      // Safari owns the text tracks even for a remux. Keep the server's menus
      // and audio selection since the playlist contains only the chosen audio.
      if (remuxRef.current) return;
      const selectedAudio = matchingTrack(chosen?.audio ?? null, chosen?.audioLabel, audioNames);
      if (selectedAudio != null && selectedAudio >= 0) {
        audio.forEach((track, i) => { if (track.enabled !== (i === selectedAudio)) track.enabled = i === selectedAudio; });
      }
      setTracks({
        audio: {
          names: audioNames,
          current: audio.findIndex((track) => track.enabled),
        },
        subs: {
          names: subtitleNames,
          // Tracks are deliberately hidden so cues reach our styled overlay without the
          // browser painting a second copy. Hidden therefore means selected, not off.
          current: text.findIndex((track) => track.mode !== 'disabled'),
        },
      });
    };
    const listeners: [string, EventListener][] = [
      ['timeupdate', onTime],
      ['play', onPlay],
      ['pause', onPause],
      ['waiting', onWaiting],
      ['seeking', onWaiting],
      ['playing', onReady],
      ['canplay', onReady],
      ['seeked', onReady],
      ['volumechange', onVolume],
      ['progress', onProgress],
      ['ended', onEnded],
      ['error', onError],
      ['loadedmetadata', readNativeTracks],
      ['webkitbeginfullscreen', () => setNativeFullscreen(true)],
      ['webkitendfullscreen', () => setNativeFullscreen(false)],
    ];
    listeners.forEach(([event, listener]) => video.addEventListener(event, listener));
    video.textTracks?.addEventListener?.('addtrack', readNativeTracks);
    video.textTracks?.addEventListener?.('removetrack', readNativeTracks);
    video.textTracks?.addEventListener?.('change', readNativeTracks);
    // Safari fills audioTracks after loadedmetadata; listen for the adds.
    type TrackList = {
      addEventListener?: (type: string, listener: () => void) => void;
      removeEventListener?: (type: string, listener: () => void) => void;
    };
    const audioTrackList = (video as HTMLVideoElement & { audioTracks?: TrackList }).audioTracks;
    audioTrackList?.addEventListener?.('addtrack', readNativeTracks);
    audioTrackList?.addEventListener?.('change', readNativeTracks);
    return () => {
      listeners.forEach(([event, listener]) => video.removeEventListener(event, listener));
      video.textTracks?.removeEventListener?.('addtrack', readNativeTracks);
      video.textTracks?.removeEventListener?.('removetrack', readNativeTracks);
      video.textTracks?.removeEventListener?.('change', readNativeTracks);
      audioTrackList?.removeEventListener?.('addtrack', readNativeTracks);
      audioTrackList?.removeEventListener?.('change', readNativeTracks);
    };
  }, [
    videoRef, hlsRef, mpegtsRef, remuxRef, chosenTracks, onEnded, onPlaying, onRemuxDied, onNativeError,
    setPaused, setBuffering, setBufferedEnd, setTime, setTracks,
  ]);

  // Draw subtitles ourselves (track kept 'hidden': browser paints nothing) so size/style
  // follow the user's preference. Pick the active cue by scanning the track for one that
  // spans currentTime, rather than reading `activeCues`: on a track switch the browser
  // doesn't reliably re-activate the cue already spanning the playhead (its "time marches
  // on" step only re-evaluates as playback crosses a *new* cue boundary, and cues that
  // load a moment late never activate at all), which left the new track blank until a seek.
  // Scanning by time shows the right cue as soon as it's present, at the playhead.
  useEffect(() => {
    const video = videoRef.current!;
    let last: string | undefined;
    const readCues = createCueReader();
    const show = (text: string) => {
      if (text === last) return;
      last = text;
      setCueText(subtitleText(text));
    };
    const clear = () => show('');
    const tick = () => {
      // Repeated back-and-forth seeks invalidate the cue cursor. Avoid scanning
      // an entire movie's cues for intermediate positions during a drag.
      if (video.seeking || chosenTracks?.current.subs === -1) return clear();
      const list = video.textTracks;
      const now = video.currentTime;
      let text = '';
      for (let i = 0; i < list.length; i++) {
        const track = list[i];
        if (!track || track.mode === 'disabled' || (track.kind !== 'captions' && track.kind !== 'subtitles')) continue;
        const cues = track.cues;
        if (!cues || !cues.length) continue;
        text = readCues(cues, now);
        if (text) break;
      }
      show(text);
    };
    // A paused track can acquire late cues without firing a timeupdate or cuechange.
    // Keep checking, without walking a whole movie's cues at display refresh rate.
    tick();
    const timer = window.setInterval(tick, 50);
    const tracks = video.textTracks;
    const trackEvents = ['addtrack', 'removetrack', 'change'];
    trackEvents.forEach((event) => tracks?.addEventListener?.(event, tick));
    video.addEventListener('loadedmetadata', tick);
    video.addEventListener('seeking', clear);
    video.addEventListener('seeked', tick);
    return () => {
      window.clearInterval(timer);
      trackEvents.forEach((event) => tracks?.removeEventListener?.(event, tick));
      video.removeEventListener('loadedmetadata', tick);
      video.removeEventListener('seeking', clear);
      video.removeEventListener('seeked', tick);
    };
  }, [activeUrl, videoRef, setCueText, chosenTracks]);

  return nativeTracks;
}
