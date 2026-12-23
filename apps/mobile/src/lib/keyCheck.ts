import type { KeyCheck } from '../native/voice';

export type KeyName = 'geminiKey' | 'groqKey' | 'openrouterKey' | 'openaiKey';
export type KeyValues = Partial<Record<KeyName, string>>;

/** Where a user gets each key. `page` is the name the link shows. */
export const KEY_SOURCE: Record<
  KeyName,
  { provider: KeyCheck['provider']; page: string; url: string }
> = {
  geminiKey: {
    provider: 'gemini',
    page: 'Google AI Studio',
    url: 'https://aistudio.google.com/apikey',
  },
  groqKey: {
    provider: 'groq',
    page: 'Groq Console',
    url: 'https://console.groq.com/keys',
  },
  openrouterKey: {
    provider: 'openrouter',
    page: 'OpenRouter',
    url: 'https://openrouter.ai/keys',
  },
  openaiKey: {
    provider: 'openai',
    page: 'OpenAI',
    url: 'https://platform.openai.com/api-keys',
  },
};

export type KeyTest = {
  /** Keys that their provider refused, with the line to show at the field. */
  rejected: KeyValues;
  /** What could not be tested, in words. Such a key is still saved. */
  notes: string[];
};

/**
 * Test each new key with its own provider before it is saved. Only a clear
 * "wrong key" stops the save: a phone that is offline, or a busy provider,
 * must not keep a good key out.
 */
export async function testKeys(
  keys: KeyValues,
  check: (request: {
    provider: KeyCheck['provider'];
    key: string;
  }) => Promise<KeyCheck['result']>,
): Promise<KeyTest> {
  const names = (Object.keys(keys) as KeyName[]).filter((name) => keys[name]);
  const results = await Promise.all(
    names.map((name) =>
      check({
        provider: KEY_SOURCE[name].provider,
        key: keys[name] as string,
      }).catch((): KeyCheck['result'] => ({
        verdict: 'unknown',
        message: 'Odicto could not test the key.',
      })),
    ),
  );
  const test: KeyTest = { rejected: {}, notes: [] };
  results.forEach(({ verdict, message }, index) => {
    if (verdict === 'rejected') test.rejected[names[index]] = message;
    else if (verdict === 'unknown') test.notes.push(message);
  });
  return test;
}

/** `key-refused`: a provider said that a new key is wrong, so nothing was saved. */
export type SaveOutcome = 'saved' | 'failed' | 'key-refused';

/**
 * Test the new keys, then `store` everything, or nothing at all when one key
 * was refused. `store` gets the words about keys that were not confirmed.
 */
export async function saveAfterTest(
  keys: KeyValues,
  check: Parameters<typeof testKeys>[1],
  store: (note: string) => Promise<boolean>,
): Promise<{ outcome: SaveOutcome; rejected: KeyValues }> {
  const { rejected, notes } = await testKeys(keys, check);
  const names = Object.keys(rejected) as KeyName[];
  if (names.length > 0)
    return {
      outcome: 'key-refused',
      rejected: Object.fromEntries(
        names.map((name) => [name, `Nothing was saved. ${rejected[name]}`]),
      ),
    };
  const stored = await store(notes.join(' '));
  return { outcome: stored ? 'saved' : 'failed', rejected: {} };
}

/** What the key rows show after a refusal: a message per key, and the one row to go to. */
export type Refusal = { messages: KeyValues; goTo: KeyName | null };
export const NO_REFUSAL: Refusal = { messages: {}, goTo: null };

/** Go to the first refused row, in the order of the page. */
export function refusalOf(rejected: KeyValues): Refusal {
  const names = Object.keys(KEY_SOURCE) as KeyName[];
  return {
    messages: rejected,
    goTo: names.find((name) => rejected[name]) ?? null,
  };
}

/**
 * A changed key loses its message. The user is typing by then, so no row is
 * gone to any more: the cursor must never move into another key's field.
 */
export function refusalAfterEdit(refusal: Refusal, name: KeyName): Refusal {
  return {
    messages: { ...refusal.messages, [name]: undefined },
    goTo: null,
  };
}
