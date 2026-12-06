import { describe, expect, it } from 'vitest';
import { plural, textStats } from './textStats';

describe('textStats', () => {
  it('counts nothing in an empty or blank field', () => {
    expect(textStats('')).toEqual({ words: 0, chars: 0 });
    expect(textStats('   \n ')).toEqual({ words: 0, chars: 5 });
  });

  it('splits words on any whitespace', () => {
    expect(textStats('Hello  world\nfrom\tOdicto ')).toEqual({
      words: 4,
      chars: 25,
    });
  });

  it('counts an emoji or Devanagari letter once per code point', () => {
    expect(textStats('hi 👋')).toEqual({ words: 2, chars: 4 });
    expect(textStats('नमस्ते').chars).toBe(6);
  });
});

describe('plural', () => {
  it('picks the unit for a count', () => {
    expect(plural(1, 'word')).toBe('word');
    expect(plural(0, 'word')).toBe('words');
    expect(plural(2, 'match', 'matches')).toBe('matches');
  });
});
