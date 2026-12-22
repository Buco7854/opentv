import { act, fireEvent, render, waitFor, within } from '@testing-library/react';
import { MemoryRouter, useLocation } from 'react-router';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import {
  api, PlaylistDeleteEffect, PlaylistEditField, PlaylistOperation,
} from '../api';
import { languageSetting, t } from '../i18n';
import { Dock } from './Dock';
import { playlistDeleteWarning, playlistRefreshNotice } from './PlaylistChooser';

const library = vi.hoisted(() => ({
  empty: false,
  playlistPanelOpen: true,
  setPlaylistPanelOpen: vi.fn(),
  reload: vi.fn().mockResolvedValue(undefined),
  rememberPlaylist: vi.fn(),
  forgetPlaylist: vi.fn(),
}));
const actor = vi.hoisted(() => ({ role: 'ADMIN' }));

vi.mock('../library', () => ({
  useLibrary: () => ({
    playlists: library.empty ? [] : [{
      id: 7,
      name: 'Provider',
      mode: 'url',
      hasXtreamPanel: false,
      lastRefreshedMs: 0,
      channelCount: 12,
    }],
    loading: false,
    error: null,
    ...library,
  }),
}));
vi.mock('../hooks', async (importOriginal) => ({
  useResource: (await importOriginal<typeof import('../hooks')>()).useResource,
  useDownloads: () => ({ list: [], byContentId: new Map(), refresh: vi.fn() }),
}));
vi.mock('../auth/AuthProvider', () => ({
  useAuth: () => ({
    user: { role: actor.role, displayName: 'Admin', username: 'admin' },
    logout: vi.fn().mockResolvedValue(undefined),
  }),
}));

function LocationMarker() {
  const location = useLocation();
  return <span data-testid="path">{location.pathname}</span>;
}

const renderDock = (path = '/browse/7') => render(
  <MemoryRouter initialEntries={[path]}>
    <Dock />
    <LocationMarker />
  </MemoryRouter>,
);

async function openAction(view: ReturnType<typeof render>, label: string) {
  fireEvent.click(document.querySelector('button[aria-label="Playlist actions"]')!);
  fireEvent.click(await view.findByRole('menuitem', { name: label }));
}

