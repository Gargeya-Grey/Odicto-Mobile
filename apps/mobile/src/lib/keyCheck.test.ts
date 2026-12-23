import { beforeEach, describe, expect, it, vi } from 'vitest';
import {
  KEY_SOURCE,
  refusalAfterEdit,
  refusalOf,
  saveAfterTest,
  testKeys,
} from './keyCheck';

const works = { verdict: 'works' as const, message: '' };
const wrong = { verdict: 'rejected' as const, message: 'Wrong key.' };
const offline = { verdict: 'unknown' as const, message: 'No connection.' };

describe('testKeys', () => {
  it('asks each provider only about its own key, and never about an empty one', async () => {
    const check = vi.fn(async () => works);
    await expect(
      testKeys({ geminiKey: 'g-1', groqKey: '', openaiKey: 'o-1' }, check),
    ).resolves.toEqual({ rejected: {}, notes: [] });
    expect(check.mock.calls).toEqual([
      [{ provider: 'gemini', key: 'g-1' }],
      [{ provider: 'openai', key: 'o-1' }],
    ]);
  });

  it('asks nobody when no key changed', async () => {
    const check = vi.fn(async () => works);
    await testKeys({}, check);
    expect(check).not.toHaveBeenCalled();
  });

  it('names the refused key and leaves the others alone', async () => {
    const test = await testKeys({ geminiKey: 'g', groqKey: 'q' }, (request) =>
      Promise.resolve(request.provider === 'groq' ? wrong : works),
    );
    expect(test).toEqual({ rejected: { groqKey: 'Wrong key.' }, notes: [] });
  });

  it('never refuses a key it could not test', async () => {
    expect(await testKeys({ groqKey: 'q' }, async () => offline)).toEqual({
      rejected: {},
      notes: ['No connection.'],
    });
    const failed = await testKeys({ groqKey: 'q' }, () =>
      Promise.reject(new Error('not implemented')),
    );
    expect(failed.rejected).toEqual({});
    expect(failed.notes).toEqual(['Odicto could not test the key.']);
  });
});

describe('saveAfterTest', () => {
  const store = vi.fn(async (_note: string) => true);
  beforeEach(() => store.mockClear());

  it('stores nothing at all when one key is refused', async () => {
    await expect(
      saveAfterTest(
        { geminiKey: 'g', groqKey: 'q' },
        async (request) => (request.provider === 'groq' ? wrong : works),
        store,
      ),
    ).resolves.toEqual({
      outcome: 'key-refused',
      rejected: { groqKey: 'Nothing was saved. Wrong key.' },
    });
    expect(store).not.toHaveBeenCalled();
  });

  it('stores a key that nobody could test, and says so', async () => {
    const saved = await saveAfterTest(
      { groqKey: 'q' },
      async () => offline,
      store,
    );
    expect(saved).toEqual({ outcome: 'saved', rejected: {} });
    expect(store).toHaveBeenCalledExactlyOnceWith('No connection.');
  });

  it('stores after the test, once, and without a test when no key changed', async () => {
    const order: string[] = [];
    await saveAfterTest(
      { geminiKey: 'g' },
      async () => {
        order.push('test');
        return works;
      },
      async () => Boolean(order.push('store')),
    );
    expect(order).toEqual(['test', 'store']);
    const check = vi.fn(async () => works);
    await saveAfterTest({}, check, store);
    expect(check).not.toHaveBeenCalled();
    expect(store).toHaveBeenCalledExactlyOnceWith('');
  });

  it('reports a save that failed on the phone', async () => {
    const saved = await saveAfterTest(
      {},
      async () => works,
      async () => false,
    );
    expect(saved.outcome).toBe('failed');
  });
});

describe('refusal', () => {
  it('goes to the first refused row of the page', () => {
    expect(refusalOf({ openaiKey: 'b', groqKey: 'a' }).goTo).toBe('groqKey');
    expect(refusalOf({}).goTo).toBeNull();
  });

  it('never moves to another refused key once the user edits one', () => {
    const both = refusalOf({ geminiKey: 'a', groqKey: 'b' });
    const edited = refusalAfterEdit(both, 'geminiKey');
    expect(edited.goTo).toBeNull();
    expect(edited.messages.geminiKey).toBeUndefined();
    expect(edited.messages.groqKey).toBe('b');
  });
});

describe('KEY_SOURCE', () => {
  it('opens a secure page for every provider', () => {
    for (const { url } of Object.values(KEY_SOURCE))
      expect(new URL(url).protocol).toBe('https:');
  });
});
