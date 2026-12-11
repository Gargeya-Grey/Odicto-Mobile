import type { VoiceSettings } from '../native/voice';

type KeySettings = Pick<
  VoiceSettings,
  | 'mode'
  | 'provider'
  | 'liveProvider'
  | 'geminiKeySet'
  | 'openrouterKeySet'
  | 'openaiKeySet'
>;

/**
 * The keys the active mode needs. Raw and the speech step of AI mode use the
 * Gemini key (`gemini-transcribe-1`). AI also needs the key of its answer
 * provider. Live needs the key of its Live provider.
 */
export function requiredKeys(
  settings: Pick<KeySettings, 'mode' | 'provider' | 'liveProvider'>,
): ('Gemini' | 'OpenRouter' | 'OpenAI')[] {
  if (settings.mode === 'live')
    return [settings.liveProvider === 'openai' ? 'OpenAI' : 'Gemini'];
  if (settings.mode === 'ai')
    return settings.provider === 'openrouter'
      ? ['Gemini', 'OpenRouter']
      : ['Gemini'];
  return ['Gemini'];
}

const MODE_NAME: Record<VoiceSettings['mode'], string> = {
  raw: 'Raw',
  ai: 'AI',
  live: 'Live',
};

/** One line that names the saved keys the active mode is missing, or null when none is. */
export function missingKeyLine(settings: KeySettings | null): string | null {
  if (!settings) return null;
  const saved = {
    Gemini: settings.geminiKeySet,
    OpenRouter: settings.openrouterKeySet,
    OpenAI: settings.openaiKeySet,
  };
  const missing = requiredKeys(settings).filter((name) => !saved[name]);
  if (missing.length === 0) return null;
  return `${MODE_NAME[settings.mode]} needs your ${missing.join(' and ')} key. Save it below.`;
}

/**
 * Odicto no longer sends anything to Groq. A key saved by an older version
 * stays in Android Keystore until the user removes it, so Settings shows one
 * row for it, and only while it exists.
 */
export function showLegacyGroqKey(
  settings: Pick<VoiceSettings, 'groqKeySet'> | null,
): boolean {
  return settings?.groqKeySet === true;
}