describe('Dock playlist operations', () => {
  beforeEach(() => {
    actor.role = 'ADMIN';
    vi.restoreAllMocks();
    library.empty = false;
    library.playlistPanelOpen = true;
    library.setPlaylistPanelOpen.mockClear();
    library.reload.mockClear();
    library.rememberPlaylist.mockClear();
    library.forgetPlaylist.mockClear();
    document.getElementById('toast-root')?.remove();
    languageSetting.set('en');
  });

  afterEach(() => {
    languageSetting.set('auto');
    document.getElementById('toast-root')?.remove();
  });

  it('keeps the mobile menu independent of playlists and hides server controls from ordinary users', () => {
    actor.role = 'USER';
    library.playlistPanelOpen = false;
    const view = renderDock();
    fireEvent.click(view.getByRole('button', { name: 'More' }));
    const menu = within(view.getByRole('dialog', { name: 'More' }));
    expect(menu.queryByLabelText(t('playlists.actions'))).toBeNull();
    expect(menu.queryByText('Administration')).toBeNull();
    expect(menu.queryByText('Now watching')).toBeNull();
    fireEvent.click(menu.getByRole('button', { name: /Your account/ }));
    expect(view.getByTestId('path').textContent).toBe('/security');
    expect(view.queryByRole('dialog')).toBeNull();
  });

  it('shares admin tools across the sidebar and mobile menu', () => {
    library.playlistPanelOpen = false;
    const view = renderDock();
    fireEvent.click(view.getByRole('button', { name: 'More' }));
    for (const name of ['Administration', 'Settings', 'Now watching', 'Downloads']) {
      expect(view.getAllByRole('button', { name })).toHaveLength(2);
    }
    fireEvent.click(within(view.getByRole('dialog')).getByText('Administration'));
    expect(view.getByTestId('path').textContent).toBe('/admin');
    expect(view.queryByRole('dialog')).toBeNull();
  });

  it('opens the selector from Android even with an empty library', () => {
    library.empty = true;
    const view = renderDock('/?manage=playlist');
    expect(library.setPlaylistPanelOpen).toHaveBeenCalledWith(true);
    expect(view.getByRole('button', { name: 'Add playlist' })).toBeTruthy();
    expect(view.getByTestId('path').textContent).toBe('/');
  });

  it('switches directly without fetching management permissions', () => {
    const capabilities = vi.spyOn(api, 'playlistCapabilities');
    const view = renderDock('/');
    const dialog = within(view.getByRole('dialog', { name: 'Switch playlist' }));
    expect(dialog.getByRole('button', { name: 'Add playlist' })).toBeTruthy();
    expect(dialog.getByLabelText(t('playlists.actions')).parentElement?.className).toBe('playlist-option');
    fireEvent.click(dialog.getByRole('button', { name: /Provider/ }));
    expect(library.setPlaylistPanelOpen).toHaveBeenCalledWith(false);
    expect(view.getByTestId('path').textContent).toBe('/browse/7');
    expect(capabilities).not.toHaveBeenCalled();
  });

  it('names the shared destinations and exposes the active browse route', () => {
    const view = renderDock('/browse/7');
    const nav = view.getByRole('navigation', { name: t('nav.navigation') });
    expect(Array.from(nav.querySelectorAll('button')).map((button) => button.textContent))
      .toEqual([t('nav.home'), t('nav.browse'), t('nav.favorites'), t('nav.search'), t('nav.more')]);
    expect(view.getByRole('button', { name: t('nav.browse') }).getAttribute('aria-current')).toBe('page');
    fireEvent.click(view.getByRole('button', { name: t('nav.home') }));
    expect(view.getByTestId('path').textContent).toBe('/');
  });

  it('returns focus from a portaled action menu when pressing Tab', async () => {
    vi.spyOn(api, 'playlistCapabilities').mockResolvedValue({ operations: [{
      operation: PlaylistOperation.DELETE, execution: 'IN_APP', browserPath: null,
    }] });
    const view = renderDock();
    const anchor = view.getByLabelText(t('playlists.actions'));
    fireEvent.click(anchor);
    await view.findByRole('menu');
    fireEvent.keyDown(document, { key: 'Tab' });
    await waitFor(() => expect(view.queryByRole('menu')).toBeNull());
    expect(document.activeElement).toBe(anchor);
  });

  it('loads the server-owned edit form before opening the dialog', async () => {
    vi.spyOn(api, 'playlistCapabilities').mockResolvedValue({
      operations: [{
        operation: PlaylistOperation.EDIT,
        execution: 'IN_APP',
        browserPath: null,
      }],
    });
    const edit = vi.spyOn(api, 'playlistEdit').mockResolvedValue({
      id: 7,
      name: 'Provider',
      mode: 'file',
      fields: [PlaylistEditField.NAME, PlaylistEditField.CONTENT],
      storedFields: [PlaylistEditField.CONTENT],
    });
    const view = renderDock();

    await openAction(view, t('playlists.edit.action'));

    expect(edit).toHaveBeenCalledWith(7);
    expect(await view.findByRole('dialog')).toBeTruthy();
    expect(view.queryByLabelText(t('playlists.url'))).toBeNull();
    expect(document.querySelector('input[type="file"]')).toBeTruthy();
  });

  it('loads deletion facts and renders them with client-localized wording', async () => {
    vi.spyOn(api, 'playlistCapabilities').mockResolvedValue({
      operations: [{
        operation: PlaylistOperation.DELETE,
        execution: 'IN_APP',
        browserPath: null,
      }],
    });
    const info = vi.spyOn(api, 'playlistDeleteInfo').mockResolvedValue({
      id: 7,
      name: 'Authoritative name',
      warning: 'Legacy English warning',
      effects: Object.values(PlaylistDeleteEffect),
    });
    const view = renderDock();

    await openAction(view, t('playlists.delete.action'));

    expect(info).toHaveBeenCalledWith(7);
    expect(await view.findByText(/Authoritative name/)).toBeTruthy();
    expect(view.queryByText('Legacy English warning')).toBeNull();
  });

  it('opens maintenance from management and reports a refreshed catalog with a failed guide', async () => {
    vi.spyOn(api, 'playlistCapabilities').mockResolvedValue({
      operations: [{
        operation: PlaylistOperation.REFRESH,
        execution: 'IN_APP',
        browserPath: null,
      }],
    });
    vi.spyOn(api, 'playlistSchedule').mockResolvedValue({
      schedule: { intervalHours: 12, guideIntervalHours: 12, preferredHour: 4 },
      lastRefreshedMs: 0, guideLastRefreshedMs: 0,
      nextRefreshMs: null, nextGuideMs: null, running: false, failed: false,
    });
    const legacy = vi.spyOn(api, 'refreshPlaylist');
    vi.spyOn(api, 'startRefreshJob').mockResolvedValue({
      id: 'job-1',
      status: 'SUCCEEDED',
      result: {
        playlist: {
          id: 7, name: 'Provider', mode: 'url', hasXtreamPanel: false, lastRefreshedMs: 123, channelCount: 12,
        },
        catalogChanged: true,
        epgStatus: 'FAILED',
      },
    });
    const view = renderDock();

    await openAction(view, t('playlists.maintenance'));
    expect(api.playlistSchedule).toHaveBeenCalledWith(7);
    fireEvent.click(await view.findByRole('button', { name: t('maintenance.refreshNow') }));

    await waitFor(() => {
      expect(document.querySelector('.toast.error .toast-text')?.textContent)
        .toBe(t('playlists.refreshedGuideFailed'));
    });
    expect(api.startRefreshJob).toHaveBeenCalledWith(7, true);
    expect(legacy).not.toHaveBeenCalled();
    expect(library.reload).toHaveBeenCalled();
  });

  it('gives non-administrators a manual refresh without reading the admin schedule', async () => {
    actor.role = 'USER';
    vi.spyOn(api, 'playlistCapabilities').mockResolvedValue({
      operations: [{ operation: PlaylistOperation.REFRESH, execution: 'IN_APP', browserPath: null }],
    });
    const schedule = vi.spyOn(api, 'playlistSchedule');
    const view = renderDock();

    await openAction(view, t('playlists.refresh'));

    expect(await view.findByRole('button', { name: t('maintenance.refreshNow') })).toBeTruthy();
    expect(view.queryByText(t('maintenance.schedule'))).toBeNull();
    expect(schedule).not.toHaveBeenCalled();
  });

  it('navigates browser-owned operations without calling their in-app endpoint', async () => {
    vi.spyOn(api, 'playlistCapabilities').mockResolvedValue({
      operations: [{
        operation: PlaylistOperation.DELETE,
        execution: 'BROWSER',
        browserPath: '/admin/playlists/7',
      }],
    });
    const info = vi.spyOn(api, 'playlistDeleteInfo');
    const view = renderDock();

    await openAction(view, t('playlists.delete.action'));
    await act(async () => {});

    expect(view.getByTestId('path').textContent).toBe('/admin/playlists/7');
    expect(info).not.toHaveBeenCalled();
  });

  it('localizes known deletion facts and distinguishes every EPG outcome', () => {
    languageSetting.set('fr');
    expect(playlistDeleteWarning({
      id: 7,
      name: 'Ma playlist',
      warning: 'English fallback',
      effects: Object.values(PlaylistDeleteEffect),
    })).toContain('seront supprimées');
    expect(playlistRefreshNotice({
      playlist: {} as never,
      catalogChanged: true,
      epgStatus: 'SUCCEEDED',
    }).message).toBe('Playlist et guide actualisés');
    expect(playlistRefreshNotice({
      playlist: {} as never,
      catalogChanged: true,
      epgStatus: 'NOT_CONFIGURED',
    }).message).toContain("aucun guide n'est configuré");
    expect(playlistRefreshNotice({
      playlist: {} as never,
      catalogChanged: true,
      epgStatus: 'FAILED',
    })).toEqual({
      message: "Playlist actualisée, mais l'actualisation du guide a échoué",
      tone: 'error',
    });
  });
});
