import { describe, expect, it } from 'vitest';
import {
  callPersonalWords,
  checkPersonalWord,
  MAX_PERSONAL_WORD,
  sortPersonalWords,
  type WordsApi,
} from './personalWords';

describe('checkPersonalWord', () => {
  it('accepts names, Hinglish and product terms', () => {
    expect(checkPersonalWord('  Odicto ', [])).toEqual({ word: 'Odicto' });
    expect(checkPersonalWord('accha', [])).toEqual({ word: 'accha' });
    expect(checkPersonalWord("O'Neil", [])).toEqual({ word: "O'Neil" });
    expect(checkPersonalWord('O’Neil', [])).toEqual({ word: "O'Neil" });
  });

  it('refuses blanks, phrases, non-ASCII, hyphens, single letters and long words', () => {
    expect(checkPersonalWord('   ', [])).toEqual({
      error: 'Type a word to add.',
    });
    expect(checkPersonalWord('New York', [])).toEqual({
      error: 'Add one word at a time.',
    });
    expect(checkPersonalWord('x', [])).toHaveProperty('error');
    expect(checkPersonalWord('Wi-Fi', [])).toHaveProperty('error');
    expect(checkPersonalWord('नमस्ते', [])).toHaveProperty('error');
    expect(checkPersonalWord('a+b', [])).toHaveProperty('error');
    expect(checkPersonalWord('--', [])).toHaveProperty('error');
    expect(
      checkPersonalWord('x'.repeat(MAX_PERSONAL_WORD + 1), []),
    ).toHaveProperty('error');
    expect(checkPersonalWord('x'.repeat(MAX_PERSONAL_WORD), [])).toEqual({
      word: 'x'.repeat(MAX_PERSONAL_WORD),
    });
  });

  it('refuses a word already saved, ignoring case', () => {
    expect(checkPersonalWord('odicto', ['Odicto'])).toEqual({
      error: 'odicto is already saved.',
    });
  });
});

describe('sortPersonalWords', () => {
  it('sorts, drops blanks, repeats and non-strings', () => {
    expect(
      sortPersonalWords(['zebra', 'Asha', '', 'asha', 3, null, 'mango']),
    ).toEqual(['Asha', 'mango', 'zebra']);
    expect(sortPersonalWords(undefined)).toEqual([]);
  });
});

describe('callPersonalWords', () => {
  it('reads a missing method as unavailable', async () => {
    await expect(
      callPersonalWords({}, { method: 'personalWords' }),
    ).resolves.toEqual({ kind: 'unavailable' });
  });

  it('reads an UNIMPLEMENTED rejection as unavailable', async () => {
    const api: WordsApi = {
      personalWords: () =>
        Promise.reject(
          Object.assign(new Error('not implemented'), {
            code: 'UNIMPLEMENTED',
          }),
        ),
    };
    await expect(
      callPersonalWords(api, { method: 'personalWords' }),
    ).resolves.toEqual({ kind: 'unavailable' });
  });

  it('reports other failures as errors', async () => {
    const api: WordsApi = {
      clearPersonalWords: () => Promise.reject(new Error('disk full')),
    };
    await expect(
      callPersonalWords(api, { method: 'clearPersonalWords' }),
    ).resolves.toEqual({ kind: 'error' });
  });

  it('passes the word and keeps the plugin as `this`', async () => {
    const seen: string[] = [];
    const api = {
      words: ['Odicto'],
      addPersonalWord(this: { words: string[] }, args: { word: string }) {
        seen.push(args.word);
        this.words.push(args.word);
        return Promise.resolve({ words: [...this.words] });
      },
    };
    await expect(
      callPersonalWords(api as unknown as WordsApi, {
        method: 'addPersonalWord',
        word: 'accha',
      }),
    ).resolves.toEqual({ kind: 'ok', words: ['accha', 'Odicto'] });
    expect(seen).toEqual(['accha']);
  });
});
