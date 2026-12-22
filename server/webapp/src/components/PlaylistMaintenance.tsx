// Per-source maintenance: background schedule, refresh status and a manual refresh.
// Mounted only while playlist management has it open, so nothing here polls in the
// background: closing the dialog stops every timer (the server job itself keeps going).

import { FormEvent, useCallback, useEffect, useId, useRef, useState } from 'react';
import {
  api, Playlist, PlaylistEpgRefreshStatus, PlaylistRefreshJob, PlaylistRefreshJobStatus,
  PlaylistRefreshResult, PlaylistRefreshState, PlaylistSchedule, REFRESH_INTERVAL_HOURS,
} from '../api';
import { errorMessage, reportErrorAs } from '../errors';
import { useResource } from '../hooks';
import { getLocale, t } from '../i18n';
import { ResourceFeedback } from './Common';
import { Icon } from './Icons';
import { Dialog, SelectField, toast } from './Primitives';
import './playlist-maintenance.css';

export const JOB_POLL_MS = 1000;
export const RUNNING_POLL_MS = 3000;

const HOURS = Array.from({ length: 24 }, (_, hour) => hour);

export function intervalLabel(hours: number): string {
  if (hours === 0) return t('maintenance.interval.off');
  if (hours === 24) return t('maintenance.interval.daily');
  if (hours === 48) return t('maintenance.interval.twoDays');
  return t('maintenance.interval.hours', { hours });
}

export function hourLabel(hour: number): string {
  return new Date(2000, 0, 1, hour).toLocaleTimeString(getLocale(), { hour: '2-digit', minute: '2-digit' });
}

const when = (ms: number) =>
  new Date(ms).toLocaleString(getLocale(), { dateStyle: 'medium', timeStyle: 'short' });
const lastLabel = (ms: number) => (ms > 0 ? when(ms) : t('maintenance.never'));
const nextLabel = (ms: number | null) => {
  if (ms == null) return t('maintenance.disabled');
  return ms <= Date.now() ? t('maintenance.due') : when(ms);
};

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

/** Polls one queued refresh job until it settles or `alive()` turns false. */
export async function settleRefreshJob(
  playlistId: number,
  job: PlaylistRefreshJob,
  alive: () => boolean,
): Promise<PlaylistRefreshJob | null> {
  let current = job;
  while (alive() && (current.status === PlaylistRefreshJobStatus.QUEUED
    || current.status === PlaylistRefreshJobStatus.RUNNING)) {
    await new Promise((resolve) => { setTimeout(resolve, JOB_POLL_MS); });
    if (!alive()) return null;
    current = await api.refreshJobStatus(playlistId, current.id);
  }
  return alive() ? current : null;
}

export function PlaylistMaintenanceDialog({ playlist, canSchedule, onDismiss, onRefreshed }: {
  playlist: Playlist;
  /** Administrators read and change the schedule; others only get a manual refresh. */
  canSchedule: boolean;
  onDismiss: () => void;
  onRefreshed: () => void;
}) {
  const alive = useRef(true);
  useEffect(() => {
    alive.current = true;
    return () => { alive.current = false; };
  }, []);
  const state = useResource(
    useCallback(() => api.playlistSchedule(playlist.id), [playlist.id]),
    canSchedule,
  );
  const { reload: reloadState } = state;
  const [manualRunning, setManualRunning] = useState(false);

  // A scheduled run in progress is visible only while this dialog is open.
  const serverRunning = state.data?.running === true;
  useEffect(() => {
    if (!serverRunning || manualRunning) return;
    const timer = setTimeout(reloadState, RUNNING_POLL_MS);
    return () => clearTimeout(timer);
  }, [serverRunning, manualRunning, state.data, reloadState]);

  const refreshNow = async () => {
    setManualRunning(true);
    toast(t('playlists.refreshing'));
    try {
      const job = await settleRefreshJob(
        playlist.id, await api.startRefreshJob(playlist.id, true), () => alive.current,
      );
      if (!job) return;
      if (job.status === PlaylistRefreshJobStatus.SUCCEEDED && job.result) {
        const notice = playlistRefreshNotice(job.result);
        toast(notice.message, { tone: notice.tone });
      } else {
        toast(t('maintenance.jobFailed'), { tone: 'error' });
      }
      onRefreshed();
      if (canSchedule) reloadState();
    } catch (cause) {
      if (alive.current) reportErrorAs((message) => t('playlists.refreshFailed', { message }), cause);
    } finally {
      if (alive.current) setManualRunning(false);
    }
  };

  const running = manualRunning || serverRunning;
  const statusTitle = useId();
  return (
    <Dialog title={t('maintenance.title', { name: playlist.name })} onDismiss={onDismiss}
            className="playlist-maintenance"
            buttons={<button type="button" className="btn text" onClick={onDismiss}>{t('common.close')}</button>}>
      <section className="maintenance-status" aria-labelledby={statusTitle}>
        <h3 id={statusTitle} className="type-title-small">{t('maintenance.status')}</h3>
        <p className="maintenance-state" role="status" aria-live="polite">
          {running ? <><span className="maintenance-dot running" aria-hidden />{t('maintenance.running')}</>
            : state.data?.failed ? <><Icon name="alert" />{t('maintenance.failed')}</>
              : <><span className="maintenance-dot" aria-hidden />{t('maintenance.idle')}</>}
        </p>
        {canSchedule ? <RefreshTimes state={state.data} /> : (
          <dl className="maintenance-times">
            <dt>{t('maintenance.lastCatalog')}</dt><dd>{lastLabel(playlist.lastRefreshedMs)}</dd>
          </dl>
        )}
        {canSchedule && <ResourceFeedback state={state} />}
        <button type="button" className="btn tonal maintenance-refresh" disabled={running}
                aria-busy={running} onClick={() => void refreshNow()}>
          <Icon name="refresh" />{running ? t('playlists.refreshing') : t('maintenance.refreshNow')}
        </button>
      </section>
      {canSchedule && state.data && (
        <ScheduleForm key={playlist.id} playlist={playlist} schedule={state.data.schedule} onSaved={state.set} />
      )}
    </Dialog>
  );
}

