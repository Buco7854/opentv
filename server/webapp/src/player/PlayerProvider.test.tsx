import { StrictMode } from 'react';
import type Hls from 'hls.js';
import { act, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { api, PlaybackLease, SessionCommand } from '../api';
import { ApiError } from '../api/http';
import { PlayerSurface, PlayRequest } from './PlayerProvider';
import * as engine from './usePlaybackEngine';
import { savePlaybackChoices } from './playbackChoices';
import { storage } from '../preferences';

class SilentSocket {
  static OPEN = 1;
  readyState = 0;
  onmessage: ((event: MessageEvent) => void) | null = null;
  onclose: ((event: CloseEvent) => void) | null = null;
  onerror: (() => void) | null = null;
  send() {}
  close() {}
}

const leaseNumbered = (n: number): PlaybackLease => ({
  id: `lease-${n}`,
  contentId: 'content-1',
  playlistId: 1,
  mediaGrant: `grant-${n}`,
  mediaGrantExpiresAtMs: Date.now() + 600_000,
  streamUrl: `/api/v1/stream?u=t.token&sid=lease-${n}&g=grant-${n}`,
  sharedHlsUrl: null,
  relayUrl: null,
  transcodeUrl: null,
  remuxStartUrl: `/api/v1/remux/start?u=t.token&sid=lease-${n}&g=grant-${n}`,
  downloadFileUrl: null,
});

const request: PlayRequest = { contentId: 'content-1', title: 'Channel One', live: true };

const endedLeases = () => vi.mocked(api.playbackEnd).mock.calls.map(([id]) => id);

const providerCheckNeverAnswers = new Promise<never>(() => {});

// The lease resolves asynchronously. The DOM node can exist before the effects
// restoring playback settings and subscribing to loadedmetadata have run.
const restoredVideo = (container: HTMLElement, speed: number) => waitFor(() => {
  const video = container.querySelector('video');
  expect(video?.defaultPlaybackRate).toBe(speed);
  return video!;
});

describe('playback lease ownership', () => {
  beforeEach(() => {
    vi.stubGlobal('WebSocket', SilentSocket);
    let issued = 0;
    vi.spyOn(api, 'createPlayback').mockImplementation(async () => leaseNumbered(++issued));
    vi.spyOn(api, 'playbackEnd').mockResolvedValue(undefined);
    vi.spyOn(api, 'playbackHeartbeat').mockResolvedValue({ commands: [] });
    vi.spyOn(api, 'remuxAvailable').mockResolvedValue({ available: false });
    vi.spyOn(api, 'resumeAll').mockResolvedValue([]);
    vi.spyOn(api, 'playbackIntent').mockReturnValue(providerCheckNeverAnswers);
  });

  afterEach(() => {
    storage.remove('playbackChoices');
    vi.useRealTimers();
    vi.unstubAllGlobals();
    vi.restoreAllMocks();
  });

  it('releases only solo playback on page exit and leaves a cached page resumable', async () => {
    const view = render(<PlayerSurface request={request} onClose={vi.fn()} onPlayCatchup={vi.fn()} />);
    await waitFor(() => expect(view.container.querySelector('video')).toBeTruthy());
    window.dispatchEvent(new PageTransitionEvent('pagehide', { persisted: true }));
    expect(api.playbackEnd).not.toHaveBeenCalled();
    window.dispatchEvent(new PageTransitionEvent('pagehide'));
    expect(api.playbackEnd).toHaveBeenCalledExactlyOnceWith('lease-1', 'solo');
    view.unmount();
    expect(api.playbackEnd).toHaveBeenCalledTimes(1);
  });

  it('uses fit on portrait entry and keeps the landscape preference after a manual override', async () => {
    storage.write('resizeMode', 'stretch');
    const orientation = Object.assign(new EventTarget(), { matches: true });
    const match = window.matchMedia;
    vi.spyOn(window, 'matchMedia').mockImplementation(query =>
      query === '(orientation: portrait)' ? orientation as MediaQueryList : match(query));
    try {
      const { container } = render(<PlayerSurface request={request} onClose={vi.fn()} onPlayCatchup={vi.fn()} />);
      const scaling = await screen.findByRole('button', { name: 'Video scaling' });
      const video = container.querySelector('video')!;
      expect(video.className).toBe('');
      fireEvent.click(scaling);
      fireEvent.click(screen.getByText('Zoom'));
      expect(video.className).toBe('zoom');
      expect(storage.read('resizeMode')).toBe('stretch');
      const rotate = (portrait: boolean) => act(() => {
        orientation.matches = portrait;
        orientation.dispatchEvent(new Event('change'));
      });
      rotate(false);
      expect(video.className).toBe('stretch');
      rotate(true);
      expect(video.className).toBe('');
    } finally {
      storage.remove('resizeMode');
    }
  });

  it('allows immediate exit while a lease is pending and releases it on late arrival', async () => {
    let resolve!: (value: PlaybackLease) => void;
    const issued = new Promise<PlaybackLease>(done => { resolve = done; });
    vi.mocked(api.createPlayback).mockReturnValueOnce(issued);
    const close = vi.fn();
    const view = render(<PlayerSurface request={request} onClose={close} onPlayCatchup={vi.fn()} />);
    fireEvent.click(screen.getByRole('button', { name: 'Back' }));
    expect(close).toHaveBeenCalledOnce();
    view.unmount();
    resolve(leaseNumbered(42));
    await waitFor(() => expect(endedLeases()).toEqual(['lease-42']));
  });

  it('ignores a deferred HLS subtitle switch after the viewer has picked Off', async () => {
    const hls = { subtitleTrack: -1 } as Hls;
    const playback = vi.spyOn(engine, 'usePlaybackEngine').mockReturnValue({
      hlsRef: { current: hls }, mpegtsRef: { current: null },
    });
    const view = render(<PlayerSurface request={request} onClose={vi.fn()} onPlayCatchup={vi.fn()} />);
    const subtitles = await screen.findByRole('button', { name: 'Subtitles' });
    act(() => playback.mock.lastCall![0].actions.setTracks({
      subs: { names: ['French', 'English'], current: -1 },
      audio: { names: [], current: -1 },
    }));
    const pending: FrameRequestCallback[] = [];
    vi.spyOn(window, 'requestAnimationFrame').mockImplementation((next) => pending.push(next));
    const select = (name: string) => {
      fireEvent.click(subtitles);
      fireEvent.click(screen.getByRole('button', { name }));
    };
    select('French');
    select('English');
    select('Off');
    expect(pending.length).toBeGreaterThan(0);
    act(() => pending.forEach((next) => next(0)));
    expect(hls.subtitleTrack).toBe(-1);
    view.unmount();
  });

  it('applies saved and adjusted subtitle sizes after gaps between cues', async () => {
    storage.write('subScale', '1.3');
    try {
      const { container } = render(<PlayerSurface request={request} onClose={vi.fn()} onPlayCatchup={vi.fn()} />);
      await screen.findByRole('button', { name: 'Subtitles' });
      const video = container.querySelector('video')!;
      Object.defineProperty(video, 'textTracks', { value: [{
        kind: 'subtitles', mode: 'hidden', cues: [
          { startTime: 1, endTime: 2, text: 'First' },
          { startTime: 3, endTime: 4, text: 'Second' },
        ],
      }] });
      const seek = (seconds: number) => {
        video.currentTime = seconds;
        fireEvent.seeked(video);
      };
      const scale = () => container.querySelector<HTMLElement>('.player-subs .cue')?.style.getPropertyValue('--cue-scale');

      seek(1);
      expect(await screen.findByText('First')).toBeTruthy();
      expect(scale()).toBe('1.3');
      fireEvent.click(screen.getByRole('button', { name: 'Subtitles' }));
      fireEvent.click(screen.getByRole('button', { name: 'Subtitle style' }));
      fireEvent.change(container.querySelector('.sub-slider')!, { target: { value: '170' } });
      expect(scale()).toBe('1.7');
      seek(2);
      expect(container.querySelector('.player-subs')).toBeNull();
      seek(3);
      expect(await screen.findByText('Second')).toBeTruthy();
      expect(scale()).toBe('1.7');
    } finally {
      for (const key of ['subScale', 'subStyle', 'subBold']) storage.remove(key);
    }
  });

  it('opens the native iPhone player when element fullscreen is unavailable', async () => {
    const { container } = render(<PlayerSurface request={request} onClose={vi.fn()} onPlayCatchup={vi.fn()} />);
    const button = await screen.findByRole('button', { name: 'Fullscreen' });
    const enter = vi.fn();
    Object.assign(container.querySelector('video')!, { webkitEnterFullscreen: enter });
    fireEvent.click(button);
    expect(enter).toHaveBeenCalledOnce();
  });

  it('ends the lease once per playback, not on a StrictMode remount', async () => {
    const view = render(
      <StrictMode>
        <PlayerSurface request={request} onClose={vi.fn()} onPlayCatchup={vi.fn()} />
      </StrictMode>,
    );

    await waitFor(() => expect(api.createPlayback).toHaveBeenCalledTimes(2));
    await waitFor(() => expect(api.playbackHeartbeat).toHaveBeenCalled());
    expect(api.createPlayback).toHaveBeenLastCalledWith(expect.objectContaining({
      clientInstanceId: expect.stringMatching(/^[A-Za-z0-9_-]{16,64}$/),
      capabilities: {
        videoCodecs: ['h264'],
        audioCodecs: ['aac', 'mp3', 'opus', 'flac', 'vorbis'],
      },
    }));
    expect(endedLeases()).toEqual(['lease-1']);

    view.unmount();

    expect(endedLeases()).toEqual(['lease-1', 'lease-2']);
  });

  it('releases the current lease before opening the adjacent episode', async () => {
    let finishEnding!: () => void;
    vi.mocked(api.playbackEnd).mockReturnValue(new Promise((resolve) => {
      finishEnding = () => resolve(undefined);
    }));
    const playEpisode = vi.fn();
    const view = render(<PlayerSurface
      request={{ ...request, kind: 'series', live: false }}
      onClose={vi.fn()} onPlayCatchup={vi.fn()} onPlayEpisode={playEpisode}
      episodeNeighbors={{ previous: null, next: { contentId: 'season-2', title: 'Season 2 premiere' } }}
    />);

    const next = await screen.findByRole('button', { name: 'Next episode' });
    expect(screen.queryByRole('button', { name: 'Previous episode' })).toBeNull();
    fireEvent.click(next);
    fireEvent.click(next);
    expect(endedLeases()).toEqual(['lease-1']);
    expect(playEpisode).not.toHaveBeenCalled();

    await act(async () => finishEnding());
    expect(playEpisode).toHaveBeenCalledExactlyOnceWith('season-2');
    view.unmount();
    expect(endedLeases()).toEqual(['lease-1']);
  });

  it('restores audio, subtitle off and speed in a newly opened VOD player', async () => {
    savePlaybackChoices(request.contentId, { audio: 1, subs: -1, speed: 1.5 });
    const view = render(<PlayerSurface
      request={{ ...request, live: false }} onClose={vi.fn()} onPlayCatchup={vi.fn()}
    />);
    const video = await restoredVideo(view.container, 1.5);
    const audio = [{ enabled: true }, { enabled: false }];
    const subtitle = { kind: 'subtitles', mode: 'hidden' };
    Object.defineProperty(video, 'audioTracks', { value: audio });
    Object.defineProperty(video, 'textTracks', { value: [subtitle] });

    act(() => video.dispatchEvent(new Event('loadedmetadata')));

    expect(audio.map(({ enabled }) => enabled)).toEqual([false, true]);
    expect(subtitle.mode).toBe('disabled');
    expect(video.playbackRate).toBe(1.5);
    view.unmount();
  });

  it('inherits track names and speed while opening the next episode in a series', async () => {
    const seriesKey = 'series:example';
    savePlaybackChoices('episode-one', {
      audio: 1, audioLabel: 'French', subs: 0, subtitleLabel: 'English', speed: 1.5,
    }, seriesKey);

    const view = render(<PlayerSurface
      request={{ ...request, contentId: 'episode-two', live: false, kind: 'series', seriesPreferenceKey: seriesKey }}
      onClose={vi.fn()} onPlayCatchup={vi.fn()}
    />);
    const video = await restoredVideo(view.container, 1.5);
    const audio = [{ label: 'French', enabled: false }, { label: 'English', enabled: true }];
    const subtitles = [
      { kind: 'subtitles', label: 'French', mode: 'hidden' },
      { kind: 'subtitles', label: 'English', mode: 'disabled' },
    ];
    Object.defineProperty(video, 'audioTracks', { value: audio });
    Object.defineProperty(video, 'textTracks', { value: subtitles });

    act(() => video.dispatchEvent(new Event('loadedmetadata')));

    expect(audio.map(({ enabled }) => enabled)).toEqual([true, false]);
    expect(subtitles.map(({ mode }) => mode)).toEqual(['disabled', 'hidden']);
    expect(video.playbackRate).toBe(1.5);
    view.unmount();
  });

  it('keeps the remux closed until the viewer chooses how to watch', async () => {
    vi.mocked(api.remuxAvailable).mockResolvedValue({ available: true });
    vi.mocked(api.playbackIntent).mockResolvedValue({
      sameContent: [{ id: 'peer', name: 'TV', sameAccount: true }],
      full: false, limit: 2, requiresJoin: true,
    });
    const prepare = vi.spyOn(api, 'remuxStart').mockReturnValue(providerCheckNeverAnswers);
    const view = render(<PlayerSurface
      request={{ ...request, live: false }} onClose={vi.fn()} onPlayCatchup={vi.fn()}
    />);
    await screen.findByRole('button', { name: 'Join' });
    expect(prepare).not.toHaveBeenCalled();
    expect(api.resumeAll).not.toHaveBeenCalled();
    view.unmount();
  });

  async function mountDirectVod() {
    const streamUrl = '/api/v1/stream?u=d.token&sid=lease-1&g=grant-1';
    vi.mocked(api.createPlayback).mockResolvedValue({ ...leaseNumbered(1), streamUrl });
    vi.mocked(api.playbackIntent).mockResolvedValue({ sameContent: [], full: false, limit: 1, requiresJoin: false });
    vi.spyOn(api, 'saveResume').mockResolvedValue(null);
    const { container } = render(<PlayerSurface
      request={{ ...request, live: false }} onClose={vi.fn()} onPlayCatchup={vi.fn()}
    />);
    await waitFor(() => expect(container.querySelector('video')?.getAttribute('src')).toBe(streamUrl));
    const video = container.querySelector('video')!;
    Object.defineProperty(video, 'duration', { value: 100 });
    return { video, range: screen.getByRole<HTMLInputElement>('slider') };
  }

  it('attaches direct playback while the probe’s history read is pending, then resumes once', async () => {
    vi.mocked(api.remuxAvailable).mockResolvedValue({ available: true });
    vi.spyOn(api, 'remuxStart').mockRejectedValue(new ApiError('No extra tracks', 404, 'no_extra_tracks'));
    let finish!: (value: Awaited<ReturnType<typeof api.resumeAll>>) => void;
    vi.mocked(api.resumeAll).mockReturnValue(new Promise(resolve => { finish = resolve; }));
    const { video } = await mountDirectVod();
    await act(async () => finish([{
      contentId: request.contentId, positionMs: 45678, durationMs: 3600000, updatedMs: 1, watched: false,
    }]));
    fireEvent.loadedMetadata(video);
    expect(api.resumeAll).toHaveBeenCalledOnce();
    expect(video.currentTime).toBeCloseTo(45.678);
  });

  it('bounds rapid jumps and releases an unreachable target while time keeps updating', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true });
    const { video, range } = await mountDirectVod();
    video.currentTime = 95;
    fireEvent.timeUpdate(video);
    for (let i = 0; i < 10; i++) fireEvent.keyDown(document, { key: 'ArrowRight' });
    expect(video.currentTime).toBe(100);
    fireEvent.keyDown(document, { key: 'ArrowLeft' });
    expect(video.currentTime).toBe(90);
    for (let i = 0; i < 9; i++) {
      video.currentTime = 60 + i;
      fireEvent.timeUpdate(video);
      await act(() => vi.advanceTimersByTimeAsync(1000));
    }
    expect(range.value).toBe('680');
  });

  it('counts a jump from where the room moved, and holds seeks while the room reloads', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true });
    vi.spyOn(api, 'sessionReady').mockResolvedValue(undefined);
    vi.spyOn(api, 'remuxStart').mockRejectedValue(new ApiError('No extra tracks', 404, 'no_extra_tracks'));
    const { video, range } = await mountDirectVod();
    fireEvent.timeUpdate(video);
    let sequence = 0;
    const receive = async (...commands: Partial<SessionCommand>[]) => {
      vi.mocked(api.playbackHeartbeat).mockResolvedValueOnce({
        commands: commands.map((command) => ({
          type: 'sync', sequence: ++sequence, text: null, peerId: null, peerName: null, requestId: null,
          accepted: null, quiet: false, sync: null, members: null, audioIndex: null, generation: null, ...command,
        })),
      });
      await act(() => vi.advanceTimersByTimeAsync(3000));
    };
    const forward = () => fireEvent.keyDown(document, { key: 'ArrowRight' });

    forward();
    expect(video.currentTime).toBe(10);
    await receive(
      { type: 'room-state', members: [
        { id: 'host', name: 'Host', host: true, controller: true },
        { id: 'lease-1', name: 'Me', host: false, controller: true },
      ] },
      { sync: { positionMs: 60_000, paused: true, rate: 1, seek: true } },
    );
    expect(range.value).toBe('600');
    forward();
    expect(video.currentTime).toBe(70);

    await receive({ type: 'room-audio', audioIndex: 0, generation: 1 });
    forward();
    expect(video.currentTime).toBe(70);
    await receive({ type: 'room-go', generation: 1 });
    forward();
    expect(video.currentTime).toBe(80);
  });

  it('discards interrupted scrubs and keeps only the last drag position', async () => {
    const { video, range } = await mountDirectVod();
    video.currentTime = 42;
    fireEvent.timeUpdate(video);
    fireEvent.change(range, { target: { value: '800' } });
    fireEvent.pointerCancel(range);
    expect(range.value).toBe('420');
    fireEvent.change(range, { target: { value: '600' } });
    fireEvent.change(range, { target: { value: '300' } });
    expect(video.currentTime).toBe(42);
    fireEvent.pointerUp(range);
    expect(video.currentTime).toBe(30);
    video.currentTime = 35;
    fireEvent.keyUp(range, { key: 'Tab' });
    expect(video.currentTime).toBe(35);
  });

  it('announces lease acquisition instead of exposing a silent empty player', () => {
    vi.mocked(api.createPlayback).mockReturnValue(new Promise(() => {}));

    render(<PlayerSurface request={request} onClose={vi.fn()} onPlayCatchup={vi.fn()} />);

    expect(screen.getByRole('status', { name: 'Working…' })).toBeTruthy();
  });

  it('retries a grant rotation the transport refused instead of ending playback', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true });
    vi.mocked(api.createPlayback).mockImplementation(async () => ({
      ...leaseNumbered(1), mediaGrantExpiresAtMs: Date.now() + 70_000,
    }));
    const rotate = vi.spyOn(api, 'refreshMediaGrant')
      .mockRejectedValueOnce(new ApiError('Network error', 0, 'network'))
      .mockResolvedValue({ token: 'grant-next', expiresAtMs: Date.now() + 600_000 });
    const { container } = render(
      <PlayerSurface request={request} onClose={vi.fn()} onPlayCatchup={vi.fn()} />,
    );

    await waitFor(() => expect(api.playbackHeartbeat).toHaveBeenCalled());
    await act(() => vi.advanceTimersByTimeAsync(11_000));
    expect(rotate).toHaveBeenCalledOnce();

    await act(() => vi.advanceTimersByTimeAsync(3000));
    expect(rotate).toHaveBeenCalledTimes(2);
    expect(container.textContent).not.toContain('Network error');
  });

  it('rotates an already-expired media grant without another ten-second dead window', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true });
    vi.mocked(api.createPlayback).mockImplementation(async () => ({
      ...leaseNumbered(1), mediaGrantExpiresAtMs: Date.now() - 1,
    }));
    const rotate = vi.spyOn(api, 'refreshMediaGrant').mockResolvedValue({
      token: 'grant-next',
      expiresAtMs: Date.now() + 600_000,
    });
    render(<PlayerSurface request={request} onClose={vi.fn()} onPlayCatchup={vi.fn()} />);

    await waitFor(() => expect(api.playbackHeartbeat).toHaveBeenCalled());
    await act(() => vi.advanceTimersByTimeAsync(1));

    expect(rotate).toHaveBeenCalledOnce();
  });
});
