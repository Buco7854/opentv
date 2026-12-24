import { readFileSync } from 'node:fs';
import { act, fireEvent, render, renderHook, screen } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { api, ApiError, SessionCommand, WatchIntent } from '../api';
import type { SessionCommandInput, SyncState } from '../api';
import * as errors from '../errors';
import { t } from '../i18n';
import { useWatchTogether, WatchTogetherSheet } from './WatchTogether';

const command = (overrides: Partial<SessionCommand>): SessionCommand => ({
  type: 'room-audio',
  sequence: 1,
  text: null,
  peerId: null,
  peerName: null,
  requestId: null,
  accepted: null,
  quiet: false,
  sync: null,
  members: null,
  audioIndex: 0,
  generation: 1,
  ...overrides,
});

describe('watch-together capacity preflight', () => {
  afterEach(() => {
    vi.useRealTimers();
    vi.restoreAllMocks();
  });

  it('keeps the player open while joining and separates role changes from request answers', async () => {
    const hook = renderHook(() => useWatchTogether({
      selfId: 'host', video: { current: null }, active: false, live: true, sharesRoomRead: true,
      contentId: 'content', send: { current: null },
    }));
    const guest = { id: 'guest', name: 'Alex', host: false, controller: false };
    const ask = vi.fn();
    const onDismiss = vi.fn();
    const watchAlone = vi.fn();
    const choice = { ...hook.result.current, choosing: true, requiresJoin: true, ask, watchAlone,
      peers: [{ ...guest, sameAccount: true }] };
    const view = render(<WatchTogetherSheet wt={choice} onDismiss={onDismiss} />);
    fireEvent.click(screen.getByRole('button', { name: 'Join' }));
    expect(ask).toHaveBeenCalledWith('guest');
    expect(onDismiss).not.toHaveBeenCalled();
    expect(watchAlone).not.toHaveBeenCalled();
    fireEvent.click(screen.getByRole('button', { name: t('watch.dontJoin') }));
    expect(watchAlone).toHaveBeenCalledOnce();

    const setControl = vi.fn();
    const answerControl = vi.fn();
    const leave = vi.fn().mockResolvedValue(undefined);
    const room = { ...hook.result.current, isHost: true, canControl: true, inRoom: true,
      controlRequests: [{ peerId: guest.id, peerName: guest.name }],
      members: [{ id: 'host', name: 'Host', host: true, controller: true }, guest],
      setControl, answerControl, leave };
    view.rerender(<WatchTogetherSheet wt={room} onDismiss={onDismiss} />);
    fireEvent.click(screen.getByRole('button', { name: 'Allow' }));
    expect(answerControl).toHaveBeenCalledWith('guest', true);
    expect(screen.queryByText('Remove')).toBeNull();
    fireEvent.click(screen.getByRole('button', { name: /Alex,/ }));
    fireEvent.click(screen.getByRole('button', { name: 'Grant control' }));
    expect(setControl).toHaveBeenCalledWith('guest', true);
    await act(async () => { fireEvent.click(screen.getByRole('button', { name: 'Leave room' })); });
    expect(leave).toHaveBeenCalledOnce();
    expect(onDismiss).toHaveBeenCalledOnce();
  });

  it('ignores an intent response that arrives after fail-open released playback', async () => {
    vi.useFakeTimers();
    let resolveIntent!: (intent: WatchIntent) => void;
    vi.spyOn(api, 'playbackIntent').mockReturnValue(
      new Promise((resolve) => { resolveIntent = resolve; }),
    );
    const video = { current: document.createElement('video') };
    const send = { current: null };
    const view = renderHook(() => useWatchTogether({
      selfId: 'lease-1',
      video,
      active: true,
      live: true,
      sharesRoomRead: true,
      contentId: 'content-1',
      send,
    }));

    await act(async () => {});
    expect(view.result.current.checking).toBe(true);

    act(() => vi.advanceTimersByTime(4_000));
    expect(view.result.current.checking).toBe(false);

    await act(async () => resolveIntent({
      sameContent: [{ id: 'peer-1', name: 'Peer', sameAccount: true }],
      full: true,
      limit: 1,
      requiresJoin: true,
    }));

    expect(view.result.current.blocked).toBe(false);
    expect(view.result.current.choosing).toBe(false);
    expect(view.result.current.peers).toEqual([]);
  });

  it('does not let a stale room-go release a newer barrier', async () => {
    vi.spyOn(api, 'playbackIntent').mockResolvedValue({
      sameContent: [], full: false, limit: 1, requiresJoin: false,
    });
    const element = document.createElement('video');
    vi.spyOn(element, 'pause').mockImplementation(() => {});
    vi.spyOn(element, 'play').mockResolvedValue();
    const view = renderHook(() => useWatchTogether({
      selfId: 'lease-1',
      video: { current: element },
      active: true,
      live: false,
      sharesRoomRead: true,
      contentId: 'content-1',
      send: { current: null },
      onRoomAudio: vi.fn(),
    }));
    await act(async () => {});

    act(() => view.result.current.onCommand(command({ generation: 8, sequence: 8 })));
    expect(view.result.current.loading).toBe(true);
    act(() => view.result.current.onCommand(command({
      type: 'room-go', generation: 7, sequence: 9, audioIndex: null,
    })));
    expect(view.result.current.loading).toBe(true);
    act(() => view.result.current.onCommand(command({
      type: 'room-go', generation: 8, sequence: 10, audioIndex: null,
    })));
    expect(view.result.current.loading).toBe(false);
  });

  it('keeps pending control requests on roster refresh until a guest leaves or gains control', async () => {
    vi.spyOn(api, 'playbackIntent').mockResolvedValue({
      sameContent: [], full: false, limit: 1, requiresJoin: false,
    });
    const video = { current: null };
    const view = renderHook(() => useWatchTogether({
      selfId: 'host', video, active: true, live: true, sharesRoomRead: true,
      contentId: 'content', send: { current: null },
    }));
    await act(async () => {});
    const host = { id: 'host', name: 'Me', host: true, controller: true };
    const guest = { id: 'guest', name: 'Guest', host: false, controller: false };
    const roster = command({ type: 'room-state', members: [host, guest] });
    act(() => {
      view.result.current.onCommand(roster);
      view.result.current.onCommand(command({ type: 'control-request', peerId: guest.id }));
      view.result.current.onCommand(command({ type: 'control-request', peerId: 'departed' }));
      view.result.current.onCommand(roster);
    });
    expect(view.result.current.controlRequests.map((r) => r.peerId)).toEqual([guest.id]);
    act(() => view.result.current.onCommand(command({
      type: 'room-state', members: [host, { ...guest, controller: true }],
    })));
    expect(view.result.current.controlRequests).toEqual([]);
  });

  it('does not clear provider-full when the lease has no real shared room transport', async () => {
    vi.spyOn(api, 'playbackIntent').mockResolvedValue({
      sameContent: [{ id: 'peer-1', name: 'Peer', sameAccount: false }],
      full: true,
      limit: 1,
      requiresJoin: false,
    });
    const view = renderHook(() => useWatchTogether({
      selfId: 'lease-1',
      video: { current: document.createElement('video') },
      active: true,
      live: true,
      sharesRoomRead: false,
      contentId: 'content-1',
      send: { current: null },
    }));
    await act(async () => {});
    expect(view.result.current.blocked).toBe(true);

    act(() => view.result.current.onCommand(command({
      type: 'room-state',
      members: [
        { id: 'lease-1', name: 'Me', host: false, controller: false },
        { id: 'peer-1', name: 'Peer', host: true, controller: true },
      ],
    })));

    expect(view.result.current.inRoom).toBe(true);
    expect(view.result.current.blocked).toBe(true);
  });

  it('reports ready only for the current barrier generation', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true });
    vi.spyOn(api, 'playbackIntent').mockResolvedValue({
      sameContent: [], full: false, limit: 1, requiresJoin: false,
    });
    const ready = vi.spyOn(api, 'sessionReady').mockResolvedValue(undefined);
    const element = document.createElement('video');
    vi.spyOn(element, 'pause').mockImplementation(() => {});
    const view = renderHook(() => useWatchTogether({
      selfId: 'lease-1',
      video: { current: element },
      active: true,
      live: false,
      sharesRoomRead: true,
      contentId: 'content-1',
      send: { current: null },
      onRoomAudio: vi.fn(),
    }));
    await act(async () => {});

    act(() => view.result.current.onCommand(command({ generation: 8, sequence: 8 })));
    await act(() => vi.advanceTimersByTimeAsync(1000));
    act(() => view.result.current.onCommand(command({ generation: 9, sequence: 9 })));
    await act(() => vi.advanceTimersByTimeAsync(4000));

    expect(ready).toHaveBeenCalledTimes(1);
    expect(ready).toHaveBeenCalledWith('lease-1', 9);
  });

  it('does not let host handoff echo an in-flight seek from a stale position', async () => {
    vi.useFakeTimers();
    vi.spyOn(api, 'playbackIntent').mockResolvedValue({
      sameContent: [], full: false, limit: 1, requiresJoin: false,
    });
    const element = document.createElement('video');
    element.currentTime = 10;
    Object.defineProperty(element, 'readyState', { configurable: true, value: 4 });
    vi.spyOn(element, 'play').mockResolvedValue();
    vi.spyOn(element, 'pause').mockImplementation(() => {});
    const sendFrame = vi.fn((_frame: SessionCommandInput) => true);
    const view = renderHook(() => useWatchTogether({
      selfId: 'lease-1',
      video: { current: element },
      active: true,
      live: false,
      sharesRoomRead: true,
      contentId: 'content-1',
      send: { current: sendFrame },
    }));
    await act(async () => {});
    act(() => view.result.current.onCommand(command({
      type: 'room-state',
      members: [
        { id: 'old-host', name: 'Host', host: true, controller: true },
        { id: 'lease-1', name: 'Me', host: false, controller: true },
        { id: 'peer-2', name: 'Peer', host: false, controller: true },
      ],
    })));
    act(() => view.result.current.onCommand(command({
      type: 'sync',
      sync: { positionMs: 60_000, paused: false, rate: 1, seek: true },
    })));
    // A real player can still report its pre-seek position while the seek is landing.
    element.currentTime = 10;
    sendFrame.mockClear();

    act(() => view.result.current.onCommand(command({
      type: 'room-state',
      members: [
        { id: 'lease-1', name: 'Me', host: true, controller: true },
        { id: 'peer-2', name: 'Peer', host: false, controller: true },
      ],
    })));

    expect(sendFrame).not.toHaveBeenCalled();

    // A simultaneous join grows the promoted host's roster. That still must not turn its
    // pre-seek position into a new deliberate seek while the old command is landing.
    act(() => view.result.current.onCommand(command({
      type: 'room-state',
      members: [
        { id: 'lease-1', name: 'Me', host: true, controller: true },
        { id: 'peer-2', name: 'Peer', host: false, controller: true },
        { id: 'peer-3', name: 'New peer', host: false, controller: false },
      ],
    })));

    expect(sendFrame).not.toHaveBeenCalled();

    element.currentTime = 60;
    await act(() => vi.advanceTimersByTimeAsync(2000));
    expect(sendFrame).toHaveBeenCalledTimes(1);
    const [firstFrame] = sendFrame.mock.calls[0] ?? [];
    expect(firstFrame?.sync).toMatchObject({ positionMs: 60_000, seek: true });
  });

  it('keeps a deliberately paused room paused when a reload barrier finishes', async () => {
    vi.spyOn(api, 'playbackIntent').mockResolvedValue({
      sameContent: [], full: false, limit: 1, requiresJoin: false,
    });
    let paused = true;
    const element = document.createElement('video');
    Object.defineProperty(element, 'paused', { configurable: true, get: () => paused });
    const play = vi.spyOn(element, 'play').mockImplementation(async () => { paused = false; });
    vi.spyOn(element, 'pause').mockImplementation(() => { paused = true; });
    const view = renderHook(() => useWatchTogether({
      selfId: 'lease-1',
      video: { current: element },
      active: true,
      live: false,
      sharesRoomRead: true,
      contentId: 'content-1',
      send: { current: null },
      onRoomAudio: vi.fn(),
    }));
    await act(async () => {});

    act(() => view.result.current.onCommand(command({ generation: 4, sequence: 4 })));
    act(() => view.result.current.onCommand(command({
      type: 'room-go', generation: 4, sequence: 5, audioIndex: null,
    })));

    expect(view.result.current.loading).toBe(false);
    expect(paused).toBe(true);
    expect(play).not.toHaveBeenCalled();
  });

  it('does not report a failed own-device request after another request already joined it', async () => {
    vi.spyOn(api, 'playbackIntent').mockResolvedValue({
      sameContent: [{ id: 'own-phone', name: 'Phone', sameAccount: true }],
      full: false,
      limit: 2,
      requiresJoin: true,
    });
    let rejectJoin!: (cause: unknown) => void;
    vi.spyOn(api, 'joinRequest').mockReturnValue(new Promise((_, reject) => { rejectJoin = reject; }));
    const reported = vi.spyOn(errors, 'reportError');
    const view = renderHook(() => useWatchTogether({
      selfId: 'lease-3',
      video: { current: document.createElement('video') },
      active: true,
      live: false,
      sharesRoomRead: true,
      contentId: 'content-1',
      send: { current: null },
    }));
    await act(async () => {});

    act(() => view.result.current.ask('own-phone'));
    act(() => view.result.current.onCommand(command({
      type: 'room-state',
      members: [
        { id: 'own-phone', name: 'Me', host: true, controller: true },
        { id: 'lease-3', name: 'Me', host: false, controller: true },
      ],
    })));
    await act(async () => rejectJoin(new ApiError('Already joined', 404, 'not_found')));

    expect(view.result.current.inRoom).toBe(true);
    expect(reported).not.toHaveBeenCalled();
  });

  it('turns declining a required own-device join into the typed refusal', async () => {
    vi.spyOn(api, 'playbackIntent').mockResolvedValue({
      sameContent: [
        { id: 'friend', name: 'Friend', sameAccount: false },
        { id: 'own-tv', name: 'My television', sameAccount: true },
      ],
      full: false,
      limit: 2,
      requiresJoin: true,
    });
    const refuse = vi.spyOn(api, 'watchAlone').mockRejectedValue(
      new ApiError(
        'This account is already playing this content on another device',
        409,
        'same_content_already_playing',
      ),
    );
    const view = renderHook(() => useWatchTogether({
      selfId: 'lease-2',
      video: { current: document.createElement('video') },
      active: true,
      live: false,
      sharesRoomRead: true,
      contentId: 'content-1',
      send: { current: null },
    }));
    await act(async () => {});

    expect(view.result.current.choosing).toBe(true);
    expect(view.result.current.requiresJoin).toBe(true);
    expect(view.result.current.peers.map((peer) => peer.id)).toEqual(['own-tv']);
    await act(async () => view.result.current.watchAlone());

    expect(refuse).toHaveBeenCalledWith('lease-2');
    expect(view.result.current.choosing).toBe(false);
    expect(view.result.current.refusal).toContain('another device');
  });
});

