import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import {
  APPEARANCE_STORAGE_KEY,
  applyTheme,
  nextAppearanceFromTheme,
  parseAppearance,
  readStoredAppearance,
  resolveTheme,
  storeAppearance,
  THEME_COLORS,
} from './theme';

const memory = (initial?: string) => {
  const data = new Map<string, string>();
  if (initial !== undefined) data.set(APPEARANCE_STORAGE_KEY, initial);
  return {
    data,
    getItem: (key: string) => data.get(key) ?? null,
    setItem: (key: string, value: string) => void data.set(key, value),
  };
};

const broken = {
  getItem: () => {
    throw new Error('blocked');
  },
  setItem: () => {
    throw new Error('quota');
  },
};

describe('resolveTheme', () => {
  it('follows the phone for system', () => {
    expect(resolveTheme('system', true)).toBe('dark');
    expect(resolveTheme('system', false)).toBe('light');
  });

  it('ignores the phone for an explicit choice', () => {
    expect(resolveTheme('light', true)).toBe('light');
    expect(resolveTheme('light', false)).toBe('light');
    expect(resolveTheme('dark', true)).toBe('dark');
    expect(resolveTheme('dark', false)).toBe('dark');
  });
});

describe('nextAppearanceFromTheme', () => {
  it('always picks the mode that is not showing', () => {
    expect(nextAppearanceFromTheme('dark')).toBe('light');
    expect(nextAppearanceFromTheme('light')).toBe('dark');
  });
});

describe('parseAppearance', () => {
  it('keeps the three known values', () => {
    expect(parseAppearance('system')).toBe('system');
    expect(parseAppearance('light')).toBe('light');
    expect(parseAppearance('dark')).toBe('dark');
  });

  it('turns anything else into system', () => {
    expect(parseAppearance(null)).toBe('system');
    expect(parseAppearance(undefined)).toBe('system');
    expect(parseAppearance('')).toBe('system');
    expect(parseAppearance('DARK')).toBe('system');
    expect(parseAppearance('sepia')).toBe('system');
    expect(parseAppearance(1)).toBe('system');
    expect(parseAppearance({})).toBe('system');
  });
});

describe('THEME_COLORS', () => {
  it('has one hex colour per theme', () => {
    expect(Object.keys(THEME_COLORS).sort()).toEqual(['dark', 'light']);
    expect(THEME_COLORS.dark).toBe('#0e1412');
    expect(THEME_COLORS.light).toBe('#f6f7f4');
  });
});

describe('stored appearance', () => {
  it('defaults to system when nothing is saved', () => {
    expect(readStoredAppearance(memory())).toBe('system');
    expect(readStoredAppearance(undefined)).toBe('system');
  });

  it('round-trips under the shared key', () => {
    const storage = memory();
    expect(storeAppearance('light', storage)).toBe(true);
    expect(storage.data.get('odicto-appearance')).toBe('light');
    expect(readStoredAppearance(storage)).toBe('light');
  });

  it('ignores a value it does not know', () => {
    expect(readStoredAppearance(memory('sepia'))).toBe('system');
  });

  it('survives a storage that throws', () => {
    expect(readStoredAppearance(broken)).toBe('system');
    expect(storeAppearance('dark', broken)).toBe(false);
  });
});

/**
 * A phone needs about a tenth of a second to paint the whole page in its new
 * colours for the first time. A circle whose clock runs meanwhile jumps
 * half-way over the screen.
 */
describe('the circle that shows the new theme', () => {
  let frames: FrameRequestCallback[];
  let circles: { running: boolean; from: string; to: string }[];
  const nextFrame = () => frames.splice(0).forEach((frame) => frame(0));
  const painted = () => new Promise((done) => setTimeout(done));

  beforeEach(() => {
    frames = [];
    circles = [];
    vi.stubGlobal('window', {
      innerWidth: 360,
      innerHeight: 780,
      matchMedia: () => ({ matches: true }),
      clearTimeout,
    });
    vi.stubGlobal('requestAnimationFrame', (frame: FrameRequestCallback) =>
      frames.push(frame),
    );
    vi.stubGlobal('document', {
      documentElement: {
        dataset: { theme: 'dark' },
        classList: { remove: () => undefined },
        animate: ({ clipPath: [from, to] }: { clipPath: string[] }) => {
          const circle = { running: true, from: from!, to: to! };
          circles.push(circle);
          return {
            play: () => void (circle.running = true),
            pause: () => void (circle.running = false),
            cancel: () => void (circle.running = false),
          };
        },
      },
      querySelector: () => null,
      startViewTransition: (update: () => void) => {
        update();
        return {
          ready: Promise.resolve(),
          finished: new Promise(() => undefined),
          skipTransition: () => undefined,
        };
      },
    });
  });
  afterEach(() => {
    applyTheme('dark');
    vi.unstubAllGlobals();
  });

  it('covers the button at once, and grows when the new colours are painted', async () => {
    applyTheme('light', { origin: { x: 310, y: 58 }, animate: true });
    await painted();
    expect(circles).toEqual([
      {
        running: false,
        from: 'circle(28px at 310px 58px)',
        to: `circle(${Math.hypot(310, 722)}px at 310px 58px)`,
      },
    ]);
    nextFrame();
    expect(circles[0]!.running).toBe(false);
    nextFrame();
    expect(circles[0]!.running).toBe(true);
  });

  it('does not come back when the theme is changed again before that', async () => {
    applyTheme('light', { origin: { x: 310, y: 58 }, animate: true });
    await painted();
    applyTheme('dark');
    nextFrame();
    nextFrame();
    expect(circles.map((circle) => circle.running)).toEqual([false]);
  });
});
