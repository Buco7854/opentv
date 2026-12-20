import { render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router';
import { describe, expect, it, vi } from 'vitest';
import { api, Channel } from '../api';
import { WatchChannelScreen, WatchCatchupScreen } from './WatchScreen';

describe('watch route loading', () => {
  it('starts catch-up without waiting for a stuck guide and cancels that lookup on exit', async () => {
    vi.spyOn(api, 'channel').mockResolvedValue({ contentId: 'live', name: 'News', id: 2 } as Channel);
    const guide = vi.spyOn(api, 'guide').mockReturnValue(new Promise(() => {}));
    const create = vi.spyOn(api, 'createPlayback').mockReturnValue(new Promise(() => {}));
    const view = render(
      <MemoryRouter initialEntries={['/catchup/2/1000/2000']}>
        <Routes><Route path="/catchup/:channelId/:startMs/:endMs" element={<WatchCatchupScreen />} /></Routes>
      </MemoryRouter>,
    );
    await waitFor(() => expect(create).toHaveBeenCalledOnce());
    expect(guide.mock.calls[0]?.[1]?.aborted).toBe(false);
    view.unmount();
    expect(guide.mock.calls[0]?.[1]?.aborted).toBe(true);
    vi.restoreAllMocks();
  });

  it('announces content resolution instead of exposing a silent empty player', () => {
    vi.spyOn(api, 'channel').mockReturnValue(new Promise(() => {}));
    render(
      <MemoryRouter initialEntries={['/watch/movie']}>
        <Routes><Route path="/watch/:channelId" element={<WatchChannelScreen />} /></Routes>
      </MemoryRouter>,
    );

    expect(screen.getByRole('status', { name: 'Working…' })).toBeTruthy();
  });
});
