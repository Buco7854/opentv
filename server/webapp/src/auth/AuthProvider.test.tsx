import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { ACCESS_TOKEN_STORAGE_KEY, ApiError, proxyCookiesEnabled, TRANSPORT_STATUS } from '../api/http';
import { authApi } from './api';
import {
  AuthProvider, AuthReturnHandler, RequireAuth, useAuth,
} from './AuthProvider';
import { AuthCapabilities, CurrentUser } from './types';
import { AccountSessionsSection } from './AccountWorkspace';
import { hasOfflineVideos, setOfflineOwner } from '../offline/storage';

vi.mock('../offline/storage', () => ({
  hasOfflineVideos: vi.fn(), setOfflineOwner: vi.fn(),
}));
vi.mock('../offline/OfflineLibrary', () => ({
  OfflineLibrary: ({ onRetry }: { onRetry: () => void }) =>
    <button onClick={onRetry}>Retry from local player</button>,
}));

vi.mock('./api', () => ({
  authApi: { capabilities: vi.fn(), me: vi.fn(), sessions: vi.fn(), logout: vi.fn() },
}));

const capabilities = (overrides: Partial<AuthCapabilities> = {}): AuthCapabilities => ({
  passwordEnabled: true,
  oidcEnabled: false,
  bootstrapRequired: false,
  webAuthnRpId: 'localhost',
  oidcStartUrl: null,
  passkeyLoginEnabled: false,
  deviceLinkEnabled: false,
  ...overrides,
});

const signedOut = () => Object.assign(new ApiError('Unauthorized', 401), { status: 401 });

const offline = () => new ApiError('offline', TRANSPORT_STATUS, 'network');

const currentUser = (overrides: Partial<CurrentUser> = {}): CurrentUser => ({
  id: 'user-1',
  username: 'alex',
  displayName: 'Alex Moreau',
  role: 'USER',
  authMethod: 'PASSWORD',
  hasPassword: true,
  authSessionId: 'session-1',
  clientKind: 'BROWSER',
  playlistIds: [],
  ...overrides,
});

function Probe() {
  const { refresh, user } = useAuth();
  return (
    <button onClick={() => void refresh()}>{user?.username ?? 'nobody'}</button>
  );
}

function renderApp() {
  return render(
    <MemoryRouter initialEntries={['/downloads']}>
      <AuthProvider>
        <AuthReturnHandler />
        <Routes>
          <Route path="/login" element={<p>login screen</p>} />
          <Route path="/setup" element={<p>setup screen</p>} />
          <Route path="*" element={<RequireAuth><Probe /></RequireAuth>} />
        </Routes>
      </AuthProvider>
    </MemoryRouter>,
  );
}

