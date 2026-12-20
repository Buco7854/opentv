// Labeled library navigation: side rail on desktop, bottom bar on touch screens.

import { useCallback, useEffect, useState } from 'react';
import { useLocation, useNavigate } from 'react-router';
import { ChannelKind, DownloadStatus } from '../api';
import { useDownloads } from '../hooks';
import { t } from '../i18n';
import { useLibrary } from '../library';
import { prefs } from '../preferences';
import { BrandMark, Icon, IconName } from './Icons';
import { prefetchScreen, ScreenName } from '../prefetch';
import { PlaylistChooser } from './PlaylistChooser';
import { Dialog, IconBtn } from './Primitives';
import { useAuth } from '../auth/AuthProvider';

function DockButton({ icon, label, active, disabled, dot, prefetch, onClick }: {
  icon: IconName;
  label: string;
  active?: boolean;
  disabled?: boolean;
  dot?: 'accent' | 'good';
  /** Screen this button leads to, fetched on pointer down rather than on click. */
  prefetch?: ScreenName;
  onClick: () => void;
}) {
  return (
    <button
      className={`dock-btn${active ? ' active' : ''}`}
      aria-label={label}
      title={label}
      disabled={disabled}
      aria-current={active ? 'page' : undefined}
      onPointerDown={prefetch ? () => prefetchScreen(prefetch) : undefined}
      onClick={onClick}
    >
      <Icon name={icon} />
      <span className="dock-label">{label}</span>
      {dot && <span className={`dot${dot === 'good' ? ' good' : ''}`} />}
    </button>
  );
}

