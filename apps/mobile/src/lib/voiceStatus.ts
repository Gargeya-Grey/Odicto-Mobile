import type { OnboardingStatus } from '../native/onboarding';

/** What a dictation on the Odicto keyboard needs from Android. */
export type Readiness = {
  keyboard: 'ready' | 'not-selected' | 'not-enabled';
  microphone: boolean;
};

/**
 * From the Android setup status; null until both it and the settings are known.
 * The floating microphone is not part of it: the keyboard microphone works without it.
 */
export function summarizeReadiness(
  settings: object | null,
  status: OnboardingStatus | null,
): Readiness | null {
  if (!settings || !status) return null;
  return {
    keyboard: !status.imeEnabled
      ? 'not-enabled'
      : status.imeSelected
        ? 'ready'
        : 'not-selected',
    microphone: status.microphone,
  };
}