describe('RequireAuth', () => {
  beforeEach(() => {
    vi.mocked(hasOfflineVideos).mockReset().mockReturnValue(false);
    vi.mocked(setOfflineOwner).mockClear();
    localStorage.clear();
    sessionStorage.clear();
    window.history.replaceState(null, '', '/');
    vi.mocked(authApi.me).mockReset().mockRejectedValue(signedOut());
  });

  it.each(['capabilities', 'me'] as const)('opens saved videos on a cold network failure at %s and can reconnect', async (endpoint) => {
    localStorage.setItem(ACCESS_TOKEN_STORAGE_KEY, 'saved-session');
    vi.mocked(hasOfflineVideos).mockReturnValue(true);
    vi.mocked(authApi.capabilities).mockReset().mockResolvedValue(capabilities());
    vi.mocked(authApi.me).mockResolvedValue(currentUser());
    vi.mocked(authApi[endpoint]).mockRejectedValueOnce(offline());
    renderApp();

    const retry = await screen.findByRole('button', { name: 'Retry from local player' });
    expect(screen.queryByText('alex')).toBeNull();
    expect(setOfflineOwner).not.toHaveBeenCalled();
    fireEvent.click(retry);
    expect(await screen.findByText('alex')).toBeTruthy();
    expect(setOfflineOwner).toHaveBeenCalledWith('user-1');
  });

  it('launches saved videos immediately in airplane mode and allows an explicit reconnect', async () => {
    const online = vi.spyOn(navigator, 'onLine', 'get').mockReturnValue(false);
    try {
      localStorage.setItem(ACCESS_TOKEN_STORAGE_KEY, 'saved-session');
      vi.mocked(hasOfflineVideos).mockReturnValue(true);
      vi.mocked(authApi.capabilities).mockReset().mockResolvedValue(capabilities());
      vi.mocked(authApi.me).mockResolvedValue(currentUser());
      renderApp();
      const retry = await screen.findByRole('button', { name: 'Retry from local player' });
      expect(authApi.capabilities).not.toHaveBeenCalled();
      expect(authApi.me).not.toHaveBeenCalled();
      fireEvent.click(retry);
      expect(await screen.findByText('alex')).toBeTruthy();
    } finally {
      online.mockRestore();
    }
  });

  it('clears local access when the server rejects the saved session', async () => {
    localStorage.setItem(ACCESS_TOKEN_STORAGE_KEY, 'expired');
    vi.mocked(hasOfflineVideos).mockReturnValue(true);
    vi.mocked(authApi.capabilities).mockReset().mockResolvedValue(capabilities());
    renderApp();
    expect(await screen.findByText('login screen')).toBeTruthy();
    expect(setOfflineOwner).toHaveBeenCalledWith(null);
    expect(screen.queryByText('Retry from local player')).toBeNull();
  });

  it('offers an explicit proxy cookie retry on 419 and keeps the existing bearer', async () => {
    vi.mocked(hasOfflineVideos).mockReturnValue(true);
    localStorage.setItem(ACCESS_TOKEN_STORAGE_KEY, 'existing');
    vi.mocked(authApi.capabilities).mockReset()
      .mockRejectedValueOnce(new ApiError('HTTP 419', 419))
      .mockResolvedValue(capabilities());
    vi.mocked(authApi.me).mockResolvedValue(currentUser());
    renderApp();
    const retry = await screen.findByRole('button', { name: 'Retry with site cookies' });
    expect(proxyCookiesEnabled()).toBe(false);
    expect(authApi.capabilities).toHaveBeenCalledOnce();
    expect(authApi.me).not.toHaveBeenCalled();
    fireEvent.click(retry);
    expect(await screen.findByRole('button', { name: 'alex' })).toBeTruthy();
    expect(proxyCookiesEnabled()).toBe(true);
    expect(localStorage.getItem(ACCESS_TOKEN_STORAGE_KEY)).toBe('existing');
  });

  it('lets the viewer undo the opt-in when the proxy still rejects /auth/me', async () => {
    vi.mocked(authApi.capabilities).mockResolvedValue(capabilities());
    vi.mocked(authApi.me).mockRejectedValue(new ApiError('HTTP 419', 419));
    renderApp();
    fireEvent.click(await screen.findByRole('button', { name: 'Retry with site cookies' }));
    fireEvent.click(await screen.findByRole('button', { name: 'Retry without site cookies' }));
    expect(await screen.findByRole('button', { name: 'Retry with site cookies' })).toBeTruthy();
    expect(proxyCookiesEnabled()).toBe(false);
  });

  it('consumes an OIDC fragment and persists its bearer token before refreshing the user', async () => {
    const handoff = 'expected-handoff-correlation-value';
    sessionStorage.setItem(
      'auth.oidcPendingAt',
      JSON.stringify({ handoff, startedAt: Date.now() }),
    );
    window.history.replaceState(null, '', `/#session=returned-token&handoff=${handoff}`);
    vi.mocked(authApi.capabilities).mockResolvedValue(capabilities());
    vi.mocked(authApi.me).mockResolvedValue(currentUser());

    renderApp();

    expect(await screen.findByRole('button', { name: 'alex' })).toBeTruthy();
    expect(localStorage.getItem('opentv.accessToken')).toBe('returned-token');
    expect(window.location.hash).toBe('');
  });

  it('rejects an unsolicited session fragment instead of fixing the browser to another account', async () => {
    window.history.replaceState(null, '', '/#session=attacker-session');
    vi.mocked(authApi.capabilities).mockResolvedValue(capabilities());
    vi.mocked(authApi.me).mockImplementation(() => (
      localStorage.getItem('opentv.accessToken')
        ? Promise.resolve(currentUser())
        : Promise.reject(signedOut())
    ));

    renderApp();

    expect(await screen.findByText('login screen')).toBeTruthy();
    expect(localStorage.getItem('opentv.accessToken')).toBeNull();
    expect(window.location.hash).toBe('');
  });

  it('rejects a session fragment that does not match the OIDC flow started by this tab', async () => {
    sessionStorage.setItem(
      'auth.oidcPendingAt',
      JSON.stringify({ handoff: 'expected-handoff', startedAt: Date.now() }),
    );
    window.history.replaceState(
      null,
      '',
      '/#session=attacker-session&handoff=attacker-handoff',
    );
    vi.mocked(authApi.capabilities).mockResolvedValue(capabilities());
    vi.mocked(authApi.me).mockImplementation(() => (
      localStorage.getItem('opentv.accessToken')
        ? Promise.resolve(currentUser())
        : Promise.reject(signedOut())
    ));

    renderApp();

    expect(await screen.findByText('login screen')).toBeTruthy();
    expect(localStorage.getItem('opentv.accessToken')).toBeNull();
    expect(window.location.hash).toBe('');
  });

  it('sends a signed-out visitor to the sign-in screen', async () => {
    vi.mocked(authApi.capabilities).mockResolvedValue(capabilities());
    renderApp();
    expect(await screen.findByText('login screen')).toBeTruthy();
  });

  it('retains the signed-in account and confirmation when all-device logout fails, then retries', async () => {
    localStorage.setItem(ACCESS_TOKEN_STORAGE_KEY, 'keep-until-server-success');
    vi.mocked(authApi.capabilities).mockResolvedValue(capabilities());
    vi.mocked(authApi.me).mockResolvedValue(currentUser());
    vi.mocked(authApi.sessions).mockResolvedValue([{
      id: 'session-1', authMethod: 'PASSWORD', clientKind: 'BROWSER', deviceName: 'This browser',
      createdAtMs: 1_700_000_000_000, lastSeenAtMs: 1_700_000_000_000,
      idleExpiresAtMs: 1_800_000_000_000, absoluteExpiresAtMs: 1_900_000_000_000,
    }]);
    vi.mocked(authApi.logout).mockReset()
      .mockRejectedValueOnce(new ApiError('server unavailable', 500, 'internal_error'))
      .mockResolvedValue(null);
    render(<MemoryRouter initialEntries={['/security/sessions']}><AuthProvider><Routes>
      <Route path="/security/sessions" element={<RequireAuth><AccountSessionsSection /></RequireAuth>} />
      <Route path="/login" element={<p>login screen</p>} />
    </Routes></AuthProvider></MemoryRouter>);
    fireEvent.click(await screen.findByRole('button', { name: 'Sign out everywhere' }));
    fireEvent.click(within(screen.getByRole('dialog')).getByRole('button', { name: 'Sign out everywhere' }));
    expect(await within(screen.getByRole('dialog')).findByRole('alert')).toBeTruthy();
    expect(screen.queryByText('login screen')).toBeNull();
    expect(localStorage.getItem(ACCESS_TOKEN_STORAGE_KEY)).toBe('keep-until-server-success');
    expect(screen.getByText('This session')).toBeTruthy();
    fireEvent.click(within(screen.getByRole('dialog')).getByRole('button', { name: 'Sign out everywhere' }));
    expect(await screen.findByText('login screen')).toBeTruthy();
    expect(authApi.logout).toHaveBeenNthCalledWith(1, true);
    expect(authApi.logout).toHaveBeenNthCalledWith(2, true);
    expect(localStorage.getItem(ACCESS_TOKEN_STORAGE_KEY)).toBeNull();
  });

  it('still lands on sign-in while the server has no administrator', async () => {
    // Setup is offered from there. Redirecting to it took away single sign-on, which is
    // how an OIDC-first server is meant to be entered.
    vi.mocked(authApi.capabilities).mockResolvedValue(capabilities({ bootstrapRequired: true }));
    renderApp();
    expect(await screen.findByText('login screen')).toBeTruthy();
    expect(screen.queryByText('setup screen')).toBeNull();
  });

  it('keeps a signed-in viewer signed in when the connection drops', async () => {
    vi.mocked(authApi.capabilities).mockResolvedValue(capabilities());
    vi.mocked(authApi.me)
      .mockResolvedValueOnce(currentUser())
      .mockRejectedValue(offline());
    renderApp();

    const probe = await screen.findByRole('button', { name: 'alex' });
    fireEvent.click(probe);

    await waitFor(() => expect(vi.mocked(authApi.me).mock.calls.length).toBe(2));
    expect(screen.getByRole('button', { name: 'alex' })).toBeTruthy();
    expect(screen.queryByText('login screen')).toBeNull();
  });

  it('keeps the bearer available for retry after a temporary current-user server error', async () => {
    localStorage.setItem('opentv.accessToken', 'still-valid-session');
    vi.mocked(authApi.capabilities).mockResolvedValue(capabilities());
    vi.mocked(authApi.me).mockRejectedValue(new ApiError('temporary failure', 503));

    renderApp();

    expect(await screen.findByRole('button', { name: 'Retry' })).toBeTruthy();
    expect(localStorage.getItem('opentv.accessToken')).toBe('still-valid-session');
  });

  it('keeps a non-OIDC session usable when session storage is unavailable', async () => {
    vi.mocked(authApi.capabilities).mockResolvedValue(capabilities());
    vi.mocked(authApi.me).mockResolvedValue(currentUser());
    const get = vi.spyOn(Storage.prototype, 'getItem')
      .mockImplementation(() => { throw new DOMException('blocked', 'SecurityError'); });
    try {
      renderApp();
      expect(await screen.findByRole('button', { name: 'alex' })).toBeTruthy();
    } finally {
      get.mockRestore();
    }
  });

  it('signs out immediately when another tab removes the bearer', async () => {
    localStorage.setItem(ACCESS_TOKEN_STORAGE_KEY, 'shared-session');
    vi.mocked(authApi.capabilities).mockResolvedValue(capabilities());
    vi.mocked(authApi.me).mockResolvedValue(currentUser());
    renderApp();
    expect(await screen.findByRole('button', { name: 'alex' })).toBeTruthy();

    localStorage.removeItem(ACCESS_TOKEN_STORAGE_KEY);
    window.dispatchEvent(new StorageEvent('storage', {
      key: ACCESS_TOKEN_STORAGE_KEY,
      oldValue: 'shared-session',
      newValue: null,
      storageArea: localStorage,
    }));

    expect(await screen.findByText('login screen')).toBeTruthy();
  });

  it('signs out when another tab clears all local storage', async () => {
    localStorage.setItem(ACCESS_TOKEN_STORAGE_KEY, 'shared-session');
    vi.mocked(authApi.capabilities).mockResolvedValue(capabilities());
    vi.mocked(authApi.me).mockResolvedValue(currentUser());
    renderApp();
    expect(await screen.findByRole('button', { name: 'alex' })).toBeTruthy();

    localStorage.clear();
    window.dispatchEvent(new StorageEvent('storage', {
      key: null,
      oldValue: null,
      newValue: null,
      storageArea: localStorage,
    }));

    expect(await screen.findByText('login screen')).toBeTruthy();
  });

  it('adopts another tab replacement bearer without an older refresh erasing it', async () => {
    localStorage.setItem(ACCESS_TOKEN_STORAGE_KEY, 'old-session');
    let rejectOld!: (cause: unknown) => void;
    const oldRefresh = new Promise<CurrentUser>((_resolve, reject) => { rejectOld = reject; });
    vi.mocked(authApi.capabilities).mockResolvedValue(capabilities());
    vi.mocked(authApi.me)
      .mockResolvedValueOnce(currentUser())
      .mockReturnValueOnce(oldRefresh)
      .mockResolvedValueOnce(currentUser({ id: 'user-2', username: 'sam', displayName: 'Sam' }));
    renderApp();

    fireEvent.click(await screen.findByRole('button', { name: 'alex' }));
    await waitFor(() => expect(authApi.me).toHaveBeenCalledTimes(2));
    localStorage.setItem(ACCESS_TOKEN_STORAGE_KEY, 'replacement-session');
    window.dispatchEvent(new StorageEvent('storage', {
      key: ACCESS_TOKEN_STORAGE_KEY,
      oldValue: 'old-session',
      newValue: 'replacement-session',
      storageArea: localStorage,
    }));

    expect(await screen.findByRole('button', { name: 'sam' })).toBeTruthy();
    rejectOld(signedOut());
    await Promise.resolve();

    expect(screen.getByRole('button', { name: 'sam' })).toBeTruthy();
    expect(localStorage.getItem(ACCESS_TOKEN_STORAGE_KEY)).toBe('replacement-session');
  });

  it('recovers from an unreachable capabilities endpoint on retry', async () => {
    vi.mocked(authApi.capabilities)
      .mockRejectedValueOnce(new Error('offline'))
      .mockResolvedValue(capabilities());
    renderApp();

    const retry = await screen.findByRole('button');
    retry.click();
    await waitFor(() => expect(screen.getByText('login screen')).toBeTruthy());
  });
});
