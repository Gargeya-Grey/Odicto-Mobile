import { describe, expect, it } from 'vitest';
import type { OnboardingStatus } from '../native/onboarding';
import { summarizeReadiness } from './voiceStatus';

const ready: OnboardingStatus = {
  microphone: true,
  imeEnabled: true,
  imeSelected: true,
  overlay: false,
  notifications: false,
  overlaySupported: true,
  clipboardSaving: false,
};

describe('summarizeReadiness', () => {
  it('waits for both inputs', () => {
    expect(summarizeReadiness(null, ready)).toBeNull();
    expect(summarizeReadiness({}, null)).toBeNull();
  });

  it('needs only the keyboard and the microphone, not the floating one', () => {
    expect(summarizeReadiness({}, ready)).toEqual({
      keyboard: 'ready',
      microphone: true,
    });
  });

  it('names the keyboard problem', () => {
    expect(
      summarizeReadiness({}, { ...ready, imeSelected: false })?.keyboard,
    ).toBe('not-selected');
    expect(
      summarizeReadiness({}, { ...ready, imeEnabled: false })?.keyboard,
    ).toBe('not-enabled');
  });
});
