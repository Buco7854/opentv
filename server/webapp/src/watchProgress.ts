import { api, ResumePoint } from './api';

// Resuming is optional. A stalled history service must not hold up the first frame.
export const PLAYBACK_HISTORY_TIMEOUT_MS = 2_500;

const MIN_RESUME_MS = 10_000;
const END_GUARD_MS = 15_000;

function playbackFraction(positionMs: number, durationMs: number): number | undefined {
  if (durationMs <= 0 || positionMs <= 0) return undefined;
  const fraction = positionMs / durationMs;
  if (fraction >= 0.95) return 1;
  if (positionMs < MIN_RESUME_MS) return undefined;
  return durationMs - positionMs < END_GUARD_MS ? 1 : fraction;
}

export function resumeFraction(point: Pick<ResumePoint, 'positionMs' | 'durationMs'> & { watched?: boolean }) {
  return point.watched || (point.positionMs === 0 && point.durationMs === 0)
    ? 1 : playbackFraction(point.positionMs, point.durationMs);
}

export function resumePosition(point: ResumePoint | undefined): number {
  return point && resumeFraction(point) !== 1 && point.positionMs >= MIN_RESUME_MS
    ? point.positionMs : 0;
}

/** Shared user-owned progress, including positions not yet visible through GET /resume. */
class WatchProgressStore {
  private snapshot = new Map<string, number>();
  private readonly listeners = new Set<() => void>();
  private readonly changedAt = new Map<string, number>();
  private readonly pending = new Map<string, number>();
  private revision = 0;
  private generation = 0;
  private request: Promise<void> | null = null;

  readonly subscribe = (listener: () => void) => {
    this.listeners.add(listener);
    return () => this.listeners.delete(listener);
  };

  readonly getSnapshot = () => this.snapshot;

  readonly refresh = (): Promise<void> => {
    if (this.request) return this.request;
    const generation = this.generation;
    const startedAt = this.revision;
    const pendingAtStart = new Set(this.pending.keys());
    const request = api.resumeAll()
      .then((points) => {
        if (generation !== this.generation) return;
        const next = progressMap(points);
        // A detail route can mount while the player's final PUT /resume is still in flight.
        // Never let the GET that raced it overwrite the position the player already observed.
        for (const [contentId, changedAt] of this.changedAt) {
          if (changedAt <= startedAt && !pendingAtStart.has(contentId)) continue;
          const local = this.snapshot.get(contentId);
          if (local == null) next.delete(contentId);
          else next.set(contentId, local);
        }
        this.publish(next);
      })
      .finally(() => {
        if (this.request === request) this.request = null;
      });
    this.request = request;
    return request;
  };

  update(contentId: string, positionMs: number, durationMs: number): number {
    const next = new Map(this.snapshot);
    const fraction = next.get(contentId) === 1 ? 1 : playbackFraction(positionMs, durationMs);
    if (fraction == null) next.delete(contentId);
    else next.set(contentId, fraction);
    const revision = ++this.revision;
    this.changedAt.set(contentId, revision);
    this.pending.set(contentId, revision);
    this.publish(next);
    return revision;
  }

  confirm(contentId: string, revision: number) {
    // A slower earlier PUT must not mark a newer local position as synchronized.
    if (this.pending.get(contentId) === revision) this.pending.delete(contentId);
  }

  clear() {
    this.generation++;
    // Revisions stay monotonic across accounts. A PUT started by the previous account can
    // finish after the replacement account publishes the same content id; reusing revision 1
    // would let that old completion mark the replacement position as synchronized.
    this.changedAt.clear();
    this.pending.clear();
    // The old account's GET cannot be cancelled here, but it must not prevent the replacement
    // account from loading. Its generation check keeps its eventual answer from publishing.
    this.request = null;
    this.publish(new Map());
  }

  setWatched(contentId: string, watched: boolean) {
    // A read started before the confirmed reset must not put its old position back.
    this.generation++;
    this.request = null;
    this.changedAt.set(contentId, ++this.revision);
    this.pending.delete(contentId);
    const next = new Map(this.snapshot);
    if (watched) next.set(contentId, 1);
    else next.delete(contentId);
    this.publish(next);
  }

  private publish(next: Map<string, number>) {
    if (sameProgress(this.snapshot, next)) return;
    this.snapshot = next;
    this.listeners.forEach((listener) => listener());
  }
}

function progressMap(points: ResumePoint[]): Map<string, number> {
  const progress = new Map<string, number>();
  for (const point of points) {
    const fraction = resumeFraction(point);
    if (fraction != null) progress.set(point.contentId, fraction);
  }
  return progress;
}

function sameProgress(a: Map<string, number>, b: Map<string, number>): boolean {
  if (a.size !== b.size) return false;
  for (const [key, value] of a) if (b.get(key) !== value) return false;
  return true;
}

export const watchProgressStore = new WatchProgressStore();

/** Publish before the PUT completes so returning to details never races the server write. */
export function publishWatchProgress(
  contentId: string,
  positionMs: number,
  durationMs: number,
): number {
  return watchProgressStore.update(contentId, positionMs, durationMs);
}

/** Mark exactly the position accepted by the server as synchronized. */
export function confirmWatchProgress(contentId: string, revision: number) {
  watchProgressStore.confirm(contentId, revision);
}

/** A confirmed account reset updates detail progress immediately, before the next read. */
export function forgetWatchProgress(contentId?: string) {
  if (contentId === undefined) watchProgressStore.clear();
  else watchProgressStore.setWatched(contentId, false);
}
