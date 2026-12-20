import { renderHook, waitFor } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import { PlaybackStatusActions } from './playbackStatus';
import { useMediaElement } from './useMediaElement';

const actions = (): PlaybackStatusActions => ({
  setError: vi.fn(),
  setPaused: vi.fn(),
  setBuffering: vi.fn(),
  setBufferedEnd: vi.fn(),
  setAudioTranscoded: vi.fn(),
  setTime: vi.fn(),
  setTracks: vi.fn(),
  setCueText: vi.fn(),
});

function observeMedia(video: HTMLVideoElement, status: PlaybackStatusActions, remux = false) {
  return renderHook(() => useMediaElement({
    videoRef: { current: video },
    hlsRef: { current: null },
    mpegtsRef: { current: null },
    remuxRef: { current: remux ? {
      id: 'remux', playlistUrl: '/master.m3u8', duration: 300, startAt: 0, nativeCopy: false, audio: 2,
    } : null },
    chosenTracks: { current: { audio: 2, subs: remux ? 0 : null } },
    activeUrl: '/movie.mp4',
    actions: status,
    onEnded: vi.fn(),
    onPlaying: vi.fn(),
    onRemuxDied: vi.fn(),
    onNativeError: vi.fn(),
  }));
}

describe('native media tracks', () => {
  it('keeps remux menus and hands selected captions to iPhone fullscreen and back', () => {
    const video = document.createElement('video');
    const track = { kind: 'subtitles', label: 'English', mode: 'disabled' };
    Object.defineProperty(video, 'textTracks', { value: [track] });
    const status = actions();
    const view = observeMedia(video, status, true);
    video.dispatchEvent(new Event('loadedmetadata'));
    expect(view.result.current.current.text[0]).toBe(track);
    expect(status.setTracks).not.toHaveBeenCalled();
    expect(track.mode).toBe('hidden');
    video.dispatchEvent(new Event('webkitbeginfullscreen'));
    expect(track.mode).toBe('showing');
    video.dispatchEvent(new Event('webkitendfullscreen'));
    expect(track.mode).toBe('hidden');
    view.unmount();
  });

  it('reports a hidden subtitle track as selected because the app renders its cues', () => {
    const video = document.createElement('video');
    const track = {
      kind: 'subtitles',
      label: 'English',
      language: 'en',
      mode: 'hidden',
      cues: null,
    };
    Object.defineProperty(video, 'textTracks', {
      configurable: true,
      value: Object.assign([track], {
        addEventListener: vi.fn(),
        removeEventListener: vi.fn(),
      }),
    });
    const status = actions();
    const view = observeMedia(video, status);

    video.dispatchEvent(new Event('loadedmetadata'));

    expect(status.setTracks).toHaveBeenLastCalledWith(expect.objectContaining({
      subs: { names: ['English'], current: 0 },
    }));
    view.unmount();
  });

  it('shows late and overlapping dialogue while paused and clears it on a backward seek', async () => {
    const video = document.createElement('video');
    const cues: Partial<VTTCue>[] = [];
    Object.defineProperty(video, 'textTracks', { value: [
      { kind: 'metadata', mode: 'hidden', cues: [{ startTime: 0, endTime: 100, text: 'metadata' }] },
      { kind: 'subtitles', mode: 'hidden', cues },
    ] });
    const status = actions();
    const view = observeMedia(video, status);
    video.currentTime = 45;
    video.dispatchEvent(new Event('seeked'));
    expect(status.setCueText).toHaveBeenLastCalledWith('');
    cues.push({ startTime: 43, endTime: 47, text: '<i>First</i>' },
      { startTime: 44, endTime: 46, text: 'Second' }, { startTime: 48, endTime: 50, text: 'Later' });
    await waitFor(() => expect(status.setCueText).toHaveBeenLastCalledWith('First\nSecond'));
    video.currentTime = 10;
    video.dispatchEvent(new Event('seeked'));
    expect(status.setCueText).toHaveBeenLastCalledWith('');
    view.unmount();
  });

  it('displays subtitle dialogue without complete or partial formatting markers', async () => {
    const video = document.createElement('video');
    const text = [
      '<v Alex><b>Wait &amp; listen.</b></v>',
      'b>Opening tag fragment./b>',
      '/b>Closing tag fragment./b>',
      '&lt;i&gt;Escaped formatting.&lt;/i&gt;',
      'Two comparisons: 2 < 3 and 4 &gt; 1.',
    ].join('\n');
    Object.defineProperty(video, 'textTracks', {
      value: [{ kind: 'subtitles', mode: 'hidden', cues: [{ startTime: 0, endTime: 2, text }] }],
    });
    const status = actions();
    const view = observeMedia(video, status);

    await waitFor(() => expect(status.setCueText).toHaveBeenLastCalledWith([
      'Wait & listen.',
      'Opening tag fragment.',
      'Closing tag fragment.',
      'Escaped formatting.',
      'Two comparisons: 2 < 3 and 4 > 1.',
    ].join('\n')));

    view.unmount();
  });
});
