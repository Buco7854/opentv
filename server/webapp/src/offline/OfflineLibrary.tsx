import { useEffect, useState } from 'react';
import { BrandMark, Icon } from '../components/Icons';
import { ConfirmDialog, IconBtn, Spinner } from '../components/Primitives';
import { t } from '../i18n';
import { formatBytes } from '../lib/format';
import { offlineFile, OfflineVideo, removeOffline } from './storage';
import { useOfflineVideos } from './useOfflineVideos';

// Also mounted on a cold offline launch, before any authenticated providers
// are available. Playback never creates a lease or requests server metadata.
export function OfflineLibrary({ onRetry, offline = false }: { onRetry?: () => void; offline?: boolean }) {
  const videos = useOfflineVideos();
  const [selected, setSelected] = useState<string>();
  const [remove, setRemove] = useState<string>();
  const [failed, setFailed] = useState(false);
  const [busy, setBusy] = useState(false);
  const playing = videos.find(v => v.file === selected);
  const deleting = videos.find(v => v.file === remove);

  return (
    <main className="offline-library mx-auto max-w-4xl">
      <div className="flex items-center justify-between gap-3 flex-wrap mb-8">
        <span className="flex items-center gap-2 type-title-large"><BrandMark />OpenTV</span>
        {onRetry && <button className="btn text" onClick={onRetry}>
          <Icon name={offline ? 'refresh' : 'back'} />{t(offline ? 'offline.retry' : 'offline.back')}
        </button>}
      </div>
      {playing ? (
        <div>
          <div className="flex items-center gap-2 mb-3">
            <IconBtn name="back" label={t('common.back')} onClick={() => setSelected(undefined)} />
            <h1 className="type-title-large wrap-anywhere">{playing.title}</h1>
          </div>
          <OfflinePlayer key={playing.file} video={playing} />
        </div>
      ) : (
        <>
          <h1 className="type-title-large">{t('offline.title')}</h1>
          <p className="type-body-medium text-on-surface-variant mt-2 mb-6">
            {t(videos.length ? 'offline.info' : 'offline.empty')}
          </p>
          <div className="flex flex-col gap-2">
            {videos.map(video => (
              <div className="card download-card" key={video.file}>
                <div className="head">
                  <div className="body">
                    <div className="title wrap-anywhere">{video.title}</div>
                    <div className="status">{formatBytes(video.bytes)}</div>
                  </div>
                  <IconBtn name="play" label={t('common.play') + ' · ' + video.title}
                    onClick={() => setSelected(video.file)} />
                  <IconBtn name="del" label={t('common.remove') + ' · ' + video.title}
                    onClick={() => { setFailed(false); setRemove(video.file); }} />
                </div>
              </div>
            ))}
          </div>
          {deleting && <ConfirmDialog
            title={t('offline.remove')}
            message={t('offline.removeBody', { title: deleting.title })}
            confirmLabel={t('common.remove')}
            busy={busy} closeOnConfirm={false} error={failed ? t('error.generic') : null}
            onDismiss={() => setRemove(undefined)}
            onConfirm={async () => {
              setBusy(true);
              try {
                await removeOffline(deleting);
                setRemove(undefined);
              } catch { setFailed(true); }
              finally { setBusy(false); }
            }}
          />}
        </>
      )}
    </main>
  );
}

function OfflinePlayer({ video }: { video: OfflineVideo }) {
  const [url, setUrl] = useState<string>();
  const [error, setError] = useState<string>();
  // A refresh in another tab can replace the catalog array while this file
  // is playing. The parent keys the player by immutable file id.
  const [item] = useState(video);
  useEffect(() => {
    let active = true;
    let src: string | undefined;
    offlineFile(item).then(file => {
      if (!active) return;
      src = URL.createObjectURL(file);
      setUrl(src);
    }).catch(() => { if (active) setError(t('offline.missing')); });
    return () => {
      active = false;
      if (src) URL.revokeObjectURL(src);
    };
  }, [item]);
  if (error) return <p role="alert" className="text-error">{error}</p>;
  if (!url) return <Spinner />;
  return (
    <video src={url} controls playsInline autoPlay aria-label={video.title}
      className="w-full aspect-video object-contain rounded-xl bg-black max-h-[75dvh]"
      onError={() => setError(t('offline.unsupported'))} />
  );
}
