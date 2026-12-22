import { act, renderHook } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { api, PlaybackLease, ResumePoint } from '../api';
import { PlaybackStatusActions } from './playbackStatus';
import { usePlaybackEngine } from './usePlaybackEngine';
import { RemuxController, RemuxSession } from './useRemuxSession';
import { watchProgressStore } from '../watchProgress';

type ErrorData = { fatal: boolean; type: string; details?: string; response?: { code: number } };
type HlsEventData = ErrorData | {
  audio?: { container?: string; codec?: string; levelCodec?: string };
  audiovideo?: { container?: string; codec?: string; levelCodec?: string };
  tracks?: {
    audio?: { container?: string; codec?: string; levelCodec?: string };
    audiovideo?: { container?: string; codec?: string; levelCodec?: string };
  };
  levels?: { audioCodec?: string }[];
  audioTracks?: { audioCodec?: string }[];
  firstLevel?: number;
};
type Handler = (event: string, data: HlsEventData) => void;

const { FakeHls, FakeMpegtsPlayer, createMpegtsPlayer } = vi.hoisted(() => {
  class FakeHls {
    static isSupported = () => true;
    static Events = {
      ERROR: 'hlsError',
      MANIFEST_PARSED: 'hlsManifestParsed',
      FRAG_BUFFERED: 'hlsFragBuffered',
      AUDIO_TRACKS_UPDATED: 'hlsAudioTracksUpdated',
      SUBTITLE_TRACKS_UPDATED: 'hlsSubtitleTracksUpdated',
      AUDIO_TRACK_SWITCHED: 'hlsAudioTrackSwitched',
      SUBTITLE_TRACK_SWITCH: 'hlsSubtitleTrackSwitch',
      BUFFER_CODECS: 'hlsBufferCodecs',
    };
    static ErrorTypes = { NETWORK_ERROR: 'networkError', MEDIA_ERROR: 'mediaError' };
    static last: FakeHls | null = null;

    audioTracks: unknown[] = [];
    subtitleTracks: unknown[] = [];
    audioTrack = -1;
    subtitleTrack = -1;
    subtitleDisplay = true;
    inFlightFragments = {
      main: { state: 'FRAG_LOADING', frag: { start: 850, sn: 170 } },
      subtitle: { state: 'IDLE', frag: { start: 700, sn: 140 } },
    };
    loadSource = vi.fn();
    attachMedia = vi.fn();
    startLoad = vi.fn();
    stopLoad = vi.fn();
    recoverMediaError = vi.fn();
    swapAudioCodec = vi.fn();
    destroy = vi.fn();
    private handlers = new Map<string, Handler[]>();

    constructor() { FakeHls.last = this; }

    on(event: string, handler: Handler) {
      this.handlers.set(event, [...(this.handlers.get(event) ?? []), handler]);
    }

    off(event: string, handler: Handler) {
      this.handlers.set(event, (this.handlers.get(event) ?? []).filter((h) => h !== handler));
    }

    emitError(data: ErrorData) {
      this.handlers.get(FakeHls.Events.ERROR)?.forEach((handler) => handler(FakeHls.Events.ERROR, data));
    }

    emitSubtitleSwitch(index: number) {
      this.subtitleTrack = index;
      this.handlers.get(FakeHls.Events.SUBTITLE_TRACK_SWITCH)
        ?.forEach((handler) => handler(FakeHls.Events.SUBTITLE_TRACK_SWITCH, {}));
    }

    emitBufferCodecs(data: Exclude<HlsEventData, ErrorData>) {
      this.handlers.get(FakeHls.Events.BUFFER_CODECS)
        ?.forEach((handler) => handler(FakeHls.Events.BUFFER_CODECS, data));
    }

    emitManifestParsed(audioCodec?: string) {
      this.handlers.get(FakeHls.Events.MANIFEST_PARSED)?.forEach((handler) => handler(
        FakeHls.Events.MANIFEST_PARSED,
        { levels: [{ audioCodec }], audioTracks: [], firstLevel: 0 },
      ));
    }
  }
  class FakeMpegtsPlayer {
    attachMediaElement = vi.fn();
    load = vi.fn();
    unload = vi.fn();
    play = vi.fn(() => Promise.resolve());
    destroy = vi.fn();
    private handlers = new Map<string, ((type: string, detail: string, info: unknown) => void)[]>();

    on(event: string, handler: (type: string, detail: string, info: unknown) => void) {
      this.handlers.set(event, [...(this.handlers.get(event) ?? []), handler]);
    }

    emitError(type: string, info: unknown = {}) {
      this.handlers.get('error')?.forEach((handler) => handler(type, '', info));
    }
  }
  const createMpegtsPlayer = vi.fn(() => new FakeMpegtsPlayer());
  return { FakeHls, FakeMpegtsPlayer, createMpegtsPlayer };
});

