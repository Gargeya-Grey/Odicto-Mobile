/** Word and character counts for the Home scratchpad. Characters are code points, so an emoji counts once. */
export function textStats(text: string): { words: number; chars: number } {
  const trimmed = text.trim();
  return {
    words: trimmed ? trimmed.split(/\s+/u).length : 0,
    chars: Array.from(text).length,
  };
}

/** "1 word" or "3 words": the unit that follows a mono numeral. */
export const plural = (count: number, one: string, many = `${one}s`) =>
  count === 1 ? one : many;
