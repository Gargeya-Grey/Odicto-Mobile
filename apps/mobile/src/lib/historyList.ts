import type { HistoryItem, OdictoVoicePlugin } from '../native/voice';

export type HistoryList = {
  /** Newest first; null until a read has worked. */
  entries: HistoryItem[] | null;
  /** The newest read failed. An older list stays. */
  failed: boolean;
};

export const NO_HISTORY: HistoryList = { entries: null, failed: false };

type Native = Pick<
  OdictoVoicePlugin,
  'history' | 'deleteHistory' | 'clearHistory'
>;

/**
 * The one copy of the local history that Home and History share.
 *
 * Only the newest read counts. A deleted row leaves the screen at once and
 * stays hidden, so a read that began earlier cannot bring it back; a delete
 * that fails shows it again.
 */
export function createHistoryList(
  native: Native,
  changed: (list: HistoryList) => void,
) {
  let rows: HistoryItem[] | null = null;
  let failed = false;
  let newest = 0;
  const hidden = new Set<string>();
  const publish = () =>
    changed({
      entries: rows?.filter((row) => !hidden.has(row.id)) ?? null,
      failed,
    });

  async function load() {
    newest += 1;
    const mine = newest;
    // With nothing on screen, a retry reads as loading, not as still failed.
    if (rows === null && failed) {
      failed = false;
      publish();
    }
    try {
      const { entries } = await native.history();
      if (mine !== newest) return;
      rows = [...entries].sort((a, b) => b.createdAt - a.createdAt);
      failed = false;
    } catch {
      if (mine !== newest) return;
      failed = true;
    }
    publish();
  }

  /** Hide `ids`, then run `erase`; show them again when it fails. */
  async function drop(ids: string[], erase: () => Promise<void>) {
    for (const id of ids) hidden.add(id);
    publish();
    try {
      await erase();
    } catch {
      for (const id of ids) hidden.delete(id);
      publish();
      return false;
    }
    rows = rows?.filter((row) => !ids.includes(row.id)) ?? null;
    publish();
    return true;
  }

  /** Read what the phone holds now; an older read is out of date. */
  const reload = (done: boolean) => {
    if (done) void load();
    return done;
  };

  return {
    load,
    /** Ignore any read still under way. */
    cancel() {
      newest += 1;
    },
    /** The phone gives the newest ones only, so an older one can move up. */
    remove: async (id: string) =>
      reload(await drop([id], () => native.deleteHistory({ id }))),
    async clear() {
      const shown = (rows ?? []).filter((row) => !hidden.has(row.id));
      return reload(
        await drop(
          shown.map((row) => row.id),
          () => native.clearHistory(),
        ),
      );
    },
  };
}
