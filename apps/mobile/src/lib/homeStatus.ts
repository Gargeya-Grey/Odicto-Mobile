import type { VoiceSettings } from '../native/voice';
import { addKeysLabel, type KeyOwner } from './providerKeys';
import type { Readiness } from './voiceStatus';

export type HomeStatus = {
  tone: 'ready' | 'setup';
  line: string;
  /** The step that the row's button does, or null when there is nothing to do. */
  action: 'enable-keyboard' | 'switch-keyboard' | 'microphone' | 'key' | null;
  button: 'Turn on' | 'Switch' | 'Allow' | 'Add' | null;
};

const setup = (
  line: string,
  action: HomeStatus['action'],
  button: HomeStatus['button'],
): HomeStatus => ({ tone: 'setup', line, action, button });

/**
 * The one short line for the Home status row. "Ready" means that a dictation
 * works now, so a missing key counts as much as a missing permission. It names
 * the first open step of the setup list under it (`AndroidOnboarding`).
 */
export function describeHomeStatus(
  readiness: Readiness | null,
  missingKeys: KeyOwner[] = [],
): HomeStatus | null {
  if (!readiness) return null;
  if (!readiness.microphone)
    return setup('Allow the microphone', 'microphone', 'Allow');
  if (readiness.keyboard === 'not-enabled')
    return setup('Turn on the Odicto keyboard', 'enable-keyboard', 'Turn on');
  if (readiness.keyboard === 'not-selected')
    return setup('Switch to the Odicto keyboard', 'switch-keyboard', 'Switch');
  if (missingKeys.length > 0)
    return setup(addKeysLabel(missingKeys), 'key', 'Add');
  return {
    tone: 'ready',
    line: 'Ready to dictate',
    action: null,
    button: null,
  };
}

type FloatingSettings = Pick<VoiceSettings, 'enabled' | 'paused'> | null;

/** The floating microphone's switch. `overlayGranted` is unknown until the status loads. */
export function floatingMicOn(
  settings: FloatingSettings,
  overlayGranted: boolean | undefined,
): boolean {
  return Boolean(
    settings?.enabled && !settings.paused && overlayGranted !== false,
  );
}

/** One line under "Floating microphone". */
export function floatingMicLine(
  settings: FloatingSettings,
  overlayGranted: boolean | undefined,
): string {
  if (floatingMicOn(settings, overlayGranted))
    return 'Shown over your other apps';
  if (settings?.paused) return 'Hidden for now. Turn it on to show it again.';
  if (settings?.enabled) return 'Needs permission to show over other apps.';
  return 'A mic button over your other apps';
}

export const MODE_HINT: Record<VoiceSettings['mode'], string> = {
  raw: 'Types what you say, with punctuation.',
  ai: 'Writes or edits from your instruction.',
  live: 'Shows your words while you speak.',
};
