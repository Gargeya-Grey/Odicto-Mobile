import { describe, expect, it } from 'vitest';
import {
  capabilityChips,
  compactModelName,
  engineLabel,
  RAW_ENGINE,
  summarizeEngine,
} from './engineSummary';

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

describe('engineLabel', () => {
  it('names the Raw speech model of the chosen speech engine', () => {
    expect(engineLabel(base)).toBe(RAW_ENGINE);
    expect(RAW_ENGINE).toBe('gemini-transcribe-1');
    expect(engineLabel({ ...base, speechProvider: 'gemini' })).toBe(RAW_ENGINE);
    expect(engineLabel({ ...base, speechProvider: 'groq' })).toBe(
      'Groq · whisper-large-v3',
    );
  });

  it('names the AI provider and a compact model', () => {
    expect(
      engineLabel({
        ...base,
        mode: 'ai',
        provider: 'openrouter',
        model: 'google/gemma-4-26b-a4b-it:free',
      }),
    ).toBe('OpenRouter · gemma-4-26b');
    expect(engineLabel({ ...base, mode: 'ai', provider: 'gemini' })).toBe(
      'Gemini · gemini-3.8-flash',
    );
    expect(engineLabel({ ...base, mode: 'ai', provider: 'openrouter' })).toBe(
      'OpenRouter · gemma-4-26b',
    );
  });

  it('names the Live provider and model', () => {
    expect(engineLabel({ ...base, mode: 'live' })).toBe(
      'Gemini Live · gemini-transcribe-live-1',
    );
    expect(
      engineLabel({
        ...base,
        mode: 'live',
        liveModel: 'gemini-transcribe-live-1',
      }),
    ).toBe('Gemini Live · gemini-transcribe-live-1');
    expect(
      engineLabel({
        ...base,
        mode: 'live',
        liveProvider: 'openai',
        openaiLiveModel: 'gpt-realtime-whisper',
      }),
    ).toBe('OpenAI Live · gpt-realtime-whisper');
    expect(engineLabel({ ...base, mode: 'live', liveProvider: 'openai' })).toBe(
      'OpenAI Live · gpt-live-transcribe',
    );
  });

  it('reads the retired Gemini Live id as the current model', () => {
    expect(
      engineLabel({
        ...base,
        mode: 'live',
        liveModel: 'gemini-3.5-transcribe-live',
      }),
    ).toBe('Gemini Live · gemini-transcribe-live-1');
  });
});

describe('capabilityChips', () => {
  it('lists only the features that are on, in a fixed order', () => {
    expect(
      capabilityChips({
        hinglishOutput: true,
        glideTypingEnabled: true,
        autocorrectEnabled: true,
        spokenLanguage: 'hi',
      }),
    ).toEqual(['Hinglish', 'Glide', 'Autocorrect', 'HI']);
    expect(
      capabilityChips({
        hinglishOutput: false,
        glideTypingEnabled: false,
        autocorrectEnabled: false,
        spokenLanguage: '',
      }),
    ).toEqual([]);
  });

  it('treats missing fields from older native builds like Settings does', () => {
    expect(capabilityChips({})).toEqual(['Glide']);
  });
});

describe('summarizeEngine', () => {
  it('is empty until settings load', () => {
    expect(summarizeEngine(null)).toBeNull();
    expect(summarizeEngine({ ...base, spokenLanguage: 'en' })).toEqual({
      engine: RAW_ENGINE,
      chips: ['Glide', 'EN'],
    });
  });
});
