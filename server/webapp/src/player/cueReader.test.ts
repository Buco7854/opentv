import { expect, it } from 'vitest';
import { createCueReader } from './cueReader';

it('keeps overlapping subtitles, backward seeks and late cues visible while paused', () => {
  const read = createCueReader();
  const cues = [
    { startTime: 1, endTime: 9, text: 'long' },
    { startTime: 2, endTime: 3, text: 'short' },
  ];
  expect(read(cues, 2)).toBe('long\nshort');
  expect(read(cues, 5)).toBe('long');
  expect(read(cues, 10)).toBe('');
  cues.push({ startTime: 9, endTime: 12, text: 'late' });
  expect(read(cues, 10)).toBe('late');
  expect(read(cues, 2)).toBe('long\nshort');
  expect(read(cues, 14)).toBe('');
  cues.splice(0, 1);
  cues.push({ startTime: 13, endTime: 15, text: 'new' });
  expect(read(cues, 14)).toBe('new');
});

it('does not rescan thousands of elapsed subtitles on each tick', () => {
  let visits = 0;
  const cues = Array.from({ length: 10_000 }, (_, i) => ({
    startTime: i, get endTime() { visits++; return i + 1; }, text: String(i),
  }));
  const read = createCueReader();
  expect(read(cues, 9998)).toBe('9998');
  visits = 0;
  expect(read(cues, 9998.5)).toBe('9998');
  expect(visits).toBeLessThan(5);
});
