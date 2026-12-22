import { afterEach, expect, it, vi } from 'vitest';
import { createSeekBurst } from './seekBurst';

afterEach(() => vi.useRealTimers());

it('commits individual jumps immediately and loads only the final destination of rapid follow-ups', () => {
  vi.useFakeTimers();
  const burst = createSeekBurst();
  const jumps: number[] = [];
  for (let i = 0; i < 100; i++) {
    burst.request(() => jumps.push(i));
    vi.advanceTimersByTime(60);
  }
  expect(jumps).toEqual([0]);
  expect(burst.pending).toBe(true);
  vi.advanceTimersByTime(200);
  expect(jumps).toEqual([0, 99]);
  burst.request(() => jumps.push(100));
  expect(jumps).toEqual([0, 99]);
  burst.request(() => jumps.push(101));
  vi.advanceTimersByTime(1_100);
  expect(jumps).toEqual([0, 99, 101]);
  expect(burst.pending).toBe(false);
  burst.request(() => jumps.push(102));
  expect(jumps).toEqual([0, 99, 101, 102]);
  burst.cancel();
});

it('cancels the pending destination when switching media or leaving the player', () => {
  vi.useFakeTimers();
  const burst = createSeekBurst();
  const apply = vi.fn();
  burst.request(apply);
  burst.request(apply);
  burst.cancel();
  vi.runAllTimers();
  expect(apply).toHaveBeenCalledTimes(1);
  burst.request(apply);
  expect(apply).toHaveBeenCalledTimes(2);
  burst.cancel();
});
