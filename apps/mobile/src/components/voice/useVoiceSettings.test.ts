import { describe, expect, it } from 'vitest';
import type { VoiceSettings } from '../../native/voice';
import { normalize } from './useVoiceSettings';

const base = {
  enabled: true,
  mode: 'raw',
  provider: 'gemini',
  model: '',
  liveModel: 'gemini-transcribe-live-1',
  liveProvider: 'gemini',
  openaiLiveModel: 'gpt-live-transcribe',
  openaiKeySet: false,
  spokenLanguage: 'auto',
  vocabularyHints: [],
  systemPrompt: '',
  systemPromptMode: 'append',
  polishProvider: 'openrouter',
  polishModel: 'google/gemma-4-26b-a4b-it:free',
  polishSystemPrompt: '',
  polishSystemPromptMode: 'append',
  groqKeySet: false,
  haptics: true,
  hapticLevel: 2,
  tapTolerance: 2,
  autocorrectEnabled: false,
  keySize: 'medium',
  keyFont: 'instrument',
  pinnedEmoji: [],
  showTextPreview: true,
  paused: false,
  geminiKeySet: false,
  openrouterKeySet: false,
} as const;

describe('normalize', () => {
  it('fills the new-install defaults when an older native build omits the settings', () => {
    const value = normalize(base as unknown as VoiceSettings);
    expect(value.glideTypingEnabled).toBe(true);
    expect(value.hinglishOutput).toBe(false);
    expect(value).not.toHaveProperty('groqSmartPunctuation');
  });

  it('reads the retired Gemini Live id as gemini-transcribe-live-1', () => {
    expect(
      normalize({
        ...base,
        liveModel: 'gemini-3.5-transcribe-live',
      } as unknown as VoiceSettings).liveModel,
    ).toBe('gemini-transcribe-live-1');
    expect(
      normalize({ ...base, liveModel: '' } as unknown as VoiceSettings)
        .liveModel,
    ).toBe('gemini-transcribe-live-1');
    expect(normalize(base as unknown as VoiceSettings).liveModel).toBe(
      'gemini-transcribe-live-1',
    );
  });

  it('keeps the speech engine the phone reports, and reads a missing one as Gemini', () => {
    expect(normalize(base as unknown as VoiceSettings).speechProvider).toBe(
      'gemini',
    );
    const groq = normalize({
      ...base,
      groqKeySet: true,
      speechProvider: 'groq',
    } as unknown as VoiceSettings);
    expect(groq.speechProvider).toBe('groq');
    expect(groq.groqKeySet).toBe(true);
  });

  it('keeps the values the phone reports', () => {
    const value = normalize({
      ...base,
      vocabularyHints: [],
      pinnedEmoji: [],
      glideTypingEnabled: false,
      hinglishOutput: true,
      speechProvider: 'groq',
    });
    expect(value.speechProvider).toBe('groq');
    expect(value.glideTypingEnabled).toBe(false);
    expect(value.hinglishOutput).toBe(true);
  });

  it('replaces the delisted Laguna XS slugs and keeps custom models', () => {
    for (const retired of [
      'poolside/laguna-xs-2.1',
      'poolside/laguna-xs-2.1:free',
    ]) {
      const value = normalize({
        ...base,
        provider: 'openrouter',
        model: retired,
        polishModel: retired,
      } as unknown as VoiceSettings);
      expect(value.model).toBe('google/gemma-4-26b-a4b-it:free');
      expect(value.polishModel).toBe('google/gemma-4-26b-a4b-it:free');
    }
    const custom = normalize({
      ...base,
      provider: 'openrouter',
      model: 'vendor/custom-model',
      polishModel: 'poolside/laguna-xs-3',
    } as unknown as VoiceSettings);
    expect(custom.model).toBe('vendor/custom-model');
    expect(custom.polishModel).toBe('poolside/laguna-xs-3');
  });
});