function RefreshTimes({ state }: { state: PlaylistRefreshState | null }) {
  if (!state) return null;
  return (
    <dl className="maintenance-times">
      <dt>{t('maintenance.lastCatalog')}</dt><dd>{lastLabel(state.lastRefreshedMs)}</dd>
      <dt>{t('maintenance.nextCatalog')}</dt><dd>{nextLabel(state.nextRefreshMs)}</dd>
      <dt>{t('maintenance.lastGuide')}</dt><dd>{lastLabel(state.guideLastRefreshedMs)}</dd>
      <dt>{t('maintenance.nextGuide')}</dt><dd>{nextLabel(state.nextGuideMs)}</dd>
    </dl>
  );
}

function ScheduleForm({ playlist, schedule, onSaved }: {
  playlist: Playlist;
  schedule: PlaylistSchedule;
  onSaved: (state: PlaylistRefreshState) => void;
}) {
  // A running job polls the server while the form is open. Preserve unsaved edits.
  const [edits, setEdits] = useState<Partial<PlaylistSchedule>>({});
  const draft = { ...schedule, ...edits };
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const dirty = draft.intervalHours !== schedule.intervalHours
    || draft.guideIntervalHours !== schedule.guideIntervalHours
    || draft.preferredHour !== schedule.preferredHour;
  const catalog = playlist.mode !== 'file';
  const bothOff = (!catalog || draft.intervalHours === 0) && draft.guideIntervalHours === 0;
  const scheduleTitle = useId();
  const intervals = REFRESH_INTERVAL_HOURS.map((hours): [number, string] => [hours, intervalLabel(hours)]);
  const change = (field: keyof PlaylistSchedule) => (value: number) =>
    setEdits((current) => ({ ...current, [field]: value }));

  const submit = async (event: FormEvent) => {
    event.preventDefault();
    setBusy(true);
    setError(null);
    try {
      onSaved(await api.updatePlaylistSchedule(playlist.id, draft));
      setEdits({});
      toast(t('maintenance.saved'), { tone: 'success' });
    } catch (cause) {
      setError(errorMessage(cause));
    } finally {
      setBusy(false);
    }
  };

  return (
    <form className="maintenance-schedule" onSubmit={(event) => void submit(event)}
          aria-labelledby={scheduleTitle}>
      <h3 id={scheduleTitle} className="type-title-small">{t('maintenance.schedule')}</h3>
      <p className="type-body-small text-on-surface-variant">{t('maintenance.scheduleHint')}</p>
      <div className="maintenance-fields">
        {catalog && <SelectField label={t('maintenance.catalogInterval')} options={intervals}
                                 selected={draft.intervalHours} onSelect={change('intervalHours')} />}
        <SelectField label={t('maintenance.guideInterval')} options={intervals}
                     selected={draft.guideIntervalHours} onSelect={change('guideIntervalHours')} />
        {!bothOff && (
          <SelectField label={t('maintenance.preferredHour')}
                       options={HOURS.map((hour): [number, string] => [hour, hourLabel(hour)])}
                       selected={draft.preferredHour} onSelect={change('preferredHour')} />
        )}
      </div>
      {error && <p className="maintenance-error" role="alert"><Icon name="alert" />{error}</p>}
      <button type="submit" className="btn" disabled={!dirty || busy} aria-busy={busy}>
        {t('common.save')}
      </button>
    </form>
  );
}
