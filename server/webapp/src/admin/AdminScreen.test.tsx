import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { MemoryRouter, useLocation, useNavigate } from 'react-router';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { ApiError } from '../api/http';
import { AdminUser, adminApi, ProviderTraffic } from './api';
import { AdminScreen } from './AdminScreen';
import { errorMessage as adminErrorMessage, trafficRates } from './format';

const capabilities = vi.fn();
vi.mock('../auth/AuthProvider', () => ({
  useAuth: () => ({
    capabilities: capabilities(),
    user: {
      id: 'admin-1',
      username: 'root',
      displayName: 'Root',
      role: 'ADMIN',
      authSessionId: 'session-1',
    },
  }),
}));

vi.mock('./api', () => ({
  adminApi: {
    users: vi.fn(),
    playlists: vi.fn(),
    playlistTemplate: vi.fn(),
    pendingOidc: vi.fn(),
    downloads: vi.fn(),
    createUser: vi.fn(),
    updateUser: vi.fn(),
    resetUser: vi.fn(),
    deleteUser: vi.fn(),
    setUserPlaylists: vi.fn(),
    sessions: vi.fn(),
    progress: vi.fn(),
    revokeSession: vi.fn(),
    deleteProgress: vi.fn(),
    cancelDownloadBlob: vi.fn(),
    providerTraffic: vi.fn(),
  },
}));

const signedInAccount: AdminUser = {
  id: 'admin-1',
  username: 'root',
  displayName: 'Root',
  status: 'ACTIVE',
  manualRole: 'ADMIN',
  effectiveRole: 'ADMIN',
  authMethods: ['password', 'totp'],
  playlistIds: [],
  settableStatuses: ['ACTIVE', 'DISABLED'],
  createdAtMs: 1,
  lastLoginAtMs: 2,
};

const trafficSample: ProviderTraffic = {
  sinceMs: Date.UTC(2026, 11, 20, 8),
  sampledAtMs: Date.UTC(2026, 11, 22, 8),
  activeStreams: 3,
  activeDownloads: 1,
  httpRequests: 1_200,
  httpBytes: 5 * 1024 ** 3,
  remuxStarts: 14,
  remuxRestarts: 2,
  relayReconnects: 5,
};

const settled = async () => { await act(async () => {}); };
function RouteMarker() {
  const { pathname, search } = useLocation();
  const navigate = useNavigate();
  return <><span data-testid="admin-route">{pathname + search}</span><button onClick={() => navigate(-1)}>Browser back</button><button onClick={() => navigate(1)}>Browser forward</button></>;
}
const renderAdmin = (entry = '/admin') => render(<MemoryRouter initialEntries={[entry]}><AdminScreen /><RouteMarker /></MemoryRouter>);

