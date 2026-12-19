import { fireEvent, render, screen } from '@testing-library/react';
import { MemoryRouter } from 'react-router';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { api } from '../api';
import { languageSetting } from '../i18n';
import { prefs } from '../preferences';
import { SettingsScreen } from './SettingsScreen';

vi.mock('../auth/AuthProvider', () => ({
  useAuth: () => ({ user: { role: 'USER' } }),
}));

function openSettings(path = '/settings') {
  return render(<MemoryRouter initialEntries={[path]}><SettingsScreen /></MemoryRouter>);
}

describe('SettingsScreen', () => {
  afterEach(() => {
    languageSetting.set('auto');
    localStorage.removeItem('theme');
    document.documentElement.removeAttribute('data-theme');
    vi.restoreAllMocks();
  });

  it('uses the selected preview to apply the browser theme and switches language', () => {
    openSettings();
    const dark = screen.getByRole('button', { name: 'Dark' });
    fireEvent.click(dark);
    expect(dark.getAttribute('aria-pressed')).toBe('true');
    expect(document.documentElement.dataset.theme).toBe('dark');
    expect(prefs.theme).toBe('dark');
    fireEvent.click(screen.getByRole('button', { name: 'Language' }));
    fireEvent.click(screen.getByRole('option', { name: 'Français' }));
    expect(languageSetting.get()).toBe('fr');
    expect(screen.getByRole('link', { name: 'Apparence' }).getAttribute('aria-current')).toBe('page');
  });

  it('ignores a server-only section requested by a regular user and keeps playback reachable', () => {
    const settings = vi.spyOn(api, 'settings');
    openSettings('/settings?section=network');
    expect(screen.getByRole('link', { name: 'Appearance' }).getAttribute('aria-current')).toBe('page');
    expect(screen.queryByRole('link', { name: 'Network' })).toBeNull();
    expect(screen.queryByRole('link', { name: 'Downloads' })).toBeNull();
    expect(settings).not.toHaveBeenCalled();
    const playback = screen.getByRole('link', { name: 'Playback' });
    fireEvent.click(playback);
    expect(playback.getAttribute('aria-current')).toBe('page');
    expect(screen.getByRole('heading', { name: 'Playback' })).toBeTruthy();
  });
});
