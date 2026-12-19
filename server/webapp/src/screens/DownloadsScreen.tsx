// One card per download. Web extra: "save" streams the finished file to the
// browser's own downloads. Mirrors DownloadsScreen.kt.

import { useEffect, useRef, useState } from 'react';
import { Link } from 'react-router';
import { api, Download, downloadFileUrl, DownloadStatus } from '../api';
import { proxyCookiesEnabled } from '../api/http';
import { useAuth } from '../auth/AuthProvider';
import { EmptyState, LoadFailed } from '../components/Common';
import { Icon } from '../components/Icons';
import { ConfirmDialog, IconBtn, ScreenHeader, Spinner } from '../components/Primitives';
import { reportError } from '../errors';
import { useDownloads } from '../hooks';
import { t } from '../i18n';
import { formatBytes } from '../lib/format';
import { saveOffline } from '../offline/storage';
import { useOfflineVideos } from '../offline/useOfflineVideos';
import { offlineShellReady } from '../pwa';
import { usePlayer } from '../player/PlayerNavigation';
import { WatchProgressBar } from '../components/WatchProgress';

export function DownloadsScreen() {
  const { playDownload } = usePlayer();
  const downloads = useDownloads();
  const videos = useOfflineVideos();
  const [ready, setReady] = useState<boolean>();
  const completed = downloads.list.some(item => item.status === DownloadStatus.DONE);
  useEffect(() => {
    if (!completed) return;
    if (typeof navigator.storage?.getDirectory !== 'function' ||
        typeof crypto.randomUUID !== 'function' || typeof FileSystemFileHandle === 'undefined' ||
        typeof FileSystemFileHandle.prototype.createWritable !== 'function') {
      setReady(false);
      return;
    }
    void offlineShellReady().then(setReady);
  }, [completed]);

  return (
    <>
      <ScreenHeader compact title={t('downloads.title')}
        subtitle={completed && ready !== undefined && t(ready ? 'offline.info' : 'offline.unavailable')}
        actions={videos.length > 0 && (
          <Link className="btn text" to="/offline">
            <Icon name="phone" />{t('offline.title')} ({videos.length})
          </Link>
        )} />
      {!downloads.loaded ? (
        downloads.error != null
          ? <LoadFailed message={downloads.error} onRetry={downloads.refresh} />
          : <Spinner />
      ) : downloads.list.length === 0 ? (
        <EmptyState title={t('downloads.emptyTitle')} subtitle={t('downloads.emptySub')} />
      ) : (
        <div className="list gap-2.5">
          {downloads.list.map((item) => (
            <DownloadCard
              key={item.id}
              item={item}
              canSave={ready === true}
              saved={videos.some(video => video.id === item.id)}
              onPlay={() => playDownload(item.id)}
              onChanged={downloads.refresh}
            />
          ))}
        </div>
      )}
    </>
  );
}

