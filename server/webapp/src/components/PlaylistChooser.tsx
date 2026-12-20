import { useEffect, useRef, useState } from 'react';
import { useNavigate } from 'react-router';
import {
  api, Playlist, PlaylistCapabilities, PlaylistDeleteEffect, PlaylistDeleteInfo, PlaylistEdit,
  PlaylistEpgRefreshStatus, PlaylistOperation, PlaylistOperationCapability, PlaylistOperationExecution,
  PlaylistRefreshResult,
} from '../api';
import { useAuth } from '../auth/AuthProvider';
import { Icon } from './Icons';
import { PlaylistDialog } from './PlaylistDialog';
import { ConfirmDialog, IconBtn, Menu, MenuOption, Dialog, toast } from './Primitives';
import { reportError, reportErrorAs, reportSuccess } from '../errors';
import { getLocale, t } from '../i18n';
import { useLibrary } from '../library';
import { prefs } from '../preferences';

const LOCALIZED_DELETE_EFFECTS = Object.values(PlaylistDeleteEffect);

/** Server facts choose the warning; the browser owns its localized wording. */
export function playlistDeleteWarning(info: PlaylistDeleteInfo): string {
  const effects = new Set(info.effects);
  const knownCompleteWarning = effects.size === LOCALIZED_DELETE_EFFECTS.length
    && LOCALIZED_DELETE_EFFECTS.every((effect) => effects.has(effect));
  return knownCompleteWarning
    ? t('playlists.removeMessage', { name: info.name })
    : info.warning;
}

export function playlistRefreshNotice(result: PlaylistRefreshResult): {
  message: string;
  tone: 'success' | 'error';
} {
  if (result.epgStatus === PlaylistEpgRefreshStatus.FAILED) {
    return { message: t('playlists.refreshedGuideFailed'), tone: 'error' };
  }
  if (result.epgStatus === PlaylistEpgRefreshStatus.NOT_CONFIGURED) {
    return { message: t('playlists.refreshedNoGuide'), tone: 'success' };
  }
  return { message: t('playlists.refreshed'), tone: 'success' };
}

