import { describe, expect, it } from 'vitest';
import type { OnboardingStatus } from '../native/onboarding';
import {
  describeHomeStatus,
  floatingMicLine,
  floatingMicOn,
  MODE_HINT,
} from './homeStatus';
import { summarizeReadiness } from './voiceStatus';

const base: OnboardingStatus = {
  microphone: true,
  imeEnabled: true,
  imeSelected: true,
  overlay: true,
  notifications: true,
  overlaySupported: true,
  clipboardSaving: false,
};
const statusFor = (status: Partial<OnboardingStatus>, keys: 'Gemini'[] = []) =>
  describeHomeStatus(summarizeReadiness({}, { ...base, ...status }), keys);

describe('describeHomeStatus', () => {
  it('waits for the status', () => {
    expect(describeHomeStatus(null)).toBeNull();
  });
  it('says ready with no button', () => {
    expect(statusFor({})).toEqual({
      tone: 'ready',
      line: 'Ready to dictate',
      action: null,
      button: null,
    });
  });
  it('asks for one step at a time, in the order of the setup list: microphone, keyboard on, keyboard picked, key', () => {
    expect(
      statusFor({ imeEnabled: false, imeSelected: false, microphone: false }, [
        'Gemini',
      ]),
    ).toEqual({
      tone: 'setup',
      line: 'Allow the microphone',
      action: 'microphone',
      button: 'Allow',
    });
    expect(
      statusFor({ imeEnabled: false, imeSelected: false }, ['Gemini']),
    ).toEqual({
      tone: 'setup',
      line: 'Turn on the Odicto keyboard',
      action: 'enable-keyboard',
      button: 'Turn on',
    });
    expect(statusFor({ imeSelected: false }, ['Gemini'])).toEqual({
      tone: 'setup',
      line: 'Switch to the Odicto keyboard',
      action: 'switch-keyboard',
      button: 'Switch',
    });
    expect(statusFor({}, ['Gemini'])).toEqual({
      tone: 'setup',
      line: 'Add your Gemini key',
      action: 'key',
      button: 'Add',
    });
  });
  it('names every missing key', () => {
    expect(
      describeHomeStatus(summarizeReadiness({}, base), ['Groq', 'OpenRouter'])
        ?.line,
    ).toBe('Add your Groq and OpenRouter keys');
  });
});

describe('floating microphone', () => {
  const on = { enabled: true, paused: false };
  const hidden = { enabled: true, paused: true };
  const off = { enabled: false, paused: false };

  it('is on only when enabled, not hidden, and not known to lack the permission', () => {
    expect(floatingMicOn(on, true)).toBe(true);
    expect(floatingMicOn(on, undefined)).toBe(true);
    expect(floatingMicOn(on, false)).toBe(false);
    expect(floatingMicOn(hidden, true)).toBe(false);
    expect(floatingMicOn(off, true)).toBe(false);
    expect(floatingMicOn(null, undefined)).toBe(false);
  });
  it('says in one line what the switch means now', () => {
    expect(floatingMicLine(on, true)).toBe('Shown over your other apps');
    expect(floatingMicLine(hidden, true)).toBe(
      'Hidden for now. Turn it on to show it again.',
    );
    expect(floatingMicLine(on, false)).toBe(
      'Needs permission to show over other apps.',
    );
    expect(floatingMicLine(off, true)).toBe(
      'A mic button over your other apps',
    );
    expect(floatingMicLine(null, undefined)).toBe(
      'A mic button over your other apps',
    );
  });
});

describe('MODE_HINT', () => {
  it('says what each mode does', () => {
    expect(MODE_HINT).toEqual({
      raw: 'Types what you say, with punctuation.',
      ai: 'Writes or edits from your instruction.',
      live: 'Shows your words while you speak.',
    });
  });
});