function DownloadCard({ item, canSave, saved, onPlay, onChanged }: {
  item: Download;
  canSave: boolean;
  saved: boolean;
  onPlay: () => void;
  onChanged: () => void;
}) {
  const [confirmDelete, setConfirmDelete] = useState(false);
  const act = (fn: () => Promise<unknown>) => async () => {
    await fn().catch(reportError);
    onChanged();
  };

  const progressText = item.totalBytes > 0
    ? t('downloads.ofBytes', { done: formatBytes(item.downloadedBytes), total: formatBytes(item.totalBytes) })
    : formatBytes(item.downloadedBytes);
  const displayedStatus = !item.active &&
    (item.status === DownloadStatus.QUEUED || item.status === DownloadStatus.RUNNING)
    ? DownloadStatus.PAUSED : item.status;
  const statusText =
    displayedStatus === DownloadStatus.QUEUED ? t('downloads.queued')
    : displayedStatus === DownloadStatus.RUNNING ? progressText
    : displayedStatus === DownloadStatus.PAUSED ? `${t('downloads.paused')} · ${progressText}`
    : item.status === DownloadStatus.DONE ? `${t('downloads.saved')} · ${formatBytes(item.totalBytes)}`
    : item.status === DownloadStatus.FAILED ? `${t('downloads.failed')}${item.error ? `: ${item.error}` : ''}`
    : t('downloads.cancelled');
  const statusClass =
    item.status === DownloadStatus.DONE ? ' done'
    : item.status === DownloadStatus.FAILED ? ' failed' : '';

  const action =
    item.status === DownloadStatus.DONE
      ? (
        <>
          <IconBtn name="play" label={t('common.play')} className="primary" onClick={onPlay} />
          {item.fileToken && <a className="icon-btn muted" href={downloadFileUrl(item.id, item.fileToken, true)} download
             title={t('downloads.saveToDevice')} aria-label={t('downloads.saveToDevice')}>
            <Icon name="save" />
          </a>}
        </>
      )
      : displayedStatus === DownloadStatus.QUEUED || displayedStatus === DownloadStatus.RUNNING
        ? <IconBtn name="pause" label={t('common.pause')} onClick={act(() => api.pauseDownload(item.id))} />
        : displayedStatus === DownloadStatus.PAUSED
          ? <IconBtn name="play" label={t('common.resume')} className="primary" onClick={act(() => api.resumeDownload(item.id))} />
          : <IconBtn name="refresh" label={t('common.retry')} onClick={act(() => api.retryDownload(item.id))} />;

  const showBar =
    (displayedStatus === DownloadStatus.RUNNING || displayedStatus === DownloadStatus.PAUSED) && item.totalBytes > 0;

  return (
    <div className="card download-card">
      <div className="head">
        <div className="body">
          <div className="title truncate">{item.title}</div>
          <div className={`status truncate${statusClass}`}>{statusText}</div>
        </div>
        {action}
        <IconBtn name="del" label={t('common.delete')} className="muted" onClick={() => setConfirmDelete(true)} />
      </div>
      {showBar && (
        <WatchProgressBar fraction={item.downloadedBytes / item.totalBytes} />
      )}
      {saved ? (
        <Link className="btn text" to="/offline"><Icon name="check" />{t('offline.saved')}</Link>
      ) : canSave && item.status === DownloadStatus.DONE && (
        <SaveOffline item={item} />
      )}
      {confirmDelete && (
        <ConfirmDialog
          title={t('downloads.removeTitle')}
          message={item.status === DownloadStatus.DONE
            ? t('downloads.deleteFileMsg', { title: item.title })
            : t('downloads.deletePartialMsg', { title: item.title })}
          confirmLabel={t('common.delete')}
          onConfirm={act(() => api.deleteDownload(item.id))}
          onDismiss={() => setConfirmDelete(false)}
        />
      )}
    </div>
  );
}

function SaveOffline({ item }: { item: Download }) {
  const { user } = useAuth();
  const [progress, setProgress] = useState<number>();
  const [error, setError] = useState<string>();
  const active = useRef<AbortController | null>(null);
  useEffect(() => () => active.current?.abort(), []);

  const save = async () => {
    if (!user || active.current) return;
    const controller = new AbortController();
    const { signal } = controller;
    active.current = controller;
    setProgress(0);
    setError(undefined);
    try {
      // The completed row can have been on screen longer than its capability's lifetime.
      const current = (await api.downloads()).find(d => d.id === item.id);
      signal.throwIfAborted();
      if (!current?.fileToken || current.status !== DownloadStatus.DONE ||
          current.downloadedBytes !== current.totalBytes || current.totalBytes <= 0) {
        throw new Error('Download unavailable');
      }
      const response = await fetch(downloadFileUrl(current.id, current.fileToken), {
        credentials: proxyCookiesEnabled() ? 'same-origin' : 'omit',
        cache: 'no-store', redirect: 'error', signal,
      });
      if (response.status !== 200 || !response.body ||
          response.headers.get('content-type')?.includes('text/html')) {
        throw new Error('Unexpected file response');
      }
      await saveOffline(user.id, { id: current.id, title: current.title, bytes: current.totalBytes },
        response.body, signal, fraction => setProgress(Math.floor(fraction * 100)));
    } catch (reason) {
      if (!signal.aborted) {
        setError(t(reason instanceof DOMException && reason.name === 'QuotaExceededError'
          ? 'offline.full' : 'offline.failed'));
        controller.abort();
      }
    } finally {
      active.current = null;
      setProgress(undefined);
    }
  };

  return (
    <>
      {progress === undefined ? (
        <button className="btn text" onClick={save}><Icon name="phone" />{t('offline.save')}</button>
      ) : (
        <>
          <WatchProgressBar fraction={progress / 100} />
          <div className="flex items-center justify-between gap-2">
            <span className="type-body-small text-on-surface-variant">{progress}% · {t('offline.saving')}</span>
            <button className="btn text" onClick={() => active.current?.abort()}>{t('common.cancel')}</button>
          </div>
        </>
      )}
      {error && <p className="type-body-small text-error" role="alert">{error}</p>}
    </>
  );
}
