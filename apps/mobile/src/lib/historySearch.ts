/** The native history keeps this many entries. */
export const HISTORY_LIMIT = 30;

/** Lower case without accents, so "cafe" finds "Café". */
const fold = (text: string) =>
  text.normalize('NFD').replace(/\p{M}/gu, '').toLocaleLowerCase();

/**
 * Entries whose text holds every term of the query, in any order. The search
 * runs on this device only; nothing is sent or stored.
 */
export function filterHistory<T extends { text: string }>(
  entries: readonly T[],
  query: string,
): T[] {
  const terms = fold(query).split(/\s+/u).filter(Boolean);
  if (terms.length === 0) return [...entries];
  return entries.filter((entry) => {
    const text = fold(entry.text);
    return terms.every((term) => text.includes(term));
  });
}
