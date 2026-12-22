import { act, fireEvent, render, waitFor } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { api, Playlist, PlaylistRefreshState } from '../api';
import { languageSetting, t } from '../i18n';
import {
  hourLabel, intervalLabel, PlaylistMaintenanceDialog, RUNNING_POLL_MS, settleRefreshJob,
} from './PlaylistMaintenance';

const playlist: Playlist = {
  id: 7, name: 'Provider', mode: 'xtream', hasXtreamPanel: true, lastRefreshedMs: 0, channelCount: 3,
};
const state = (patch: Partial<PlaylistRefreshState> = {}): PlaylistRefreshState => ({
  schedule: { intervalHours: 12, guideIntervalHours: 24, preferredHour: 4 },
  lastRefreshedMs: Date.UTC(2026, 0, 1, 4),
  guideLastRefreshedMs: 0,
  nextRefreshMs: Date.UTC(2026, 0, 1, 16),
  nextGuideMs: null,
  running: false,
  failed: false,
  ...patch,
});

const renderDialog = (canSchedule = true, onRefreshed = vi.fn()) => render(
  <PlaylistMaintenanceDialog playlist={playlist} canSchedule={canSchedule}
                             onDismiss={vi.fn()} onRefreshed={onRefreshed} />,
);

describe('PlaylistMaintenanceDialog', () => {
  beforeEach(() => {
    vi.restoreAllMocks();
    languageSetting.set('en');
    document.getElementById('toast-root')?.remove();
  });
  afterEach(() => {
    vi.useRealTimers();
    languageSetting.set('auto');
  });

  it('shows last and next times, a never-run guide and a disabled schedule', async () => {
    vi.spyOn(api, 'playlistSchedule').mockResolvedValue(state());
    const view = renderDialog();

    expect(await view.findByText(t('maintenance.nextCatalog'))).toBeTruthy();
    expect(view.getByText(t('maintenance.never'))).toBeTruthy();
    expect(view.getByText(t('maintenance.disabled'))).toBeTruthy();
    expect(view.getByRole('status').textContent).toContain(t('maintenance.idle'));
    expect(api.playlistSchedule).toHaveBeenCalledTimes(1);
  });

  it('shows an immediate first run without displaying a date in 1970', async () => {
    vi.spyOn(api, 'playlistSchedule').mockResolvedValue(state({ nextRefreshMs: 0 }));
    const view = renderDialog();
    expect(await view.findByText(t('maintenance.due'))).toBeTruthy();
    expect(view.queryByText(/1970/)).toBeNull();
  });

  it('announces a failed scheduled refresh', async () => {
    vi.spyOn(api, 'playlistSchedule').mockResolvedValue(state({ failed: true }));
    const view = renderDialog();
    await waitFor(() => expect(view.getByRole('status').textContent).toContain(t('maintenance.failed')));
  });

  it('saves only the edited schedule and adopts the server answer', async () => {
    vi.spyOn(api, 'playlistSchedule').mockResolvedValue(state());
    const saved = state({ schedule: { intervalHours: 6, guideIntervalHours: 24, preferredHour: 4 } });
    const update = vi.spyOn(api, 'updatePlaylistSchedule').mockResolvedValue(saved);
    const view = renderDialog();
    const save = await view.findByRole('button', { name: t('common.save') });
    expect((save as HTMLButtonElement).disabled).toBe(true);

    fireEvent.click(view.getByRole('button', { name: t('maintenance.catalogInterval') }));
    fireEvent.click(await view.findByRole('option', { name: intervalLabel(6) }));
    fireEvent.click(save);

    await waitFor(() => expect(update).toHaveBeenCalledWith(7, {
      intervalHours: 6, guideIntervalHours: 24, preferredHour: 4,
    }));
    await waitFor(() => expect((save as HTMLButtonElement).disabled).toBe(true));
  });

  it('explains a refused schedule inline', async () => {
    vi.spyOn(api, 'playlistSchedule').mockResolvedValue(state());
    vi.spyOn(api, 'updatePlaylistSchedule').mockRejectedValue(new Error('Invalid interval'));
    const view = renderDialog();
    fireEvent.click(await view.findByRole('button', { name: t('maintenance.guideInterval') }));
    fireEvent.click(await view.findByRole('option', { name: intervalLabel(0) }));
    fireEvent.click(view.getByRole('button', { name: t('common.save') }));
    expect((await view.findByRole('alert')).textContent).toBeTruthy();
  });

  it('polls a scheduled run only while open and stops on close', async () => {
    vi.useFakeTimers();
    const read = vi.spyOn(api, 'playlistSchedule').mockResolvedValue(state({ running: true }));
    const view = renderDialog();
    await act(async () => {});
    expect(view.getByRole('status').textContent).toContain(t('maintenance.running'));
    expect(read).toHaveBeenCalledTimes(1);

    await act(async () => { await vi.advanceTimersByTimeAsync(RUNNING_POLL_MS); });
    expect(read).toHaveBeenCalledTimes(2);

    view.unmount();
    await act(async () => { await vi.advanceTimersByTimeAsync(RUNNING_POLL_MS * 3); });
    expect(read).toHaveBeenCalledTimes(2);
  });

  it('runs a manual refresh as a job, then reloads state and the library', async () => {
    vi.useFakeTimers();
    vi.spyOn(api, 'playlistSchedule').mockResolvedValue(state());
    vi.spyOn(api, 'startRefreshJob').mockResolvedValue({ id: 'job-1', status: 'QUEUED', result: null });
    const status = vi.spyOn(api, 'refreshJobStatus').mockResolvedValue({
      id: 'job-1', status: 'SUCCEEDED',
      result: { playlist, catalogChanged: true, epgStatus: 'SUCCEEDED' },
    });
    const onRefreshed = vi.fn();
    const view = renderDialog(true, onRefreshed);
    await act(async () => {});

    fireEvent.click(view.getByRole('button', { name: t('maintenance.refreshNow') }));
    await act(async () => {});
    expect(view.getByRole('button', { name: t('playlists.refreshing') })).toHaveProperty('disabled', true);
    await act(async () => { await vi.advanceTimersByTimeAsync(1000); });

    expect(status).toHaveBeenCalledWith(7, 'job-1');
    expect(onRefreshed).toHaveBeenCalledTimes(1);
    expect(api.playlistSchedule).toHaveBeenCalledTimes(2);
    expect(document.querySelector('.toast.success .toast-text')?.textContent).toBe(t('playlists.refreshed'));
  });

  it('localizes intervals and hours in French', () => {
    languageSetting.set('fr');
    expect(intervalLabel(0)).toBe('Désactivée');
    expect(intervalLabel(6)).toBe('Toutes les 6 heures');
    expect(intervalLabel(24)).toBe('Tous les jours');
    expect(hourLabel(4)).toMatch(/04/);
    expect(t('maintenance.refreshNow')).toBe('Actualiser maintenant');
  });
});

describe('settleRefreshJob', () => {
  afterEach(() => vi.useRealTimers());

  it('stops polling once its owner is gone', async () => {
    vi.useFakeTimers();
    const status = vi.spyOn(api, 'refreshJobStatus');
    let alive = true;
    const settled = settleRefreshJob(7, { id: 'job', status: 'RUNNING', result: null }, () => alive);
    alive = false;
    await vi.advanceTimersByTimeAsync(5000);
    await expect(settled).resolves.toBeNull();
    expect(status).not.toHaveBeenCalled();
  });
});