export function PlaylistChooser({ activeId, onClose, onChoose }: {
  activeId: number | null;
  onClose: () => void;
  onChoose: (id: number) => void;
}) {
  const navigate = useNavigate();
  const { user } = useAuth();
  const admin = user?.role === 'ADMIN';
  const {
    playlists, loading, error, reload, rememberPlaylist, forgetPlaylist,
  } = useLibrary();
  const [dialog, setDialog] = useState<'add' | PlaylistEdit | null>(null);
  const [pendingDelete, setPendingDelete] = useState<PlaylistDeleteInfo | null>(null);
  const [pendingClearProgress, setPendingClearProgress] = useState<Playlist | null>(null);
  // Playlist whose actions menu is open, plus its anchor button.
  const [actionsFor, setActionsFor] = useState<{
    playlist: Playlist;
    anchor: HTMLElement;
    capabilities: PlaylistCapabilities;
  } | null>(null);
  const pendingMenu = useRef(0);

  // Return keyboard focus to the row that opened the portaled action menu.
  useEffect(() => {
    if (!actionsFor) return;
    const onTab = (event: KeyboardEvent) => {
      if (event.key !== 'Tab') return;
      event.preventDefault();
      setActionsFor(null);
      actionsFor.anchor.focus();
    };
    document.addEventListener('keydown', onTab);
    return () => document.removeEventListener('keydown', onTab);
  }, [actionsFor]);

  return (
    <>
      {!dialog && !pendingDelete && !pendingClearProgress && (
        <Dialog title={t('playlists.choose')} onDismiss={onClose} className="playlist-chooser" dismissible={!actionsFor}
          buttons={<button className="btn text" onClick={onClose}>{t('common.close')}</button>}>
          {admin && <button type="button" className="btn tonal playlist-add-action" onClick={() => setDialog('add')}>
            <Icon name="add" />{t('playlists.add')}
          </button>}
          {playlists === null && loading && <div className="spinner" />}
          {error && playlists === null && (
            <div className="px-3 py-5 text-center">
              <p className="type-body-medium text-error">{t('playlists.loadFailedTitle')}</p>
              <button className="btn text mt-2 w-auto" onClick={() => void reload()}>
                <Icon name="refresh" />{t('common.retry')}
              </button>
            </div>
          )}
          {playlists?.length === 0 && (
            <p className="px-3 py-6 text-center type-body-medium text-on-surface-variant">
              {t('playlists.none')}
            </p>
          )}
          {playlists?.map((p) => {
            const meta = p.lastRefreshedMs > 0
              ? t('playlists.meta', {
                  count: p.channelCount,
                  date: new Date(p.lastRefreshedMs).toLocaleString(getLocale(), { dateStyle: 'short', timeStyle: 'short' }),
                })
              : t('playlists.metaNever', { count: p.channelCount });
            return (
              <div key={p.id} className="playlist-option">
                <button className="playlist-choice" aria-current={p.id === activeId ? 'true' : undefined}
                        onClick={() => onChoose(p.id)}>
                  <Icon name="playlist" />
                  <span className="body"><strong>{p.name}</strong><small>{meta}</small></span>
                  {p.id === activeId && <Icon name="check" />}
                </button>
                <IconBtn name="more" label={t('playlists.actions')} className="muted"
                         onClick={(e) => {
                           const anchor = e.currentTarget as HTMLElement;
                           const request = ++pendingMenu.current;
                           if (actionsFor?.playlist.id === p.id) {
                             setActionsFor(null);
                             return;
                           }
                           setActionsFor(null);
                           void api.playlistCapabilities(p.id)
                             .then((capabilities) => {
                               if (request === pendingMenu.current && anchor.isConnected) {
                                 setActionsFor({ playlist: p, anchor, capabilities });
                               }
                             })
                             .catch(reportError);
                         }} />
              </div>
            );
          })}
        </Dialog>
      )}

      {actionsFor && (() => {
        const p = actionsFor.playlist;
        const available = (operation: PlaylistOperation) =>
          actionsFor.capabilities.operations.find((capability) => capability.operation === operation);
        const run = (capability: PlaylistOperationCapability, inApp: () => void) => {
          if (capability.execution === PlaylistOperationExecution.BROWSER) {
            if (!capability.browserPath) {
              reportError(new Error(t('common.unexpectedResponse')));
              return;
            }
            onClose();
            navigate(capability.browserPath);
            return;
          }
          inApp();
        };
        const options: MenuOption[] = [];
        const account = available(PlaylistOperation.VIEW_PROVIDER_ACCOUNT);
        if (account) {
          options.push({ icon: 'person', label: t('playlists.account'),
                         onSelect: () => run(account, () => {
                           onClose();
                           navigate(`/account/${p.id}`);
                         }) });
        }
        const refresh = available(PlaylistOperation.REFRESH);
        if (refresh) {
          options.push({ icon: 'refresh', label: t('playlists.refresh'), onSelect: async () => {
            run(refresh, () => {
              toast(t('playlists.refreshing'));
              void api.refreshPlaylist(p.id, true).then((result) => {
                const notice = playlistRefreshNotice(result);
                toast(notice.message, { tone: notice.tone });
                void reload();
              }).catch((e: unknown) => {
                reportErrorAs((message) => t('playlists.refreshFailed', { message }), e);
              });
            });
          } });
        }
        const edit = available(PlaylistOperation.EDIT);
        if (edit) {
          options.push({ icon: 'edit', label: t('playlists.edit.action'), onSelect: () => {
            run(edit, () => {
              void api.playlistEdit(p.id).then(setDialog).catch(reportError);
            });
          } });
        }
        const clearProgress = available(PlaylistOperation.CLEAR_WATCH_PROGRESS);
        if (clearProgress) {
          options.push({ icon: 'replay', label: t('playlists.clearProgress.action'),
                         onSelect: () => run(clearProgress, () => setPendingClearProgress(p)) });
        }
        const remove = available(PlaylistOperation.DELETE);
        if (remove) {
          options.push({ icon: 'del', label: t('playlists.delete.action'), danger: true,
                         onSelect: () => run(remove, () => {
                           void api.playlistDeleteInfo(p.id).then(setPendingDelete).catch(reportError);
                         }) });
        }
        return <Menu anchor={actionsFor.anchor} options={options} onDismiss={() => setActionsFor(null)} />;
      })()}

      {dialog && (
        <PlaylistDialog
          editing={dialog === 'add' ? null : dialog}
          onDismiss={() => setDialog(null)}
          onDone={(saved) => {
            setDialog(null);
            rememberPlaylist(saved);
            void reload();
            if (dialog === 'add') { onClose(); prefs.activePlaylist = saved.id; navigate(`/browse/${saved.id}`); }
          }}
        />
      )}
      {pendingDelete && (
        <ConfirmDialog
          title={t('playlists.removeTitle')}
          message={playlistDeleteWarning(pendingDelete)}
          confirmLabel={t('common.remove')}
          onConfirm={async () => {
            try {
              await api.deletePlaylist(pendingDelete.id);
              if (prefs.activePlaylist === pendingDelete.id) prefs.activePlaylist = null;
              forgetPlaylist(pendingDelete.id);
              void reload();
            } catch (cause) {
              reportError(cause);
            }
          }}
          onDismiss={() => setPendingDelete(null)}
        />
      )}
      {pendingClearProgress && (
        <ConfirmDialog
          title={t('playlists.clearProgress.title')}
          message={t('playlists.clearProgress.message', { name: pendingClearProgress.name })}
          confirmLabel={t('playlists.clearProgress.confirm')}
          onConfirm={async () => {
            try {
              await api.clearProgress(pendingClearProgress.id);
              reportSuccess(t('playlists.clearProgress.done'));
            } catch (e) { reportError(e); }
          }}
          onDismiss={() => setPendingClearProgress(null)}
        />
      )}
    </>
  );
}
