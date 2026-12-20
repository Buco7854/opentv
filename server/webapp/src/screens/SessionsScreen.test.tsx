import { act, fireEvent, render } from '@testing-library/react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { api, Session } from '../api';
import { SessionsScreen } from './SessionsScreen';

vi.mock('../api', () => ({
  api: {
    adminPlayback: vi.fn(),
    adminPlaybackCommand: vi.fn(),
    adminPlaybackEnd: vi.fn(),
  },
}));

function deferred<T>() {
  let resolve!: (value: T) => void;
  const promise = new Promise<T>((done) => { resolve = done; });
  return { promise, resolve };
}

const activeSession: Session = {
  id: 'lease-1',
  userId: 'user-1',
  username: 'alice',
  displayName: 'Alice',
  clientKind: 'BROWSER',
  ip: '127.0.0.1',
  userAgent: 'Test browser',
  playlistName: 'Movies',
  title: 'Test movie',
  kind: 'movie',
  logo: null,
  positionMs: 1_000,
  durationMs: 10_000,
  paused: false,
  live: false,
  startedAtMs: 1,
  lastSeenMs: 1,
  stream: {
    engine: 'native',
    direct: true,
    audioTranscoded: false,
    preparing: false,
    remux: null,
  },
  roomId: null,
  roomSize: 0,
};

describe('SessionsScreen polling', () => {
  beforeEach(() => {
    vi.useFakeTimers();
    vi.mocked(api.adminPlayback).mockReset();
  });

  it('shows a retry on initial failure and stops polling while hidden', async () => {
    const hidden = vi.spyOn(document, 'hidden', 'get').mockReturnValue(false);
    try {
      vi.mocked(api.adminPlayback).mockRejectedValueOnce(new Error('offline')).mockResolvedValue([activeSession]);
      const view = render(<SessionsScreen />);
      await act(async () => {});
      fireEvent.click(view.getByRole('button', { name: 'Retry' }));
      await act(async () => { await vi.advanceTimersByTimeAsync(1); });
      expect(view.getByText('Test movie')).toBeTruthy();
      hidden.mockReturnValue(true);
      fireEvent(document, new Event('visibilitychange'));
      await act(async () => { await vi.advanceTimersByTimeAsync(10_000); });
      expect(api.adminPlayback).toHaveBeenCalledTimes(2);
      hidden.mockReturnValue(false);
      fireEvent(document, new Event('visibilitychange'));
      await act(async () => {});
      expect(api.adminPlayback).toHaveBeenCalledTimes(3);
    } finally {
      hidden.mockRestore();
      vi.useRealTimers();
    }
  });

  it('does not schedule another protected poll after unmount', async () => {
    const request = deferred<[]>();
    vi.mocked(api.adminPlayback).mockReturnValue(request.promise);
    const screen = render(<SessionsScreen />);
    expect(api.adminPlayback).toHaveBeenCalledTimes(1);

    screen.unmount();
    await act(async () => request.resolve([]));
    await vi.advanceTimersByTimeAsync(10_000);

    expect(api.adminPlayback).toHaveBeenCalledTimes(1);
    vi.useRealTimers();
  });

  it('drops an optimistic pause once the lease it belonged to has ended', async () => {
    vi.mocked(api.adminPlayback).mockResolvedValue([activeSession]);
    vi.mocked(api.adminPlaybackCommand).mockResolvedValue(null);
    const view = render(<SessionsScreen />);
    await act(async () => {});

    fireEvent.click(view.getByRole('button', { name: 'Pause playback' }));
    await act(async () => {});
    expect(view.getByText(/Paused/)).toBeTruthy();

    vi.mocked(api.adminPlayback).mockResolvedValue([]);
    await act(async () => { await vi.advanceTimersByTimeAsync(800); });
    vi.mocked(api.adminPlayback).mockResolvedValue([activeSession]);
    await act(async () => { await vi.advanceTimersByTimeAsync(3000); });

    expect(view.queryByText(/Paused/)).toBeNull();
    view.unmount();
    vi.useRealTimers();
  });

  it('keeps a session visible when force-stop fails', async () => {
    vi.mocked(api.adminPlayback).mockResolvedValue([activeSession]);
    vi.mocked(api.adminPlaybackEnd).mockRejectedValue(new Error('failed'));
    const view = render(<SessionsScreen />);
    await act(async () => {});

    fireEvent.click(view.getByRole('button', { name: 'Stop playback' }));
    await act(async () => {});

    expect(view.getByText('Test movie')).toBeTruthy();
    view.unmount();
    vi.useRealTimers();
  });

  it('describes live AAC normalization without also claiming untouched audio', async () => {
    vi.mocked(api.adminPlayback).mockResolvedValue([{
      ...activeSession,
      live: true,
      kind: 'live',
      stream: {
        ...activeSession.stream,
        engine: 'hls',
        audioTranscoded: true,
      },
    }]);
    const view = render(<SessionsScreen />);
    await act(async () => {});

    fireEvent.click(view.getByRole('button', { name: 'Stream details' }));

    expect(view.getByText("The viewer's browser can't decode the original audio, so it is transcoded to AAC on the fly.")).toBeTruthy();
    expect(view.getByText('The video is copied unchanged; only the audio is converted.')).toBeTruthy();
    expect(view.queryByText(/passes the video and audio through as-is/)).toBeNull();
    view.unmount();
    vi.useRealTimers();
  });
});