export function Dock() {
  const navigate = useNavigate();
  const { user, logout } = useAuth();
  const { pathname, search } = useLocation();
  const { playlists, playlistPanelOpen: choosingPlaylist, setPlaylistPanelOpen: setChoosingPlaylist } = useLibrary();
  // The fullscreen player covers the dock; don't keep polling downloads underneath it.
  const downloads = useDownloads(!pathname.startsWith('/watch'));
  const downloading = downloads.list.some(d => d.active &&
    (d.status === DownloadStatus.QUEUED || d.status === DownloadStatus.RUNNING));

  // Active playlist: a valid URL id, else a valid last-used id, else first.
  const urlId = pathname.match(/^\/(?:browse|search|account|series|xseries)\/(\d+)/)?.[1];
  const requestedId = urlId ? Number(urlId) : null;
  const active = playlists?.find((playlist) => playlist.id === requestedId)?.id
    ?? playlists?.find((playlist) => playlist.id === prefs.activePlaylist)?.id
    ?? playlists?.[0]?.id
    ?? null;
  useEffect(() => {
    if (playlists !== null && prefs.activePlaylist !== active) prefs.activePlaylist = active;
  }, [active, playlists]);

  const inBrowse = pathname.startsWith('/browse/');
  const [moreOpen, setMoreOpen] = useState(false);
  const closeChooser = useCallback(() => setChoosingPlaylist(false), [setChoosingPlaylist]);

  // Existing Android versions open this handoff, including for an empty library.
  useEffect(() => {
    const params = new URLSearchParams(search);
    if (params.get('manage') !== 'playlist') return;
    params.delete('manage');
    setChoosingPlaylist(true);
    navigate({ pathname, search: params.toString() }, { replace: true });
  }, [navigate, pathname, search, setChoosingPlaylist]);

  const closeMore = useCallback(() => setMoreOpen(false), []);
  const go = (to: string) => {
    closeMore();
    navigate(to);
  };
  const displayName = user?.displayName || user?.username || 'OpenTV';
  const actions = <>
    <DockButton icon="settings" prefetch="settings" label={t('nav.settings')}
      active={pathname === '/settings'} onClick={() => go('/settings')} />
    <DockButton icon="download" prefetch="downloads" label={t('nav.downloads')}
      active={pathname === '/downloads'} dot={downloading ? 'good' : undefined} onClick={() => go('/downloads')} />
    {user?.role === 'ADMIN' && <>
      <DockButton icon="users" label={t('nav.administration')}
        active={pathname === '/admin'} onClick={() => go('/admin')} />
      <DockButton icon="activity" label={t('nav.activity')}
        active={pathname === '/sessions'} onClick={() => go('/sessions')} />
    </>}
  </>;
  const account = <button type="button" className="rail-account" onClick={() => go('/security')}
    aria-current={pathname === '/security' ? 'page' : undefined}>
    <span aria-hidden="true">{displayName.trim().slice(0, 1).toUpperCase()}</span>
    <div><strong>{displayName}</strong><small>{t('nav.security')}</small></div>
    <Icon name="chevron" />
  </button>;

  return (
    <>
      <header className={pathname === '/' ? 'library-masthead at-home' : 'library-masthead'}>
        <button className="library-brand" aria-label={`OpenTV · ${t('nav.home')}`} onClick={() => navigate('/')}>
          <BrandMark /><span>OpenTV</span>
        </button>
        <button className="library-switcher" aria-label={t('playlists.choose')}
                aria-haspopup="dialog" aria-expanded={choosingPlaylist}
                onClick={() => setChoosingPlaylist(true)}>
          <Icon name="playlist" />
          <span className="library-switcher-label">
            <strong>{playlists?.find((playlist) => playlist.id === active)?.name ?? t('nav.playlists')}</strong></span>
          <Icon name="expandMore" />
        </button>
        <nav className="dock" aria-label={t('nav.navigation')}>
          <DockButton icon="home" label={t('nav.home')} active={pathname === '/'} onClick={() => navigate('/')} />
          <DockButton prefetch="browse" icon="grid" label={t('nav.browse')} disabled={!active}
                      active={inBrowse} onClick={() => navigate(`/browse/${active}`)} />
          <DockButton prefetch="favorites" icon="favoriteBorder" label={t('nav.favorites')}
                      active={pathname === '/favorites'} onClick={() => navigate('/favorites')} />
          <DockButton prefetch="search" icon="search" label={t('nav.search')} disabled={!active}
                      active={pathname.startsWith('/search/')} onClick={() => navigate(`/search/${active}`)} />
          <button className={`dock-btn library-menu${/^\/(admin|security|sessions|settings|downloads)(\/|$)/.test(pathname) ? ' active' : ''}`}
            aria-label={t('nav.more')} aria-haspopup="dialog" aria-expanded={moreOpen} onClick={() => setMoreOpen(true)}>
            <Icon name="more" />
            <span className="dock-label">{t('nav.more')}</span>
            {downloading && <span className="dot good" />}
          </button>
        </nav>
        <div className="rail-shortcuts">
          <div className="rail-group">
            <DockButton icon="liveTv" label={t('nav.live')} disabled={!active}
              onClick={() => navigate(`/browse/${active}?t=${ChannelKind.LIVE}`)} />
            <DockButton icon="movie" label={t('nav.movies')} disabled={!active}
              onClick={() => navigate(`/browse/${active}?t=${ChannelKind.MOVIE}`)} />
            <DockButton icon="videoLib" label={t('nav.series')} disabled={!active}
              onClick={() => navigate(`/browse/${active}?t=${ChannelKind.SERIES}`)} />
          </div>
          <div className="rail-group">
            {actions}
            <div className="rail-profile">
              {account}
              <IconBtn name="logout" label={t('nav.logout')} onClick={() => void logout()} />
            </div>
          </div>
        </div>
      </header>

      {moreOpen && <Dialog title={t('nav.more')} className="quick-menu" onDismiss={closeMore}>
        {account}
        {actions}
        <DockButton icon="logout" label={t('nav.logout')} onClick={() => void logout()} />
      </Dialog>}
      {choosingPlaylist && <PlaylistChooser activeId={active}
        onClose={closeChooser} onChoose={(id) => {
          prefs.activePlaylist = id;
          closeChooser();
          if (id !== active || !inBrowse) navigate(`/browse/${id}`);
        }} />}
    </>
  );
}
