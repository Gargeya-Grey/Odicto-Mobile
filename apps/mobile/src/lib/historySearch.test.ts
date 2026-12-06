import { describe, expect, it } from 'vitest';
import { filterHistory, HISTORY_LIMIT } from './historySearch';

const entries = [
  { id: '1', text: 'Meet at the Café at five' },
  { id: '2', text: 'Send the invoice to Asha' },
  { id: '3', text: 'kal milte hain, asha' },
];

describe('filterHistory', () => {
  it('returns every entry for a blank query', () => {
    expect(filterHistory(entries, '')).toEqual(entries);
    expect(filterHistory(entries, '   ')).toEqual(entries);
  });

  it('ignores case and accents', () => {
    expect(filterHistory(entries, 'cafe').map((e) => e.id)).toEqual(['1']);
    expect(filterHistory(entries, 'ASHA').map((e) => e.id)).toEqual(['2', '3']);
  });

  it('needs every term, in any order', () => {
    expect(filterHistory(entries, 'asha invoice').map((e) => e.id)).toEqual([
      '2',
    ]);
    expect(filterHistory(entries, 'asha zebra')).toEqual([]);
  });

  it('does not change the list it reads', () => {
    const copy = [...entries];
    filterHistory(entries, 'asha');
    expect(entries).toEqual(copy);
  });
});

describe('HISTORY_LIMIT', () => {
  it('matches the native history size', () => {
    expect(HISTORY_LIMIT).toBe(30);
  });
});
