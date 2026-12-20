type CueList = ArrayLike<Pick<VTTCue, 'startTime' | 'endTime'> & { text?: string }>;

/**
 * TextTrackCueList is ordered by start time, but cues can overlap. Only skip
 * a contiguous prefix that has ended. Recheck on backward seeks, late cues
 * and live playlists replacing entries in a list of the same length.
 */
export function createCueReader() {
  const cursors = new WeakMap<CueList, { time: number; length: number; start: number; previous: CueList[number] }>();
  return (cues: CueList, now: number): string => {
    const cursor = cursors.get(cues);
    let start = cursor && now >= cursor.time && cues.length === cursor.length &&
      cues[cursor.start - 1] === cursor.previous ? cursor.start : 0;
    while (start < cues.length && cues[start]!.endTime <= now) start++;
    if (start > 0) {
      cursors.set(cues, { time: now, length: cues.length, start, previous: cues[start - 1]! });
    } else {
      cursors.delete(cues);
    }
    const parts: string[] = [];
    for (let i = start; i < cues.length; i++) {
      const cue = cues[i]!;
      if (cue.startTime > now) break;
      if (cue.endTime > now) parts.push(cue.text ?? '');
    }
    return parts.join('\n');
  };
}
