import { describe, expect, it, vi } from 'vitest';
import { KEY_SOURCE, testKeys } from './keyCheck';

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

describe('KEY_SOURCE', () => {
  it('opens a secure page for every provider', () => {
    for (const { url } of Object.values(KEY_SOURCE))
      expect(new URL(url).protocol).toBe('https:');
  });
});
