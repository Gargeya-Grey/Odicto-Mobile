import { describe, expect, it } from 'vitest';
import {
  DEFAULT_GEMINI_LIVE_MODEL,
  GEMINI_LIVE_MODELS,
  liveProviderOptions,
  normalizeGeminiLiveModel,
  OPENAI_LIVE_MODELS,
  geminiLiveModelGroups,
  geminiLiveModelLabel,
} from './liveTranscription';

describe('Live provider choices', () => {
  it('offers Gemini transcription by name and filters without requiring its exact ID', () => {
    expect(
      geminiLiveModelGroups('TRANSCRIBE', 'gemini-transcribe-live-1').flatMap(
        (group) => group.options,
      ),
    ).toEqual([
      {
        value: 'gemini-transcribe-live-1',
        label: 'Gemini Transcribe Live 1',
      },
    ]);
    expect(geminiLiveModelLabel('gemini-transcribe-live-1')).toBe(
      'Gemini Transcribe Live 1',
    );
    expect(geminiLiveModelGroups('no such model', '')).toEqual([]);
  });

  it('lists gemini-transcribe-live-1 as the only Gemini Live model', () => {
    expect(GEMINI_LIVE_MODELS.map((model) => model.value)).toEqual([
      'gemini-transcribe-live-1',
    ]);
    expect(DEFAULT_GEMINI_LIVE_MODEL).toBe('gemini-transcribe-live-1');
  });

  it('reads the retired Live id and a blank id as the new model', () => {
    expect(normalizeGeminiLiveModel('gemini-3.5-transcribe-live')).toBe(
      'gemini-transcribe-live-1',
    );
    expect(normalizeGeminiLiveModel('')).toBe('gemini-transcribe-live-1');
    expect(normalizeGeminiLiveModel(undefined)).toBe(
      'gemini-transcribe-live-1',
    );
    expect(normalizeGeminiLiveModel('gemini-transcribe-live-1')).toBe(
      'gemini-transcribe-live-1',
    );
    expect(geminiLiveModelLabel('gemini-3.5-transcribe-live')).toBe(
      'Gemini Transcribe Live 1',
    );
    // A stored retired id never shows up as a second "Current model" entry.
    expect(
      geminiLiveModelGroups('', 'gemini-3.5-transcribe-live').map(
        (group) => group.label,
      ),
    ).toEqual(['Live transcription']);
  });

  it('preserves a saved custom model without offering unverified typed IDs', () => {
    expect(geminiLiveModelGroups('', 'gemini-custom-live')[1]).toEqual({
      label: 'Current model',
      options: [{ value: 'gemini-custom-live', label: 'gemini-custom-live' }],
    });
    expect(geminiLiveModelGroups('gemini-made-up', '')).toEqual([]);
  });
  it('enables OpenAI only after its key is saved', () => {
    expect(liveProviderOptions(false, 'gemini')).toEqual([
      { value: 'gemini', label: 'Gemini' },
    ]);
    expect(liveProviderOptions(true, 'gemini')).toEqual([
      { value: 'gemini', label: 'Gemini' },
      { value: 'openai', label: 'OpenAI', disabled: false },
    ]);
  });

  it('keeps a removed-key selection visible without silently switching providers', () => {
    expect(liveProviderOptions(false, 'openai')[1]).toEqual({
      value: 'openai',
      label: 'OpenAI',
      disabled: true,
    });
  });

  it('offers the supported realtime transcription models', () => {
    expect(OPENAI_LIVE_MODELS.map((model) => model.value)).toEqual([
      'gpt-live-transcribe',
      'gpt-realtime-whisper',
    ]);
  });
});
