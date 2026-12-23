import { describe, expect, it } from 'vitest';
import { followKeyboard } from './keyboardInset';

/** A phone's page. Heights are in CSS pixels, as an S24 Ultra reports them. */
function phone(innerHeight: number, withView = true) {
  const view = Object.assign(new EventTarget(), {
    height: innerHeight,
    offsetTop: 0,
  });
  const page = { innerHeight, visualViewport: withView ? view : null };
  const style = new Map<string, string>();
  const root = {
    style: {
      setProperty: (name: string, value: string | null) =>
        void style.set(name, value ?? ''),
    },
  };
  let grew = 0;
  const stop = followKeyboard(page, root, () => void grew++);
  return {
    page,
    view,
    stop,
    hidden: () => style.get('--v-keyboard'),
    top: () => style.get('--v-view-top'),
    resized: () => grew,
    change: (next: { height?: number; offsetTop?: number }) => {
      Object.assign(view, next);
      view.dispatchEvent(
        new Event(next.height === undefined ? 'scroll' : 'resize'),
      );
    },
  };
}

describe('followKeyboard', () => {
  it('knows how much of the page the keyboard hides', () => {
    const s24 = phone(891);
    expect(s24.hidden()).toBe('0px');
    s24.change({ height: 748 });
    expect(s24.hidden()).toBe('143px');
    s24.change({ height: 485 });
    expect(s24.hidden()).toBe('406px');
    s24.change({ height: 891 });
    expect(s24.hidden()).toBe('0px');
  });

  it('keeps the place above the keys and under the clock while the user scrolls', () => {
    const s24 = phone(891);
    s24.change({ height: 748 });
    expect(s24.top()).toBe('0px');
    s24.change({ offsetTop: 100 });
    expect(s24.hidden()).toBe('43px');
    expect(s24.top()).toBe('100px');
    s24.change({ offsetTop: 143 });
    expect(s24.hidden()).toBe('0px');
    expect(s24.top()).toBe('143px');
  });

  it('stays at zero where the page itself gets smaller, as before Android 15', () => {
    const old = phone(740);
    old.page.innerHeight = 420;
    old.change({ height: 420 });
    expect(old.hidden()).toBe('0px');
  });

  it('tells when the room changed, and not when the user scrolls', () => {
    const s24 = phone(891);
    expect(s24.resized()).toBe(0);
    s24.change({ height: 748 });
    s24.change({ offsetTop: 100 });
    s24.change({ height: 485 });
    expect(s24.resized()).toBe(2);
  });

  it('stops when the page goes', () => {
    const s24 = phone(891);
    s24.stop();
    s24.change({ height: 748 });
    expect(s24.hidden()).toBe('0px');
    expect(s24.resized()).toBe(0);
  });

  it('leaves the page alone on a web view that cannot tell', () => {
    const old = phone(740, false);
    expect(old.hidden()).toBeUndefined();
    old.stop();
  });
});