describe('watch-together seeks', () => {
  afterEach(() => {
    vi.useRealTimers();
    vi.restoreAllMocks();
  });

  /** A guest with control whose element, like a real one, reports a seek long before it lands. */
  async function joinRoom() {
    vi.useFakeTimers();
    vi.spyOn(api, 'playbackIntent').mockResolvedValue({
      sameContent: [], full: false, limit: 1, requiresJoin: false,
    });
    const element = document.createElement('video');
    const media = { seeking: false, paused: false, readyState: 4 };
    for (const key of ['seeking', 'paused', 'readyState'] as const) {
      Object.defineProperty(element, key, { configurable: true, get: () => media[key] });
    }
    const emit = (...events: string[]) => events.forEach((name) => element.dispatchEvent(new Event(name)));
    vi.spyOn(element, 'play').mockImplementation(async () => { media.paused = false; emit('play'); });
    vi.spyOn(element, 'pause').mockImplementation(() => { media.paused = true; emit('pause'); });
    const sent: SyncState[] = [];
    const send = { current: (frame: SessionCommandInput) => { sent.push(frame.sync!); return true; } };
    const onRoomSeek = vi.fn();
    const video = { current: element };
    const view = renderHook(() => useWatchTogether({
      selfId: 'me', video, active: true, live: false, sharesRoomRead: true,
      contentId: 'content-1', send, onRoomSeek,
    }));
    await act(async () => {});
    const receive = (overrides: Partial<SessionCommand>) =>
      act(() => view.result.current.onCommand(command(overrides)));
    receive({
      type: 'room-state',
      members: [
        { id: 'host', name: 'Host', host: true, controller: true },
        { id: 'me', name: 'Me', host: false, controller: true },
      ],
    });
    return {
      element, media, emit, sent, onRoomSeek, receive,
      receiveSync: (sync: Partial<SyncState>) => receive({
        type: 'sync', sync: { positionMs: 0, paused: false, rate: 1, seek: false, ...sync },
      }),
      startSeek: (seconds = element.currentTime) => {
        element.currentTime = seconds;
        media.seeking = true;
        emit('seeking');
      },
      land: () => { media.seeking = false; emit('seeked', 'canplay'); },
    };
  }

  it('announces a seek as it starts, once, instead of after the stream lands', async () => {
    const room = await joinRoom();
    room.startSeek(600);
    expect(room.sent).toEqual([{ positionMs: 600_000, paused: false, rate: 1, seek: true }]);
    vi.advanceTimersByTime(6_000);
    room.land();
    expect(room.sent).toHaveLength(1);
  });

  it.each([true, false])('does not echo a peer position (seek: %s) that takes seconds to land', async (seek) => {
    const room = await joinRoom();
    room.receiveSync({ positionMs: 600_000, seek });
    expect(room.element.currentTime).toBe(600);
    room.startSeek();
    vi.advanceTimersByTime(6_000);
    room.land();
    expect(room.sent).toEqual([]);
    // The room's old target must not swallow a later jump back to the same place.
    room.element.currentTime = 700;
    room.startSeek(600);
    expect(room.sent.map(({ positionMs }) => positionMs)).toEqual([600_000]);
  });

  it('follows the newest deliberate seek even while an earlier one is still loading', async () => {
    const room = await joinRoom();
    room.receiveSync({ positionMs: 60_000, seek: true });
    room.startSeek();
    room.receiveSync({ positionMs: 600_000, seek: true });
    expect(room.element.currentTime).toBe(600);
    expect(room.onRoomSeek.mock.calls).toEqual([[60], [600]]);
    // The first seek's completion can still be queued behind the replacement.
    room.emit('seeked', 'seeking');
    room.receiveSync({ positionMs: 60_000 });
    expect(room.element.currentTime).toBe(600);
    expect(room.sent).toEqual([]);
  });

  it('does not mistake a reattached source opening for a viewer driving the room', async () => {
    const room = await joinRoom();
    room.element.currentTime = 0;
    room.media.readyState = 0;
    room.emit('emptied', 'play');
    room.media.readyState = 1;
    room.startSeek(40);
    room.media.readyState = 4;
    room.land();
    expect(room.sent).toEqual([]);
    room.startSeek(90);
    expect(room.sent).toHaveLength(1);
  });

  it('sends the first jump and the final target of a held seek key', async () => {
    const room = await joinRoom();
    for (const target of [10, 20, 30, 40]) {
      room.startSeek(target);
      vi.advanceTimersByTime(30);
    }
    vi.advanceTimersByTime(200);
    expect(room.sent.map(({ positionMs }) => positionMs)).toEqual([10_000, 40_000]);
  });

  it('drops a queued local target when the room moves first', async () => {
    const room = await joinRoom();
    room.startSeek(10);
    room.startSeek(20);
    room.receiveSync({ positionMs: 600_000, seek: true });
    room.startSeek();
    vi.advanceTimersByTime(1_000);
    expect(room.sent.map(({ positionMs }) => positionMs)).toEqual([10_000]);
  });

  it('ignores play state it applied for the room but not a quick double toggle by the viewer', async () => {
    const room = await joinRoom();
    // A position apart from ours, but within the drift the room tolerates.
    room.receiveSync({ positionMs: 3_000, paused: true });
    room.receive({ type: 'play' });
    room.element.play();
    expect(room.sent).toEqual([]);
    room.element.pause();
    room.element.play();
    expect(room.sent.map(({ paused }) => paused)).toEqual([true, false]);
  });
});

it('keeps filled buttons legible inside the always-dark player in either theme', () => {
  const css = readFileSync('src/index.css', 'utf8');
  const player = /\n {2}\.player-frame \{([\s\S]*?)\n {2}\}/.exec(css)![1]!;
  const luminance = (token: string) => {
    const hex = new RegExp(`${token}: #([0-9A-F]{6})`, 'i').exec(player)?.[1];
    expect(hex, `${token} must be pinned, or the light theme leaks into the player`).toBeTruthy();
    const [r, g, b] = [0, 2, 4].map((i) => {
      const channel = parseInt(hex!.slice(i, i + 2), 16) / 255;
      return channel <= 0.04045 ? channel / 12.92 : ((channel + 0.055) / 1.055) ** 2.4;
    });
    return 0.2126 * r! + 0.7152 * g! + 0.0722 * b!;
  };
  // .btn paints --c-bg text on a --c-fg fill.
  expect((luminance('--c-fg') + 0.05) / (luminance('--c-bg') + 0.05)).toBeGreaterThan(4.5);
});
