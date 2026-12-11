import { readEntry, type Page, type SettingsTopic } from './settingsTopics';

type TopicHistoryLike = {
  pushState(state: unknown, unused: string): void;
  replaceState(state: unknown, unused: string): void;
  go(delta: number): void;
};

/**
 * The history entry of an open Settings topic, and the one way to leave it.
 *
 *   [Home] [Settings list] [Settings + topic] ([+ menu])
 *
 * A traversal is asynchronous: the pop arrives later. Until it does, every
 * further request to leave (a second tap, a second "open Settings" signal)
 * joins the traversal already under way instead of starting another, which
 * would pass the list and land on Home. An open menu sits above the topic
 * entry; leaving closes it and pops both entries in one traversal.
 */
export function createTopicHistory(
  history: TopicHistoryLike,
  menus: { dismiss(): boolean },
) {
  let open = false;
  let leaving = false;
  let next: Page | null = null;

  return {
    isOpen: () => open,
    /** From the list a topic adds an entry; from another topic it takes that topic's entry. */
    open(topic: SettingsTopic) {
      const entry = { odicto: 'settings', topic };
      if (open) history.replaceState(entry, '');
      else history.pushState(entry, '');
      open = true;
    },
    /** Go back to the list. `then` names the tab to open once the list entry is reached. */
    leave(then: Page | null = null) {
      if (!open) return;
      next = then === 'settings' ? null : then;
      if (leaving) return;
      leaving = true;
      history.go(menus.dismiss() ? -2 : -1);
    },
    /** Call for every pop that reaches the page. `then` is the tab to open next, if one waits. */
    popped(state: unknown) {
      const entry = readEntry(state);
      open = entry.topic !== null;
      leaving = false;
      const then = entry.page === 'settings' && !open ? next : null;
      next = null;
      return { ...entry, then };
    },
  };
}