vi.mock('hls.js', () => ({ default: FakeHls }));
const mediaSourceAvailable = vi.hoisted(() => vi.fn(() => true));
vi.mock('mpegts.js', () => ({
  default: {
    getFeatureList: () => ({ mseLivePlayback: mediaSourceAvailable() }),
    createPlayer: createMpegtsPlayer,
    Events: { ERROR: 'error' },
    ErrorTypes: { NETWORK_ERROR: 'NetworkError', MEDIA_ERROR: 'MediaError' },
  },
}));

const lease: PlaybackLease = {
  id: 'lease-1',
  contentId: 'content-1',
  playlistId: 1,
  mediaGrant: 'grant-1',
  mediaGrantExpiresAtMs: Date.now() + 600_000,
  streamUrl: '/api/v1/stream?u=d.token&sid=lease-1&g=grant-1',
  sharedHlsUrl: null,
  relayUrl: null,
  transcodeUrl: null,
  remuxStartUrl: '/api/v1/remux/start?u=d.token&sid=lease-1&g=grant-1',
  downloadFileUrl: null,
};

const session: RemuxSession = {
  id: 'remux-1',
  playlistUrl: '/api/v1/remux/remux-1/main.m3u8?sid=lease-1&g=grant-1',
  duration: 3600,
  startAt: 0,
  nativeCopy: false,
  audio: 2,
};

// The engines are fetched on demand now, so an instance appears a microtask after the
// hook mounts rather than during it. Settle that here, once, instead of in ten tests.
async function mountEngine(
  remuxed: RemuxSession | null = session,
  engineLease: PlaybackLease = lease,
  roomLive = false,
  live = roomLive,
  ffmpegAvailable = true,
) {
  const video = document.createElement('video');
  const start = vi.fn();
  const remux: RemuxController = {
    session: remuxed,
    state: 'idle',
    available: ffmpegAvailable,
    ref: { current: remuxed },
    availableRef: { current: ffmpegAvailable },
    start,
    markPlaying: vi.fn(),
    markDied: vi.fn(),
  };
  const actions: PlaybackStatusActions = {
    setError: vi.fn(),
    setPaused: vi.fn(),
    setBuffering: vi.fn(),
    setBufferedEnd: vi.fn(),
    setAudioTranscoded: vi.fn(),
    setTime: vi.fn(),
    setTracks: vi.fn(),
    setCueText: vi.fn(),
  };
  const recoverMediaGrant = vi.fn().mockResolvedValue(true);
  const onTerminate = vi.fn();
  const opts = {
    lease: engineLease,
    leaseRef: { current: engineLease },
    live,
    catchup: false,
    roomLive,
    hold: false,
    contentId: engineLease.contentId,
    downloadId: null,
    activeUrl: remuxed ? remuxed.playlistUrl : engineLease.streamUrl!,
    activeSourceKey: '/api/v1/remux/remux-1/main.m3u8?sid=lease-1',
    sourceKey: '/api/v1/stream?u=d.token&sid=lease-1',
    videoRef: { current: video },
    remux,
    chosenTracks: { current: { audio: -1, subs: null as number | null } },
    actions,
    recoverMediaGrant,
    onTerminate,
  };
  const view = renderHook(() => usePlaybackEngine(opts));
  await act(async () => { await Promise.resolve(); });
  return {
    ...view,
    video,
    actions,
    choices: opts.chosenTracks.current,
    start,
    recoverMediaGrant,
    onTerminate,
    hls: FakeHls.last as InstanceType<typeof FakeHls>,
  };
}

