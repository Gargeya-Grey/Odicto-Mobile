import { describe, expect, it } from 'vitest';
import { createMenuHistory } from './menuHistory';
import { createTopicHistory } from './topicHistory';

/** A session history stack. Traversals run later, like a browser, then fire popstate. */
function fakeBrowser() {
  const stack: unknown[] = [null, { odicto: 'settings' }];
  let index = 1;
  const queue: number[] = [];
  const seen: ReturnType<typeof topics.popped>[] = [];
  const history = {
    get state() {
      return stack[index];
    },
    pushState(state: unknown) {
      stack.length = index + 1;
      stack.push(state);
      index += 1;
    },
    replaceState(state: unknown) {
      stack[index] = state;
    },
    go(delta: number) {
      queue.push(delta);
    },
    back() {
      queue.push(-1);
    },
  };
  const menus = createMenuHistory(history);
  const topics = createTopicHistory(history, menus);
  return {
    menus,
    topics,
    /** Run the queued traversals. The page sees a pop only when the menu layer lets it through. */
    settle() {
      while (queue.length) {
        index = Math.max(0, index + (queue.shift() ?? 0));
        if (!menus.handlePop({ state: stack[index] }))
          seen.push(topics.popped(stack[index]));
      }
    },
    /** The user's back press. */
    press() {
      queue.push(-1);
      this.settle();
    },
    at: () => stack[index],
    seen,
  };
}

const list = { odicto: 'settings' };

describe('topic history', () => {
  it('goes topic, list, Home on back presses', () => {
    const browser = fakeBrowser();
    browser.topics.open('keys');
    expect(browser.topics.isOpen()).toBe(true);
    browser.press();
    expect(browser.seen.at(-1)).toEqual({
      page: 'settings',
      topic: null,
      then: null,
    });
    expect(browser.topics.isOpen()).toBe(false);
    browser.press();
    expect(browser.seen.at(-1)).toMatchObject({ page: 'home' });
  });

  it('gives a second topic the first topic entry', () => {
    const browser = fakeBrowser();
    browser.topics.open('speech');
    browser.topics.open('keys');
    expect(browser.at()).toEqual({ odicto: 'settings', topic: 'keys' });
    browser.press();
    expect(browser.at()).toEqual(list);
  });

  it('opens the tapped tab after the list entry is reached', () => {
    const browser = fakeBrowser();
    browser.topics.open('ai');
    browser.topics.leave('history');
    browser.settle();
    expect(browser.at()).toEqual(list);
    expect(browser.seen).toEqual([
      { page: 'settings', topic: null, then: 'history' },
    ]);
  });

  it('stays on the list when leaving is requested twice before the pop', () => {
    const browser = fakeBrowser();
    browser.topics.open('ai');
    browser.topics.leave();
    browser.topics.leave();
    browser.settle();
    expect(browser.at()).toEqual(list);
    expect(browser.seen).toHaveLength(1);
    browser.topics.leave();
    browser.settle();
    expect(browser.at()).toEqual(list);
  });

  it('closes an open menu and still reaches the list with the tab', () => {
    const browser = fakeBrowser();
    browser.topics.open('ai');
    let menuOpen = true;
    browser.menus.open(() => {
      menuOpen = false;
    });
    browser.topics.leave('history');
    browser.settle();
    expect(menuOpen).toBe(false);
    expect(browser.at()).toEqual(list);
    expect(browser.seen).toEqual([
      { page: 'settings', topic: null, then: 'history' },
    ]);
    browser.press();
    expect(browser.seen.at(-1)).toMatchObject({ page: 'home', then: null });
  });

  it('lets a menu that closes itself finish before the topic leaves', () => {
    const browser = fakeBrowser();
    browser.topics.open('live');
    const entry = browser.menus.open(() => {});
    entry.release();
    browser.topics.leave('home');
    browser.settle();
    expect(browser.at()).toEqual(list);
    expect(browser.seen).toEqual([
      { page: 'settings', topic: null, then: 'home' },
    ]);
  });

  it('drops a waiting tab when a back press lands somewhere else', () => {
    const browser = fakeBrowser();
    browser.topics.open('ai');
    browser.press();
    browser.press();
    browser.topics.leave('history');
    expect(browser.seen.at(-1)).toMatchObject({ page: 'home', then: null });
  });
});
