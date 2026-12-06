import type { OdictoVoicePlugin, PersonalWordsResult } from '../native/voice';

/** Shortest and longest words the native PersonalDictionary accepts. */
export const MIN_PERSONAL_WORD = 2;
export const MAX_PERSONAL_WORD = 32;

const WORD = /^[A-Za-z]+(?:'[A-Za-z]+)?$/;

const sameWord = (a: string, b: string) =>
  a.localeCompare(b, undefined, { sensitivity: 'base' }) === 0;

export type WordCheck = { word: string } | { error: string };

/** Checks one typed word before it goes to the device dictionary (matches PersonalDictionary.normalize). */
export function checkPersonalWord(
  raw: string,
  existing: readonly string[],
): WordCheck {
  const word = raw.trim().replace(/’/g, "'");
  if (!word) return { error: 'Type a word to add.' };
  if (/\s/u.test(word)) return { error: 'Add one word at a time.' };
  if (word.length < MIN_PERSONAL_WORD || word.length > MAX_PERSONAL_WORD)
    return {
      error: `Use ${MIN_PERSONAL_WORD} to ${MAX_PERSONAL_WORD} letters.`,
    };
  if (!WORD.test(word))
    return {
      error: 'Use English letters (A–Z). One inner apostrophe is fine.',
    };
  if (existing.some((saved) => sameWord(saved, word)))
    return { error: `${word} is already saved.` };
  return { word };
}

/** Alphabetical, ignoring case, without blanks or repeats. */
export function sortPersonalWords(words: unknown): string[] {
  if (!Array.isArray(words)) return [];
  const unique: string[] = [];
  for (const value of words) {
    if (typeof value !== 'string' || !value.trim()) continue;
    if (!unique.some((saved) => sameWord(saved, value))) unique.push(value);
  }
  return unique.sort((a, b) =>
    a.localeCompare(b, undefined, { sensitivity: 'base' }),
  );
}

export type WordsApi = Pick<
  OdictoVoicePlugin,
  | 'personalWords'
  | 'addPersonalWord'
  | 'removePersonalWord'
  | 'clearPersonalWords'
>;

export type WordsOutcome =
  { kind: 'ok'; words: string[] } | { kind: 'unavailable' } | { kind: 'error' };

/** Capacitor rejects a method the native build lacks with code UNIMPLEMENTED. */
function isUnimplemented(error: unknown): boolean {
  if (!error || typeof error !== 'object') return false;
  const { code, message } = error as { code?: unknown; message?: unknown };
  return (
    code === 'UNIMPLEMENTED' ||
    (typeof message === 'string' && /not implemented/i.test(message))
  );
}

/**
 * Runs one personal-dictionary call. A missing method (web, older native
 * builds) reads as `unavailable`, not as an error.
 */
export async function callPersonalWords(
  api: WordsApi,
  call:
    | { method: 'personalWords' | 'clearPersonalWords' }
    | { method: 'addPersonalWord' | 'removePersonalWord'; word: string },
): Promise<WordsOutcome> {
  const fn = api[call.method] as
    ((args?: { word: string }) => Promise<PersonalWordsResult>) | undefined;
  if (typeof fn !== 'function') return { kind: 'unavailable' };
  try {
    const result =
      'word' in call
        ? await fn.call(api, { word: call.word })
        : await fn.call(api);
    return { kind: 'ok', words: sortPersonalWords(result?.words) };
  } catch (error) {
    return isUnimplemented(error) ? { kind: 'unavailable' } : { kind: 'error' };
  }
}
