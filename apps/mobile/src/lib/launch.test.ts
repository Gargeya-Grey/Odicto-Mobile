import { describe, expect, it, vi } from 'vitest';
import { afterPaint, homeContentReady } from './launch';

const waiting = {
  settings: null,
  settingsFailed: false,
  status: null,
  statusFailed: false,
  statusExpected: true,
  updateKnown: true,
};

describe('homeContentReady', () => {
  it('waits for the settings and the setup status', () => {
    expect(homeContentReady(waiting)).toBe(false);
    expect(homeContentReady({ ...waiting, settings: {} })).toBe(false);
    expect(homeContentReady({ ...waiting, status: {} })).toBe(false);
    expect(homeContentReady({ ...waiting, settings: {}, status: {} })).toBe(
      true,
    );
  });

  it('does not hold the launch screen for a read that failed', () => {
    expect(
      homeContentReady({
        ...waiting,
        settingsFailed: true,
        statusFailed: true,
      }),
    ).toBe(true);
  });

  it('waits for the stored update answer, so its card cannot push the page down later', () => {
    const read = { ...waiting, settings: {}, status: {} };
    expect(homeContentReady({ ...read, updateKnown: false })).toBe(false);
    expect(homeContentReady(read)).toBe(true);
  });

  it('waits for no status where there is none', () => {
    expect(
      homeContentReady({ ...waiting, settings: {}, statusExpected: false }),
    ).toBe(true);
  });
});

describe('afterPaint', () => {
  function frames() {
    const queue = new Map<number, () => void>();
    let next = 0;
    return {
      requestAnimationFrame: (run: () => void) => {
        queue.set(++next, run);
        return next;
      },
      cancelAnimationFrame: (id: number) => void queue.delete(id),
      step() {
        const due = [...queue.values()];
        queue.clear();
        for (const run of due) run();
      },
    };
  }

  it('runs on the second frame', () => {
    const screen = frames();
    const run = vi.fn();
    afterPaint(run, screen);
    screen.step();
    expect(run).not.toHaveBeenCalled();
    screen.step();
    expect(run).toHaveBeenCalledOnce();
  });

  it('can be cancelled between the frames', () => {
    const screen = frames();
    const run = vi.fn();
    const cancel = afterPaint(run, screen);
    screen.step();
    cancel();
    screen.step();
    expect(run).not.toHaveBeenCalled();
  });
});
