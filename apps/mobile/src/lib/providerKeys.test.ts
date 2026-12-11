import { describe, expect, it } from 'vitest';
import { missingKeyLine, requiredKeys } from './providerKeys';

const none = {
  mode: 'raw' as const,
  provider: 'gemini' as const,
  liveProvider: 'gemini' as const,
  speechProvider: 'gemini' as const,
  geminiKeySet: false,
  groqKeySet: false,
  openrouterKeySet: false,
  openaiKeySet: false,
};

describe('requiredKeys', () => {
  it('needs the Gemini key for Raw and for the speech step of AI', () => {
    expect(requiredKeys({ ...none, mode: 'raw' })).toEqual(['Gemini']);
    expect(requiredKeys({ ...none, mode: 'ai' })).toEqual(['Gemini']);
  });

  it('adds the answer provider key when AI answers through OpenRouter', () => {
    expect(
      requiredKeys({ ...none, mode: 'ai', provider: 'openrouter' }),
    ).toEqual(['Gemini', 'OpenRouter']);
  });

  it('needs the Groq key for speech when Groq is the speech engine', () => {
    const groq = { ...none, speechProvider: 'groq' as const };
    expect(requiredKeys({ ...groq, mode: 'raw' })).toEqual(['Groq']);
    expect(requiredKeys({ ...groq, mode: 'ai' })).toEqual(['Groq', 'Gemini']);
    expect(
      requiredKeys({ ...groq, mode: 'ai', provider: 'openrouter' }),
    ).toEqual(['Groq', 'OpenRouter']);
  });

  it('leaves Live to its own provider, whatever the speech engine', () => {
    const groq = { ...none, speechProvider: 'groq' as const };
    expect(requiredKeys({ ...groq, mode: 'live' })).toEqual(['Gemini']);
    expect(
      requiredKeys({ ...groq, mode: 'live', liveProvider: 'openai' }),
    ).toEqual(['OpenAI']);
  });

  it('needs the key of the Live provider', () => {
    expect(requiredKeys({ ...none, mode: 'live' })).toEqual(['Gemini']);
    expect(
      requiredKeys({ ...none, mode: 'live', liveProvider: 'openai' }),
    ).toEqual(['OpenAI']);
  });
});

describe('missingKeyLine', () => {
  it('waits for the settings to load', () => {
    expect(missingKeyLine(null)).toBeNull();
  });

  it('asks for the Gemini key in Raw until it is saved', () => {
    expect(missingKeyLine(none)).toBe(
      'Raw needs your Gemini key. Save it below.',
    );
    expect(missingKeyLine({ ...none, geminiKeySet: true })).toBeNull();
  });

  it('asks for a Groq key only while Groq is the speech engine', () => {
    for (const mode of ['raw', 'ai', 'live'] as const) {
      expect(missingKeyLine({ ...none, mode })).not.toMatch(/groq/i);
    }
    const groq = { ...none, speechProvider: 'groq' as const };
    expect(missingKeyLine(groq)).toBe(
      'Raw needs your Groq key. Save it below.',
    );
    expect(missingKeyLine({ ...groq, mode: 'ai' })).toBe(
      'AI needs your Groq and Gemini key. Save it below.',
    );
    expect(missingKeyLine({ ...groq, groqKeySet: true })).toBeNull();
    expect(
      missingKeyLine({ ...groq, groqKeySet: true, geminiKeySet: true }),
    ).toBeNull();
  });

  it('names every missing key in AI mode', () => {
    expect(
      missingKeyLine({ ...none, mode: 'ai', provider: 'openrouter' }),
    ).toBe('AI needs your Gemini and OpenRouter key. Save it below.');
    expect(
      missingKeyLine({
        ...none,
        mode: 'ai',
        provider: 'openrouter',
        geminiKeySet: true,
      }),
    ).toBe('AI needs your OpenRouter key. Save it below.');
  });

  it('checks the OpenAI key for OpenAI Live', () => {
    expect(
      missingKeyLine({
        ...none,
        mode: 'live',
        liveProvider: 'openai',
        geminiKeySet: true,
      }),
    ).toBe('Live needs your OpenAI key. Save it below.');
  });
});