describe('hls playback engine', () => {
  beforeEach(() => {
    watchProgressStore.clear();
    FakeHls.last = null;
    createMpegtsPlayer.mockClear();
    vi.spyOn(api, 'resumeAll').mockResolvedValue([]);
    vi.spyOn(api, 'saveResume').mockResolvedValue(null);
  });

  afterEach(() => {
    vi.restoreAllMocks();
    vi.unstubAllGlobals();
    vi.useRealTimers();
  });

  it('resumes native HLS once metadata arrives and lets later seeks stand', async () => {
    vi.spyOn(FakeHls, 'isSupported').mockReturnValue(false);
    vi.spyOn(HTMLMediaElement.prototype, 'canPlayType').mockReturnValue('probably');
    const { video } = await mountEngine({ ...session, startAt: 123 });
    expect(video.getAttribute('src')).toBe(session.playlistUrl);
    video.dispatchEvent(new Event('loadedmetadata'));
    expect(video.currentTime).toBe(123);
    video.currentTime = 234;
    video.dispatchEvent(new Event('loadedmetadata'));
    expect(video.currentTime).toBe(234);
  });

  it('keeps an explicit Off choice when HLS applies a manifest default after track discovery', async () => {
    const { choices, hls } = await mountEngine();
    hls.emitSubtitleSwitch(1);
    expect(hls.subtitleTrack).toBe(1);
    choices.subs = -1;
    hls.emitSubtitleSwitch(0);
    expect(hls.subtitleTrack).toBe(-1);
  });

  it.each(['h', 'l'])('uses native live HLS for %s when MediaSource cannot play TS', async (tag) => {
    mediaSourceAvailable.mockReturnValueOnce(false);
    vi.spyOn(HTMLMediaElement.prototype, 'canPlayType').mockReturnValue('probably');
    const streamUrl = `/api/v1/stream?u=${tag}.token&sid=lease-1&g=grant-1`;
    const { video } = await mountEngine(null, { ...lease, streamUrl, transcodeUrl: '/transcode' }, false, true);
    expect(video.getAttribute('src')).toBe(streamUrl + (tag === 'l' ? '&hls=1' : ''));
    expect(createMpegtsPlayer).not.toHaveBeenCalled();
  });

  it('opens the remux at the saved position while retaining the lease grant', async () => {
    const { hls } = await mountEngine({ ...session, startAt: 123.5 });
    expect(hls.loadSource).toHaveBeenCalledExactlyOnceWith(session.playlistUrl + '&start=123.5');
  });

  it('re-requests an evicted remux session instead of failing playback', async () => {
    const { hls, video, start, actions } = await mountEngine();
    video.currentTime = 942;

    hls.emitError({ fatal: true, type: FakeHls.ErrorTypes.NETWORK_ERROR, response: { code: 404 } });

    expect(start).toHaveBeenCalledWith(session.audio, 942);
    expect(vi.mocked(actions.setError).mock.calls).toEqual([[null]]);
  });

  it('redirects a stranded HLS download to the last of many unbuffered rewinds only once', async () => {
    vi.useFakeTimers();
    const { hls, video } = await mountEngine();
    for (let i = 0; i < 80; ++i) {
      video.currentTime = i % 2 ? 300 - i : 900 + i;
      video.dispatchEvent(new Event('seeking'));
      vi.advanceTimersByTime(10);
    }
    expect(hls.startLoad).not.toHaveBeenCalled();
    vi.advanceTimersByTime(150);
    expect(hls.startLoad).toHaveBeenCalledExactlyOnceWith(221, true);
    expect(hls.loadSource).toHaveBeenCalledOnce();
    expect(hls.destroy).not.toHaveBeenCalled();
  });

  it('redirects an outstanding subtitle request after the buffered video has already resumed', async () => {
    vi.useFakeTimers();
    const { hls, video } = await mountEngine();
    hls.subtitleTrack = 0;
    hls.inFlightFragments.subtitle.state = 'FRAG_LOADING';
    hls.inFlightFragments.main.state = 'IDLE';
    for (const target of [210, 160, 95]) {
      video.currentTime = target;
      video.dispatchEvent(new Event('seeking'));
      video.dispatchEvent(new Event('seeked'));
      vi.advanceTimersByTime(40);
    }
    vi.advanceTimersByTime(150);
    expect(hls.startLoad).toHaveBeenCalledExactlyOnceWith(95, true);
    expect(hls.loadSource).toHaveBeenCalledOnce();
  });

  it('leaves subtitle prefetch, on-target fragments and disabled tracks alone', async () => {
    vi.useFakeTimers();
    const { hls, video } = await mountEngine();
    const { subtitle } = hls.inFlightFragments;
    hls.subtitleTrack = 0;
    subtitle.state = 'FRAG_LOADING';
    const seek = (seconds: number) => {
      video.currentTime = seconds;
      video.dispatchEvent(new Event('seeking'));
      video.dispatchEvent(new Event('seeked'));
    };
    seek(700);
    vi.advanceTimersByTime(200);
    seek(100);
    subtitle.frag = { start: 120, sn: 24 };
    vi.advanceTimersByTime(200);
    seek(40);
    hls.subtitleTrack = -1;
    vi.advanceTimersByTime(200);
    expect(hls.startLoad).not.toHaveBeenCalled();
  });

  it('preserves buffered seeks, settled seeks and on-target downloads, and cancels work on close', async () => {
    vi.useFakeTimers();
    const { hls, video, unmount } = await mountEngine();
    Object.defineProperty(video, 'buffered', { value: { length: 1, start: () => 10, end: () => 25 } });
    const seek = (seconds: number) => {
      video.currentTime = seconds;
      video.dispatchEvent(new Event('seeking'));
    };
    seek(15);
    vi.advanceTimersByTime(200);
    seek(30);
    video.dispatchEvent(new Event('seeked'));
    vi.advanceTimersByTime(200);
    seek(850);
    vi.advanceTimersByTime(200);
    seek(50);
    unmount();
    vi.advanceTimersByTime(200);
    expect(hls.startLoad).not.toHaveBeenCalled();
  });

  it('drops every pending network retry when the engine is torn down', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true });
    const { hls, unmount } = await mountEngine();

    const failure = { fatal: true, type: FakeHls.ErrorTypes.NETWORK_ERROR, response: { code: 500 } };
    hls.emitError(failure);
    hls.emitError(failure);
    unmount();
    await vi.advanceTimersByTimeAsync(5000);

    expect(hls.destroy).toHaveBeenCalled();
    expect(hls.startLoad).not.toHaveBeenCalled();
  });

  it('refreshes an expired media grant instead of treating the lease as gone', async () => {
    const { hls, recoverMediaGrant, onTerminate } = await mountEngine();

    hls.emitError({
      fatal: true,
      type: FakeHls.ErrorTypes.NETWORK_ERROR,
      response: { code: 410 },
    });

    expect(recoverMediaGrant).toHaveBeenCalledOnce();
    expect(onTerminate).not.toHaveBeenCalled();
  });

  it.each([
    [409, 'another device'],
    [429, 'connection limit'],
  ])('surfaces typed playback admission status %i without a retry loop', async (status, copy) => {
    const hlsLease = {
      ...lease,
      streamUrl: '/api/v1/stream?u=h.token&sid=lease-1&g=grant-1',
    };
    const { hls, actions } = await mountEngine(null, hlsLease);

    hls.emitError({
      fatal: true,
      type: FakeHls.ErrorTypes.NETWORK_ERROR,
      response: { code: status },
    });

    expect(hls.destroy).toHaveBeenCalledOnce();
    expect(actions.setError).toHaveBeenLastCalledWith(expect.stringContaining(copy));
    expect(hls.startLoad).not.toHaveBeenCalled();
  });

  it('destroys hls.js after its fatal network recovery budget is exhausted', async () => {
    const { hls, actions } = await mountEngine();
    const failure = {
      fatal: true,
      type: FakeHls.ErrorTypes.NETWORK_ERROR,
      response: { code: 500 },
    };

    for (let attempt = 0; attempt < 5; attempt += 1) hls.emitError(failure);

    expect(hls.destroy).toHaveBeenCalledOnce();
    expect(actions.setError).toHaveBeenLastCalledWith(expect.stringContaining('Playback failed'));
  });

  it('keeps HLS direct and loads the advertised shared room path', async () => {
    const hlsLease = {
      ...lease,
      streamUrl: '/api/v1/stream?u=h.token&sid=lease-1&g=grant-1',
      sharedHlsUrl: '/api/v1/shared-hls?u=h.token&sid=lease-1&g=grant-1',
    };

    const { hls } = await mountEngine(null, hlsLease, true);

    expect(hls.loadSource).toHaveBeenCalledWith(hlsLease.sharedHlsUrl);
    expect(createMpegtsPlayer).not.toHaveBeenCalled();
  });

  it.each([
    ['provider HLS', 'h'],
    ['panel HLS variant', 'l'],
    ['raw transport stream', 't'],
  ])('normalizes every solo live %s through AAC before mounting it', async (_label, tag) => {
    const hlsLease = {
      ...lease,
      streamUrl: `/api/v1/stream?u=${tag}.token&sid=lease-1&g=grant-1`,
      transcodeUrl: `/api/v1/transcode?u=${tag}.token&sid=lease-1&g=grant-1`,
    };
    const { actions } = await mountEngine(null, hlsLease, false, true);

    expect(FakeHls.last).toBeNull();
    expect(createMpegtsPlayer).toHaveBeenCalledWith(expect.objectContaining({
      url: hlsLease.transcodeUrl,
    }));
    expect(actions.setAudioTranscoded).toHaveBeenLastCalledWith(true);
  });

  it('keeps direct HLS as the no-ffmpeg fallback', async () => {
    const hlsLease = {
      ...lease,
      streamUrl: '/api/v1/stream?u=h.token&sid=lease-1&g=grant-1',
      transcodeUrl: '/api/v1/transcode?u=h.token&sid=lease-1&g=grant-1',
    };
    const { hls } = await mountEngine(null, hlsLease, false, true, false);

    expect(hls.loadSource).toHaveBeenCalledWith(hlsLease.streamUrl);
    expect(createMpegtsPlayer).not.toHaveBeenCalled();
  });

  it('destroys mpegts.js after its fatal network recovery budget is exhausted', async () => {
    const tsLease = {
      ...lease,
      streamUrl: '/api/v1/stream?u=t.token&sid=lease-1&g=grant-1',
      transcodeUrl: '/api/v1/transcode?u=t.token&sid=lease-1&g=grant-1',
    };
    const { actions } = await mountEngine(null, tsLease);
    const player = createMpegtsPlayer.mock.results[0]?.value as InstanceType<typeof FakeMpegtsPlayer>;

    for (let attempt = 0; attempt < 4; attempt += 1) {
      player.emitError('NetworkError', { status: 500 });
    }

    expect(player.destroy).toHaveBeenCalledOnce();
    expect(actions.setError).toHaveBeenLastCalledWith(expect.stringContaining('Playback failed'));
  });

  it('does not hide provider refusal behind the frame left by the previous engine', async () => {
    const tsLease = {
      ...lease,
      streamUrl: '/api/v1/stream?u=t.token&sid=lease-1&g=grant-1',
      transcodeUrl: '/api/v1/transcode?u=t.token&sid=lease-1&g=grant-1',
    };
    const { video, actions } = await mountEngine(null, tsLease, false, true);
    Object.defineProperties(video, {
      videoWidth: { configurable: true, value: 1920 },
      readyState: { configurable: true, value: 3 },
    });
    const player = createMpegtsPlayer.mock.results[0]?.value as InstanceType<typeof FakeMpegtsPlayer>;

    player.emitError('NetworkError', { status: 429 });

    expect(actions.setError).toHaveBeenLastCalledWith(expect.stringContaining('connection limit'));
    expect(player.unload).not.toHaveBeenCalled();
  });

  it('keeps a manual seek when direct playback history arrives late', async () => {
    let finish!: (points: ResumePoint[]) => void;
    vi.spyOn(api, 'resumeAll').mockReturnValue(new Promise(resolve => { finish = resolve; }));
    const { video, unmount } = await mountEngine(null);
    video.currentTime = 180;
    video.dispatchEvent(new Event('seeking'));
    finish([{ contentId: lease.contentId, watched: false, positionMs: 600_000, durationMs: 3_600_000, updatedMs: 1 }]);
    await Promise.resolve();
    video.dispatchEvent(new Event('loadedmetadata'));
    expect(video.currentTime).toBe(180);
    unmount();
  });

  it('never seeks a torn-down source to a resume point that arrived late', async () => {
    let resolveResume: (points: ResumePoint[]) => void = () => {};
    vi.spyOn(api, 'resumeAll').mockReturnValue(new Promise((resolve) => { resolveResume = resolve; }));
    const { video, unmount } = await mountEngine(null);

    unmount();
    resolveResume([{
      contentId: lease.contentId, watched: false, positionMs: 600_000, durationMs: 3_600_000, updatedMs: Date.now(),
    }]);
    await vi.waitFor(() => expect(api.resumeAll).toHaveBeenCalled());
    video.dispatchEvent(new Event('loadedmetadata'));

    expect(video.currentTime).toBe(0);
  });

  it('publishes the final position before its cleanup save finishes', async () => {
    vi.spyOn(api, 'saveResume').mockReturnValue(new Promise(() => {}));
    const { video, unmount } = await mountEngine();
    video.currentTime = 600;

    unmount();

    expect(watchProgressStore.getSnapshot().get(lease.contentId)).toBeCloseTo(1 / 6);
  });

  it('persists periodic and cleanup positions in observation order', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true });
    let finishFirst!: (value: null) => void;
    vi.mocked(api.saveResume)
      .mockReturnValueOnce(new Promise((resolve) => { finishFirst = resolve; }))
      .mockResolvedValue(null);
    const { video, unmount } = await mountEngine();
    video.currentTime = 300;

    await act(() => vi.advanceTimersByTimeAsync(5000));
    video.currentTime = 600;
    unmount();

    // The final write is queued behind the periodic one. Otherwise a slow earlier request can
    // finish last and move the server's progress backwards after this page has closed.
    expect(api.saveResume).toHaveBeenCalledTimes(1);
    finishFirst(null);
    await act(async () => { await Promise.resolve(); await Promise.resolve(); });
    expect(api.saveResume).toHaveBeenCalledTimes(2);
    expect(vi.mocked(api.saveResume).mock.calls.map((call) => call[1])).toEqual([
      300_000, 600_000,
    ]);
  });

  it('does not resurrect a destroyed mpegts engine from a queued error callback', async () => {
    const tsLease = {
      ...lease,
      streamUrl: '/api/v1/stream?u=t.token&sid=lease-1&g=grant-1',
      transcodeUrl: '/api/v1/transcode?u=t.token&sid=lease-1&g=grant-1',
    };
    const { unmount } = await mountEngine(null, tsLease);
    const player = createMpegtsPlayer.mock.results[0]?.value as InstanceType<typeof FakeMpegtsPlayer>;
    expect(createMpegtsPlayer).toHaveBeenCalledOnce();

    unmount();
    player.emitError('MediaError');

    expect(createMpegtsPlayer).toHaveBeenCalledOnce();
  });
});
