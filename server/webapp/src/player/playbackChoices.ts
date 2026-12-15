import { storage } from '../preferences';

interface PlaybackChoices {
  audio: number;
  subs: number | null;
  speed: number;
}

const STORAGE_KEY = 'playbackChoices';
const MAX_TITLES = 128;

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

export function readPlaybackChoices(contentId: string | null): PlaybackChoices {
  const saved = contentId == null ? undefined : savedChoices().get(contentId);
  return {
    audio: trackIndex(saved?.audio) ?? -1,
    subs: trackIndex(saved?.subs) ?? null,
    speed: typeof saved?.speed === 'number' && saved.speed >= 0.5 && saved.speed <= 2 ? saved.speed : 1,
  };
}

export function savePlaybackChoices(contentId: string | null, change: Partial<PlaybackChoices>) {
  if (contentId == null) return;
  const saved = savedChoices();
  const updated = { ...saved.get(contentId), ...change };
  saved.delete(contentId);
  saved.set(contentId, updated);
  storage.write(STORAGE_KEY, JSON.stringify([...saved].slice(-MAX_TITLES)));
}
