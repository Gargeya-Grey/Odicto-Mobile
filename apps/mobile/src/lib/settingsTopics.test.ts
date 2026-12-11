import { describe, expect, it } from 'vitest';
import type { OnboardingStatus } from '../native/onboarding';
import type { UpdateStatus } from '../native/update';
import type { VoiceSettings } from '../native/voice';
import {
  SETTINGS_TOPICS,
  isSettingsTopic,
  readEntry,
  summarizeTopics,
} from './settingsTopics';

const settings = {
  mode: 'raw',
  provider: 'gemini',
  model: '',
  liveModel: 'gemini-transcribe-live-1',
  liveProvider: 'gemini',
  speechProvider: 'gemini',
  openaiLiveModel: 'gpt-live-transcribe',
  spokenLanguage: '',
  polishProvider: 'openrouter',
  polishModel: 'google/gemma-4-26b-a4b-it:free',
  keySize: 'medium',
  glideTypingEnabled: true,
  autocorrectEnabled: false,
  hinglishOutput: false,
  geminiKeySet: true,
  groqKeySet: false,
  openrouterKeySet: false,
  openaiKeySet: false,
} as unknown as VoiceSettings;
const setup: OnboardingStatus = {
  microphone: true,
  imeEnabled: true,
  imeSelected: true,
  overlay: false,
  notifications: false,
  overlaySupported: true,
  clipboardSaving: false,
};
const update: UpdateStatus = {
  enabled: true,
  available: false,
  version: null,
  current: '1.12.0',
  checkedAt: 1,
  failed: false,
};
const lines = (
  patch: Partial<VoiceSettings> = {},
  other: Partial<Parameters<typeof summarizeTopics>[0]> = {},
) =>
  summarizeTopics({
    settings: { ...settings, ...patch },
    setup,
    update,
    appearance: 'system',
    ...other,
  });

describe('summarizeTopics', () => {
  it('gives every topic one line', () => {
    const all = lines();
    expect(Object.keys(all).sort()).toEqual(
      SETTINGS_TOPICS.map((topic) => topic.id).sort(),
    );
    expect(all.speech).toEqual({ line: 'Gemini · Automatic' });
    expect(all.keys).toEqual({ line: 'Gemini saved' });
    expect(all.ai.line).toMatch(/^Gemini · /);
    expect(all.polish).toEqual({ line: 'OpenRouter · gemma-4-26b' });
    expect(all.live).toEqual({ line: 'Gemini · gemini-transcribe-live-1' });
    expect(all.keyboard).toEqual({ line: 'Medium keys · Glide' });
    expect(all.app).toEqual({ line: 'System theme · Version 1.12.0' });
    expect(all.setup).toEqual({ line: 'Setup complete' });
  });

  it('names the speech engine, the language and Hinglish', () => {
    expect(
      lines({
        speechProvider: 'groq',
        groqKeySet: true,
        spokenLanguage: 'hi',
        hinglishOutput: true,
      }).speech.line,
    ).toBe('Groq · Hindi · Hinglish');
  });

  it('marks the key the active mode is missing, and lists saved keys otherwise', () => {
    expect(lines({ geminiKeySet: false }).keys).toEqual({
      line: 'Raw needs your Gemini key.',
      alert: true,
    });
    expect(lines({ speechProvider: 'groq' }).keys).toEqual({
      line: 'Raw needs your Groq key.',
      alert: true,
    });
    expect(lines({ groqKeySet: true, openrouterKeySet: true }).keys.line).toBe(
      'Gemini, Groq and OpenRouter saved',
    );
    expect(
      lines({ mode: 'live', liveProvider: 'gemini', groqKeySet: true }).keys
        .line,
    ).toBe('Gemini and Groq saved');
  });

  it('never prints a key value: only names', () => {
    const text = JSON.stringify(lines({ groqKeySet: true }));
    expect(text).not.toMatch(/gsk_|AIza|sk-/);
  });

  it('reports the keyboard switches and the chosen models', () => {
    expect(
      lines({
        keySize: 'large',
        glideTypingEnabled: false,
        autocorrectEnabled: true,
      }).keyboard.line,
    ).toBe('Large keys · Autocorrect');
    expect(
      lines({ provider: 'openrouter', model: 'vendor/some-model:free' }).ai
        .line,
    ).toBe('OpenRouter · some-model');
    expect(
      lines({ liveProvider: 'openai', openaiLiveModel: '' }).live.line,
    ).toBe('OpenAI · gpt-live-transcribe');
  });

  it('puts an available update and open setup steps in front', () => {
    expect(
      lines({}, { update: { ...update, available: true, version: '1.13.0' } })
        .app,
    ).toEqual({ line: 'Odicto 1.13.0 is available', alert: true });
    expect(
      lines({}, { update: { ...update, enabled: false, available: true } }).app
        .alert,
    ).toBeUndefined();
    expect(lines({}, { appearance: 'dark', update: null }).app.line).toBe(
      'Dark theme',
    );
    expect(
      lines({}, { setup: { ...setup, imeSelected: false } }).setup,
    ).toEqual({ line: '1 step to do', alert: true });
    expect(
      lines({}, { setup: { ...setup, imeSelected: false, microphone: false } })
        .setup.line,
    ).toBe('2 steps to do');
    expect(lines({}, { setup: null }).setup).toEqual({ line: 'Checking…' });
  });

  it('shows empty lines while the settings load', () => {
    const loading = summarizeTopics({
      settings: null,
      setup: null,
      update: null,
      appearance: 'light',
    });
    expect(loading.speech.line).toBe('');
    expect(loading.keys.line).toBe('');
    expect(loading.app.line).toBe('Light theme');
  });
});

describe('readEntry', () => {
  it('reads Home from no entry and from anything unknown', () => {
    for (const state of [null, undefined, {}, { odicto: 'x' }, 'text', 3])
      expect(readEntry(state)).toEqual({ page: 'home', topic: null });
  });

  it('reads History, the Settings list and an open topic', () => {
    expect(readEntry({ odicto: 'history' })).toEqual({
      page: 'history',
      topic: null,
    });
    expect(readEntry({ odicto: 'settings' })).toEqual({
      page: 'settings',
      topic: null,
    });
    expect(readEntry({ odicto: 'settings', topic: 'keys' })).toEqual({
      page: 'settings',
      topic: 'keys',
    });
  });

  it('drops an unknown topic and a topic on another page', () => {
    expect(readEntry({ odicto: 'settings', topic: 'nope' }).topic).toBeNull();
    expect(readEntry({ odicto: 'history', topic: 'keys' }).topic).toBeNull();
    expect(isSettingsTopic('keys')).toBe(true);
    expect(isSettingsTopic('Keys')).toBe(false);
  });
});
