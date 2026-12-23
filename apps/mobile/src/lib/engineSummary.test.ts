import { describe, expect, it } from 'vitest';
import { compactModelName, summarizeEngine } from './engineSummary';

const base = {
  mode: 'raw' as const,
  provider: 'gemini' as const,
  model: '',
  liveProvider: 'gemini' as const,
  liveModel: '',
  openaiLiveModel: '',
};

describe('compactModelName', () => {
  it('drops the vendor, the tag and variant suffixes', () => {
    expect(compactModelName('google/gemma-4-26b-a4b-it:free')).toBe(
      'gemma-4-26b',
    );
    expect(compactModelName('meta-llama/llama-4-scout-instruct')).toBe(
      'llama-4-scout',
    );
    expect(compactModelName('vendor/model-preview-20260101')).toBe('model');
  });

  it('keeps names that are already short', () => {
    expect(compactModelName('gemini-3.8-flash')).toBe('gemini-3.8-flash');
    expect(compactModelName('gpt-live-transcribe')).toBe('gpt-live-transcribe');
  });

  it('never shrinks a slug to nothing', () => {
    expect(compactModelName('it')).toBe('it');
    expect(compactModelName('vendor/')).toBe('vendor/');
  });

  it('drops extra suffixes on request', () => {
    expect(compactModelName('vendor/some-model-live', ['live'])).toBe(
      'some-model',
    );
  });
});

const voiceFacts = {
  ...base,
  speechProvider: 'gemini' as const,
  hinglishOutput: false,
  spokenLanguage: '',
};
const engine = (patch: Partial<Parameters<typeof summarizeEngine>[0]> = {}) =>
  summarizeEngine({ ...voiceFacts, ...patch });

describe('summarizeEngine', () => {
  it('is empty until settings load', () => {
    expect(summarizeEngine(null)).toBeNull();
  });

  it('names the speech engine in Raw, with no model id', () => {
    expect(engine()).toEqual({
      label: 'Speech engine',
      name: 'Gemini',
      topic: 'speech',
      chips: [],
    });
    expect(engine({ speechProvider: 'groq' })?.name).toBe('Groq');
  });

  it('names the AI provider and a compact model, and opens AI answers', () => {
    expect(
      engine({
        mode: 'ai',
        provider: 'openrouter',
        model: 'google/gemma-4-26b-a4b-it:free',
      }),
    ).toMatchObject({
      label: 'AI model',
      name: 'OpenRouter · gemma-4-26b',
      topic: 'ai',
    });
    expect(engine({ mode: 'ai' })?.name).toBe('Gemini · gemini-3.8-flash');
  });

  it('names the Live provider, with no model id', () => {
    expect(engine({ mode: 'live' })).toMatchObject({
      label: 'Live engine',
      name: 'Gemini',
      topic: 'live',
    });
    expect(engine({ mode: 'live', liveProvider: 'openai' })?.name).toBe(
      'OpenAI',
    );
  });

  it('shows only voice facts: Hinglish, and the spoken language by name', () => {
    expect(
      engine({ hinglishOutput: true, spokenLanguage: 'hi' })?.chips,
    ).toEqual(['Hinglish', 'Hindi']);
    expect(engine({ spokenLanguage: '' })?.chips).toEqual([]);
    expect(engine({ spokenLanguage: 'auto' })?.chips).toEqual([]);
  });
});
