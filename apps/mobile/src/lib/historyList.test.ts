import { describe, expect, it } from 'vitest';
import type { HistoryItem } from '../native/voice';
import { createHistoryList, type HistoryList } from './historyList';

const item = (id: string, createdAt: number): HistoryItem => ({
  id,
  text: `text ${id}`,
  outcome: 'confirmed',
  createdAt,
});

/** A native store whose every call waits until the test answers it. */
function harness() {
  const calls: {
    name: string;
    id?: string;
    resolve: (entries?: HistoryItem[]) => void;
    reject: () => void;
  }[] = [];
  const call = (name: string, id?: string) =>
    new Promise<{ entries: HistoryItem[] }>((resolve, reject) => {
      calls.push({
        name,
        id,
        resolve: (entries = []) => resolve({ entries }),
        reject: () => reject(new Error('native')),
      });
    });
  let list: HistoryList = { entries: null, failed: false };
  const history = createHistoryList(
    {
      history: () => call('history'),
      deleteHistory: async ({ id }) => void (await call('delete', id)),
      clearHistory: async () => void (await call('clear')),
    },
    (next) => (list = next),
  );
  return {
    history,
    calls,
    ids: () => list.entries?.map((entry) => entry.id) ?? null,
    failed: () => list.failed,
  };
}
const settle = () => new Promise((resolve) => setTimeout(resolve, 0));
/** Loads `a` (newer) and `b` into a fresh harness. */
async function loaded() {
  const h = harness();
  void h.history.load();
  h.calls[0].resolve([item('b', 1), item('a', 2)]);
  await settle();
  return h;
}

describe('history list', () => {
  it('reads newest first', async () => {
    expect((await loaded()).ids()).toEqual(['a', 'b']);
  });

  it('counts only the newest read', async () => {
    const h = harness();
    void h.history.load();
    void h.history.load();
    h.calls[1].resolve([item('new', 2)]);
    h.calls[0].resolve([item('old', 1)]);
    await settle();
    expect(h.ids()).toEqual(['new']);
  });

  it('keeps the older list when a read fails, and says it failed', async () => {
    const h = await loaded();
    void h.history.load();
    h.calls[1].reject();
    await settle();
    expect(h.ids()).toEqual(['a', 'b']);
    expect(h.failed()).toBe(true);
    void h.history.load();
    h.calls[2].resolve([item('a', 2)]);
    await settle();
    expect(h.failed()).toBe(false);
  });

  it('does not call a failed first read an empty history, and loads again on retry', async () => {
    const h = harness();
    void h.history.load();
    h.calls[0].reject();
    await settle();
    expect(h.ids()).toBeNull();
    expect(h.failed()).toBe(true);
    void h.history.load();
    expect(h.failed()).toBe(false);
  });

  it('removes a deleted row at once, and a read that began before cannot bring it back', async () => {
    const h = await loaded();
    void h.history.load();
    const deleted = h.history.remove('a');
    expect(h.ids()).toEqual(['b']);
    expect(h.calls[2]).toMatchObject({ name: 'delete', id: 'a' });
    h.calls[1].resolve([item('a', 2), item('b', 1)]);
    await settle();
    expect(h.ids()).toEqual(['b']);
    h.calls[2].resolve();
    await expect(deleted).resolves.toBe(true);
    expect(h.ids()).toEqual(['b']);
  });

  // The phone hands over the newest 200, so an older one moves up.
  it('reads again after a delete, so an older dictation takes the free place', async () => {
    const h = await loaded();
    const deleted = h.history.remove('a');
    h.calls[1].resolve();
    await expect(deleted).resolves.toBe(true);
    expect(h.calls[2]).toMatchObject({ name: 'history' });
    h.calls[2].resolve([item('b', 1), item('older', 0)]);
    await settle();
    expect(h.ids()).toEqual(['b', 'older']);
  });

  it('puts the row back in its place when the delete fails', async () => {
    const h = await loaded();
    const deleted = h.history.remove('a');
    h.calls[1].reject();
    await expect(deleted).resolves.toBe(false);
    expect(h.ids()).toEqual(['a', 'b']);
  });

  it('clears the list at once, then reads what the phone still has', async () => {
    const h = await loaded();
    void h.history.load();
    const cleared = h.history.clear();
    expect(h.ids()).toEqual([]);
    h.calls[2].resolve();
    await expect(cleared).resolves.toBe(true);
    h.calls[1].resolve([item('a', 2)]);
    h.calls[3].resolve([item('c', 3)]);
    await settle();
    expect(h.ids()).toEqual(['c']);
  });

  it('brings every row back when clearing fails', async () => {
    const h = await loaded();
    const cleared = h.history.clear();
    h.calls[1].reject();
    await expect(cleared).resolves.toBe(false);
    expect(h.ids()).toEqual(['a', 'b']);
  });

  it('ignores a read that answers after it was cancelled', async () => {
    const h = harness();
    void h.history.load();
    h.history.cancel();
    h.calls[0].resolve([item('a', 1)]);
    await settle();
    expect(h.ids()).toBeNull();
  });
});
