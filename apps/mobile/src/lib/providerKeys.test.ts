import { describe, expect, it } from 'vitest';
import {
  missingKeyLine,
  requiredKeys,
  showLegacyGroqKey,
} from './providerKeys';

const none = {
  mode: 'raw' as const,
  provider: 'gemini' as const,
  liveProvider: 'gemini' as const,
  geminiKeySet: false,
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

  it('never asks for a Groq key, saved or not', () => {
    for (const mode of ['raw', 'ai', 'live'] as const) {
      expect(missingKeyLine({ ...none, mode })).not.toMatch(/groq/i);
    }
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

describe('showLegacyGroqKey', () => {
  it('shows the Groq row only while a Groq key is saved', () => {
    expect(showLegacyGroqKey(null)).toBe(false);
    expect(showLegacyGroqKey({ groqKeySet: false })).toBe(false);
    expect(showLegacyGroqKey({ groqKeySet: true })).toBe(true);
  });
});
