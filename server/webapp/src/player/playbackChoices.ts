import { storage } from '../preferences';

export interface TrackChoices {
  audio: number;
  audioLabel?: string;
  subs: number | null;
  subtitleLabel?: string;
}

interface PlaybackChoices extends TrackChoices {
  speed: number;
}

const STORAGE_KEY = 'playbackChoices';
const MAX_ENTRIES = 128;

function savedChoices(): Map<string, Partial<PlaybackChoices>> {
  try {
    return new Map(JSON.parse(storage.read(STORAGE_KEY) ?? '[]'));
  } catch {
    return new Map();
  }
}

function trackIndex(value: number | null | undefined): number | undefined {
  return typeof value === 'number' && Number.isSafeInteger(value) && value >= -1 ? value : undefined;
}

function trackLabel(value: string | undefined): string | undefined {
  return typeof value === 'string' && value.trim() && value.length <= 256 ? value : undefined;
}

function withDefaults(choices?: Partial<PlaybackChoices>, defaults?: Partial<PlaybackChoices>): Partial<PlaybackChoices> {
  const audio = trackIndex(choices?.audio);
  const subs = trackIndex(choices?.subs);
  return {
    audio: audio ?? defaults?.audio,
    audioLabel: audio == null ? defaults?.audioLabel : choices?.audioLabel,
    subs: subs ?? defaults?.subs,
    subtitleLabel: subs == null ? defaults?.subtitleLabel : choices?.subtitleLabel,
    speed: choices?.speed ?? defaults?.speed,
  };
}

export function readPlaybackChoices(contentId: string | null, seriesKey?: string): PlaybackChoices {
  const saved = savedChoices();
  const choice = withDefaults(
    contentId == null ? undefined : saved.get(contentId),
    seriesKey == null ? undefined : saved.get(seriesKey),
  );
  return {
    audio: trackIndex(choice.audio) ?? -1,
    audioLabel: trackLabel(choice.audioLabel),
    subs: trackIndex(choice.subs) ?? null,
    subtitleLabel: trackLabel(choice.subtitleLabel),
    speed: typeof choice.speed === 'number' && choice.speed >= 0.5 && choice.speed <= 2 ? choice.speed : 1,
  };
}

function putChoices(saved: Map<string, Partial<PlaybackChoices>>, key: string, value: Partial<PlaybackChoices>) {
  saved.delete(key);
  saved.set(key, value);
}

function persistChoices(saved: Map<string, Partial<PlaybackChoices>>) {
  storage.write(STORAGE_KEY, JSON.stringify([...saved].slice(-MAX_ENTRIES)));
}

/** Adopt choices saved on earlier versions without replacing an established series preference. */
export function seedSeriesPlaybackChoices(contentId: string, seriesKey: string) {
  const saved = savedChoices();
  const title = saved.get(contentId);
  if (!title) return;
  const series = saved.get(seriesKey);
  const seeded = withDefaults(series, title);
  if (JSON.stringify(seeded) === JSON.stringify(withDefaults(series))) return;
  putChoices(saved, seriesKey, seeded);
  persistChoices(saved);
}

export function savePlaybackChoices(contentId: string | null, change: Partial<PlaybackChoices>, seriesKey?: string) {
  if (contentId == null) return;
  const saved = savedChoices();
  putChoices(saved, contentId, { ...saved.get(contentId), ...change });
  if (seriesKey != null) putChoices(saved, seriesKey, { ...saved.get(seriesKey), ...change });
  persistChoices(saved);
}

/** Match a known track by name so differently ordered episodes keep the chosen language. */
export function matchingTrack(index: number | null, label: string | undefined, names: string[]): number | null {
  if (index == null || index === -1) return index;
  if (!label) return index < names.length ? index : null;
  const wanted = label.trim().toLowerCase();
  if (names[index]?.trim().toLowerCase() === wanted) return index;
  const match = names.findIndex((name) => name.trim().toLowerCase() === wanted);
  return match >= 0 ? match : null;
}