describe('AdminScreen', () => {
  beforeEach(() => {
    vi.mocked(adminApi.users).mockReset().mockResolvedValue([signedInAccount]);
    vi.mocked(adminApi.playlists).mockResolvedValue([]);
    vi.mocked(adminApi.playlistTemplate).mockReset().mockResolvedValue({ playlistIds: [] });
    vi.mocked(adminApi.pendingOidc).mockReset().mockResolvedValue([]);
    vi.mocked(adminApi.downloads).mockReset().mockResolvedValue([]);
    vi.mocked(adminApi.providerTraffic).mockReset().mockResolvedValue(trafficSample);
    vi.mocked(adminApi.updateUser).mockReset().mockResolvedValue(signedInAccount);
    vi.mocked(adminApi.sessions).mockReset().mockResolvedValue([]);
    vi.mocked(adminApi.progress).mockReset().mockResolvedValue([]);
    vi.mocked(adminApi.revokeSession).mockReset().mockResolvedValue(null);
    vi.mocked(adminApi.deleteProgress).mockReset().mockResolvedValue(null);
    capabilities.mockReturnValue({ passwordEnabled: true });
  });

  it('uses the shared session presentation with administrator-owned revocation', async () => {
    vi.mocked(adminApi.sessions).mockResolvedValue([{
      id: 'session-1', authMethod: 'PASSWORD', clientKind: 'BROWSER', deviceName: 'Office browser',
      createdAtMs: 1_700_000_000_000, lastSeenAtMs: 1_700_000_001_000,
      idleExpiresAtMs: 1_800_000_000_000, absoluteExpiresAtMs: 1_900_000_000_000,
    }]);
    renderAdmin('/admin?section=users&user=admin-1');
    await settled();
    fireEvent.click(screen.getByRole('button', { name: 'Sessions' }));
    await settled();
    expect(screen.getByRole('heading', { name: 'Office browser', level: 4 })).toBeTruthy();
    expect(screen.getByText('This session')).toBeTruthy();
    fireEvent.click(screen.getByRole('button', { name: 'Revoke' }));
    await settled();
    expect(adminApi.revokeSession).toHaveBeenCalledWith('admin-1', 'session-1');
    expect(screen.queryByRole('heading', { name: 'Office browser' })).toBeNull();
  });

  it('uses the shared progress presentation without exposing identifiers or changing the selected owner', async () => {
    vi.mocked(adminApi.progress).mockResolvedValue([{
      contentId: 'private-content', title: null, positionMs: 600_000, durationMs: 3_600_000, updatedMs: 1_700_000_000_000,
    }]);
    const view = renderAdmin('/admin?section=users&user=admin-1');
    await settled();
    fireEvent.click(screen.getByRole('button', { name: 'Progress' }));
    await settled();
    expect(screen.getByRole('heading', { name: 'Unavailable title', level: 4 })).toBeTruthy();
    expect(screen.getByText('10 min of 1h 00min')).toBeTruthy();
    expect(view.container.textContent).not.toContain('private-content');
    fireEvent.click(screen.getByRole('button', { name: 'Remove' }));
    await settled();
    expect(adminApi.deleteProgress).toHaveBeenCalledWith('admin-1', 'private-content');
    expect(screen.queryByRole('heading', { name: 'Unavailable title' })).toBeNull();
  });

  it('offers a retry instead of an endless spinner when a section fails', async () => {
    vi.mocked(adminApi.users)
      .mockRejectedValueOnce(new ApiError('Internal error', 500, 'internal_error'));
    const view = renderAdmin();
    await settled();

    expect(view.container.querySelector('.spinner')).toBeNull();
    expect(screen.getByText('The server could not complete this operation.')).toBeTruthy();

    fireEvent.click(screen.getByRole('button', { name: 'Retry' }));
    await settled();

    expect(screen.getByText('Root')).toBeTruthy();
  });

  it('does not offer to demote, disable or delete your own account', async () => {
    // The server refuses all three for the acting administrator; another administrator is
    // the way out. Offering them and explaining the refusal afterwards is worse.
    renderAdmin();
    await settled();

    fireEvent.click(screen.getByText('Root'));
    fireEvent.click(screen.getByRole('button', { name: 'Role' }));
    expect(screen.queryByRole('option', { name: 'User' })).toBeNull();
    fireEvent.keyDown(document, { key: 'Escape' });

    fireEvent.click(screen.getByRole('button', { name: 'Status' }));
    expect(screen.queryByRole('option', { name: 'Disabled' })).toBeNull();
    fireEvent.keyDown(document, { key: 'Escape' });

    expect(screen.queryByRole('button', { name: 'Delete user' })).toBeNull();
  });

  it('shows an identity-provider administrator as administrator without persisting the mapping', async () => {
    const mappedAdmin: AdminUser = {
      ...signedInAccount,
      id: 'mapped-1',
      username: 'mapped',
      displayName: 'Mapped Admin',
      manualRole: 'USER',
      effectiveRole: 'ADMIN',
    };
    vi.mocked(adminApi.users).mockResolvedValue([signedInAccount, mappedAdmin]);
    vi.mocked(adminApi.updateUser).mockResolvedValue(mappedAdmin);
    renderAdmin();
    await settled();

    fireEvent.click(screen.getByText('Mapped Admin'));
    const role = screen.getByRole('button', { name: 'Role' });
    expect(role.textContent).toContain('Administrator');
    fireEvent.click(role);
    expect(screen.queryByRole('option', { name: 'User' })).toBeNull();
    fireEvent.keyDown(document, { key: 'Escape' });

    fireEvent.click(screen.getByRole('button', { name: 'Save changes' }));
    await settled();
    expect(adminApi.updateUser).toHaveBeenCalledWith(
      'mapped-1',
      expect.not.objectContaining({ role: expect.anything() }),
    );
  });

  it('explains disabled local provisioning and hides actions the server will refuse', async () => {
    capabilities.mockReturnValue({ passwordEnabled: false });
    renderAdmin();
    await settled();

    const disclaimer = 'Local account provisioning is off on this server. Accounts come from the identity provider and appear under Pending SSO for administrator approval; passwords, activation links and credential resets are unavailable.';
    expect(screen.queryByRole('button', { name: 'Create user' })).toBeNull();
    expect(screen.getByText(disclaimer)).toBeTruthy();

    fireEvent.click(screen.getByText('Root'));

    expect(screen.queryByRole('button', { name: 'Reset password and MFA' })).toBeNull();
    expect(screen.getByText(disclaimer)).toBeTruthy();
  });

  it('keeps local provisioning actions unchanged when password authentication is on', async () => {
    renderAdmin();
    await settled();

    expect(screen.getByRole('button', { name: 'Create user' })).toBeTruthy();
    expect(screen.queryByText(/Local account provisioning is off/)).toBeNull();

    fireEvent.click(screen.getByText('Root'));

    expect(screen.getByRole('button', { name: 'Reset password and MFA' })).toBeTruthy();
    expect(screen.queryByText(/Local account provisioning is off/)).toBeNull();
  });

  it('maps local provisioning and password capability failures to admin copy', () => {
    expect(adminErrorMessage(new ApiError(
      'Provisioning disabled', 409, 'local_account_provisioning_disabled',
    ))).toBe(
      'Local account provisioning is off on this server. Approve the pending identity from the identity provider instead.',
    );
    expect(adminErrorMessage(new ApiError(
      'Password disabled', 400, 'password_auth_disabled', 'password',
    ))).toBe(
      'Password sign-in is off on this server, so this request cannot set a password.',
    );
  });

  it('offers only the statuses the server says an administrator may set', async () => {
    // Invited is set by creating or resetting an account; Pending is a legacy value nothing
    // assigns. Offering either produced a request the server rejects.
    vi.mocked(adminApi.users).mockResolvedValue([
      signedInAccount,
      { ...signedInAccount, id: 'user-9', username: 'other', displayName: 'Other',
        manualRole: 'USER', effectiveRole: 'USER' },
    ]);
    renderAdmin();
    await settled();

    fireEvent.click(screen.getByText('Other'));
    fireEvent.click(screen.getByRole('button', { name: 'Status' }));

    expect(screen.getByRole('option', { name: 'Active' })).toBeTruthy();
    expect(screen.getByRole('option', { name: 'Disabled' })).toBeTruthy();
    expect(screen.queryByRole('option', { name: 'Invited' })).toBeNull();
    expect(screen.queryByRole('option', { name: 'Pending' })).toBeNull();
  });

  it('still shows a lifecycle status the account currently sits in', async () => {
    vi.mocked(adminApi.users).mockResolvedValue([
      { ...signedInAccount, id: 'user-2', username: 'newcomer', displayName: 'Newcomer',
        status: 'INVITED', manualRole: 'USER', effectiveRole: 'USER' },
    ]);
    renderAdmin();
    await settled();

    fireEvent.click(screen.getByText('Newcomer'));
    fireEvent.click(screen.getByRole('button', { name: 'Status' }));

    // Present so the row is not misrepresented, alongside the two an admin may choose.
    expect(screen.getByRole('option', { name: 'Invited' })).toBeTruthy();
    expect(screen.getByRole('option', { name: 'Active' })).toBeTruthy();
  });

  it('creates an account with a password and asks for no activation link', async () => {
    vi.mocked(adminApi.createUser).mockResolvedValue({
      user: { ...signedInAccount, id: 'user-3', username: 'direct', displayName: 'Direct' },
      activationToken: null,
    });
    renderAdmin();
    await settled();

    fireEvent.click(screen.getByRole('button', { name: 'Create user' }));
    fireEvent.change(screen.getByLabelText('Username'), { target: { value: 'direct' } });
    fireEvent.change(screen.getByLabelText('Password'), { target: { value: 'a long enough one' } });
    fireEvent.click(screen.getByRole('button', { name: 'Create' }));
    await settled();

    expect(adminApi.createUser).toHaveBeenCalledWith(
      expect.objectContaining({ username: 'direct', password: 'a long enough one' }),
    );
    // Nothing to hand over, so no one-time token dialog.
    expect(screen.queryByText(/one-time/i)).toBeNull();
  });

  it('refreshes an incomplete user list after account creation without losing existing accounts', async () => {
    const created = { ...signedInAccount, id: 'new-user', username: 'direct', displayName: 'Direct' };
    let finishInitial!: (users: AdminUser[]) => void;
    vi.mocked(adminApi.users)
      .mockReturnValueOnce(new Promise((resolve) => { finishInitial = resolve; }))
      .mockResolvedValueOnce([signedInAccount, created]);
    vi.mocked(adminApi.createUser).mockResolvedValue({ user: created, activationToken: null });
    renderAdmin();
    await settled();
    fireEvent.click(screen.getByRole('button', { name: 'Create user' }));
    fireEvent.change(screen.getByLabelText('Username'), { target: { value: 'direct' } });
    fireEvent.change(screen.getByLabelText('Password'), { target: { value: 'a long enough one' } });
    fireEvent.click(screen.getByRole('button', { name: 'Create' }));
    await settled();
    expect(screen.getByText('Root')).toBeTruthy();
    expect(screen.getByText('Direct')).toBeTruthy();
    await act(async () => finishInitial([signedInAccount]));
    expect(screen.getByText('Direct')).toBeTruthy();
  });

  it('keeps the one-time setup link when refreshing the row fails', async () => {
    vi.mocked(adminApi.resetUser).mockResolvedValue({ setupToken: 'setup-token' });
    renderAdmin();
    await settled();

    fireEvent.click(screen.getByText('Root'));
    fireEvent.click(screen.getByRole('button', { name: 'Reset password and MFA' }));
    vi.mocked(adminApi.users).mockRejectedValue(new ApiError('offline', 0, 'network'));
    fireEvent.click(
      within(screen.getByRole('dialog')).getByRole('button', { name: 'Reset password and MFA' }),
    );
    await settled();

    expect(screen.getByText(/#token=setup-token$/)).toBeTruthy();
  });

  it('marks the signed-in administrator and shows every playlist for admins', async () => {
    renderAdmin();
    await settled();

    expect(screen.getByText('You')).toBeTruthy();
    expect(screen.getByText('@root')).toBeTruthy();
    expect(screen.getByText('All playlists')).toBeTruthy();
  });

  it('loads unrelated server collections only when their administration section opens', async () => {
    renderAdmin();
    await settled();
    expect(adminApi.playlistTemplate).not.toHaveBeenCalled();
    expect(adminApi.pendingOidc).not.toHaveBeenCalled();
    expect(adminApi.downloads).not.toHaveBeenCalled();
    expect(adminApi.providerTraffic).not.toHaveBeenCalled();

    fireEvent.click(screen.getByRole('link', { name: 'Shared downloads' }));
    await settled();
    expect(adminApi.downloads).toHaveBeenCalledTimes(1);
    expect(adminApi.playlistTemplate).not.toHaveBeenCalled();
    expect(adminApi.pendingOidc).not.toHaveBeenCalled();
  });

  it('keeps the last useful account list when refresh fails and retries in place', async () => {
    renderAdmin();
    await settled();
    vi.mocked(adminApi.users).mockRejectedValueOnce(new ApiError('offline', 500, 'internal_error'));
    fireEvent.click(screen.getByRole('button', { name: 'Refresh' }));
    await settled();
    expect(screen.getByText('Root')).toBeTruthy();
    expect(screen.getByRole('button', { name: 'Retry' })).toBeTruthy();
    fireEvent.click(screen.getByRole('button', { name: 'Retry' }));
    await settled();
    expect(screen.queryByRole('button', { name: 'Retry' })).toBeNull();
    expect(screen.getByText('Root')).toBeTruthy();
  });

  it('keeps account details in the administration workspace and does not mistake pending playlists for no access', async () => {
    let finishPlaylists!: (value: Awaited<ReturnType<typeof adminApi.playlists>>) => void;
    vi.mocked(adminApi.playlists).mockReturnValue(new Promise((resolve) => { finishPlaylists = resolve; }));
    renderAdmin();
    await settled();
    fireEvent.click(screen.getByText('Root'));
    expect(screen.getByRole('navigation', { name: 'Administration' })).toBeTruthy();
    expect(screen.getByRole('button', { name: 'Back to users' })).toBeTruthy();
    fireEvent.click(screen.getByRole('button', { name: 'Playlists' }));
    expect(screen.queryByText('No playlists are configured.')).toBeNull();
    expect((screen.getByRole('button', { name: 'Save playlist access' }) as HTMLButtonElement).disabled).toBe(true);
    await act(async () => { finishPlaylists([]); });
    expect(screen.getByText('No playlists are configured.')).toBeTruthy();
  });

  it('names the account in a destructive confirmation', async () => {
    vi.mocked(adminApi.users).mockResolvedValue([
      signedInAccount,
      { ...signedInAccount, id: 'other', username: 'marie', displayName: 'Marie', effectiveRole: 'USER', manualRole: 'USER' },
    ]);
    renderAdmin();
    await settled();
    fireEvent.click(screen.getByText('Marie'));
    fireEvent.click(screen.getByRole('button', { name: 'Delete user' }));
    expect(screen.getByRole('dialog', { name: 'Delete Marie permanently?' })).toBeTruthy();
  });

  it('returns to the same account search and keyboard position after opening details', async () => {
    renderAdmin();
    await settled();
    const search = screen.getByPlaceholderText('Search users') as HTMLInputElement;
    fireEvent.change(search, { target: { value: 'root' } });
    const opener = screen.getByRole('button', { name: /Root.*@root/ });
    opener.focus();
    fireEvent.click(opener);
    fireEvent.click(screen.getByRole('button', { name: 'Back to users' }));
    expect((screen.getByPlaceholderText('Search users') as HTMLInputElement).value).toBe('root');
    await waitFor(() => expect(document.activeElement).toBe(opener));
  });

  it('describes shared download cancellation with titles and account names instead of internal IDs', async () => {
    vi.mocked(adminApi.downloads).mockResolvedValue([{
      userId: 'admin-1', userDownloadId: 'request-secret', blobId: 'blob-secret', contentId: 'content-secret',
      title: 'Evening cinema', status: 'RUNNING', active: true, suspended: false, totalBytes: 1000, downloadedBytes: 500,
    }]);
    renderAdmin();
    await settled();
    fireEvent.click(screen.getByRole('link', { name: 'Shared downloads' }));
    await settled();
    fireEvent.click(screen.getByRole('button', { name: 'Cancel download' }));
    const dialog = screen.getByRole('dialog');
    expect(dialog.textContent).toContain('Evening cinema');
    expect(dialog.textContent).toContain('Root');
    expect(dialog.textContent).not.toContain('admin-1');
    expect(dialog.textContent).not.toContain('blob-secret');
  });

  it('uses visible section links with deep links and browser history', async () => {
    renderAdmin('/admin?section=downloads');
    await settled();
    expect(screen.getByRole('link', { name: 'Shared downloads' }).getAttribute('aria-current')).toBe('page');
    expect(screen.queryByRole('combobox')).toBeNull();
    fireEvent.click(screen.getByRole('link', { name: 'Default playlists' }));
    await settled();
    expect(screen.getByTestId('admin-route').textContent).toBe('/admin?section=template');
    expect(screen.getByRole('link', { name: 'Default playlists' }).getAttribute('aria-current')).toBe('page');
    fireEvent.click(screen.getByRole('button', { name: 'Browser back' }));
    await settled();
    expect(screen.getByRole('link', { name: 'Shared downloads' }).getAttribute('aria-current')).toBe('page');
    fireEvent.click(screen.getByRole('button', { name: 'Browser forward' }));
    await settled();
    expect(screen.getByRole('link', { name: 'Default playlists' }).getAttribute('aria-current')).toBe('page');
  });

  it('preserves the account search while visiting another administration section', async () => {
    renderAdmin();
    await settled();
    fireEvent.change(screen.getByPlaceholderText('Search users'), { target: { value: 'root' } });
    fireEvent.click(screen.getByRole('link', { name: 'Shared downloads' }));
    await settled();
    fireEvent.click(screen.getByRole('link', { name: 'Users' }));
    await settled();
    expect((screen.getByPlaceholderText('Search users') as HTMLInputElement).value).toBe('root');
  });

  it('shows provider traffic by scope and derives rates only from refreshes the administrator asks for', async () => {
    renderAdmin('/admin?section=traffic');
    await settled();
    expect(screen.getByRole('link', { name: 'Provider traffic' }).getAttribute('aria-current')).toBe('page');
    expect(adminApi.providerTraffic).toHaveBeenCalledTimes(1);
    const stat = (label: string) => screen.getByText(label, { selector: 'dt' }).parentElement!.textContent;
    expect(stat('Streams')).toContain('3');
    expect(stat('Downloads')).toContain('1');
    expect(stat('Requests')).toContain('1,200');
    expect(stat('Received')).toContain('5.0 GB');
    expect(stat('FFmpeg launches')).toContain('2 after a seek or retry');
    expect(stat('Live relay reconnects')).toContain('5');
    expect(screen.getByText(/excludes FFmpeg and ffprobe reads, third-party metadata and posters/)).toBeTruthy();
    expect(screen.getByText('Refresh again to see rates.')).toBeTruthy();

    vi.mocked(adminApi.providerTraffic).mockResolvedValueOnce({
      ...trafficSample,
      sampledAtMs: trafficSample.sampledAtMs + 60_000,
      httpRequests: trafficSample.httpRequests + 30,
      httpBytes: trafficSample.httpBytes + 6_144_000,
    });
    fireEvent.click(screen.getByRole('button', { name: 'Refresh' }));
    await settled();
    expect(adminApi.providerTraffic).toHaveBeenCalledTimes(2);
    expect(stat('Requests')).toContain('30 per minute');
    expect(stat('Received')).toContain('100.0 KB/s');
    expect(screen.getByText('Average rates over 60 seconds, between your last two samples.')).toBeTruthy();
  });

  it('keeps the last traffic sample when a refresh fails and retries in place', async () => {
    renderAdmin('/admin?section=traffic');
    await settled();
    vi.mocked(adminApi.providerTraffic).mockRejectedValueOnce(new ApiError('offline', 500, 'internal_error'));
    fireEvent.click(screen.getByRole('button', { name: 'Refresh' }));
    await settled();
    expect(screen.getByText('Streams')).toBeTruthy();
    fireEvent.click(screen.getByRole('button', { name: 'Retry' }));
    await settled();
    expect(screen.queryByRole('button', { name: 'Retry' })).toBeNull();
    expect(adminApi.providerTraffic).toHaveBeenCalledTimes(3);
  });

  it('computes no traffic rate across a server restart or a counter that went backwards', () => {
    const later = { ...trafficSample, sampledAtMs: trafficSample.sampledAtMs + 1_000 };
    expect(trafficRates(null, later)).toBeNull();
    expect(trafficRates(trafficSample, { ...later, sinceMs: later.sinceMs + 1 })).toBeNull();
    expect(trafficRates(trafficSample, { ...later, httpBytes: 0 })).toBeNull();
    expect(trafficRates(later, trafficSample)).toBeNull();
    expect(trafficRates(trafficSample, { ...later, httpRequests: later.httpRequests + 2 }))
      .toEqual({ elapsedMs: 1_000, requestsPerMinute: 120, bytesPerSecond: 0 });
  });
});
