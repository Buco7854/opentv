// A single jump starts immediately. While the viewer is scanning through a
// movie, update the slider on every input but open only the latest target.
const SETTLE_MS = 85;
const SCANNING_MS = 1_000;

export function createSeekBurst() {
  let timer: number | undefined;
  let queued = false;
  let scanningUntil = 0;
  function cancel() {
    window.clearTimeout(timer);
    timer = undefined;
    queued = false;
    scanningUntil = 0;
  }
  return {
    cancel,
    get pending() { return queued; },
    request(apply: () => void) {
      // A short pause between bursts shouldn't trigger another speculative
      // provider read. Only repeated input extends the scanning window.
      const now = performance.now();
      if (timer !== undefined) scanningUntil = now + SCANNING_MS;
      queued = now < scanningUntil;
      window.clearTimeout(timer);
      timer = window.setTimeout(() => {
        timer = undefined;
        if (!queued) return;
        queued = false;
        apply();
      }, SETTLE_MS);
      if (!queued) apply();
    },
  };
}
