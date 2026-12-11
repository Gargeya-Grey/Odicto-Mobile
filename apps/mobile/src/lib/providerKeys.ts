import type { VoiceSettings } from '../native/voice';

type KeySettings = Pick<
  VoiceSettings,
  | 'mode'
  | 'provider'
  | 'liveProvider'
  | 'speechProvider'
  | 'geminiKeySet'
  | 'groqKeySet'
  | 'openrouterKeySet'
  | 'openaiKeySet'
>;

export type KeyOwner = 'Gemini' | 'Groq' | 'OpenRouter' | 'OpenAI';

/**
 * The keys the active mode needs. Raw and the speech step of AI use the key
 * of the speech provider (Gemini or Groq). AI also needs the key of its
 * answer provider. Live needs the key of its Live provider.
 */
export function requiredKeys(
  settings: Pick<
    KeySettings,
    'mode' | 'provider' | 'liveProvider' | 'speechProvider'
  >,
): KeyOwner[] {
  if (settings.mode === 'live')
    return [settings.liveProvider === 'openai' ? 'OpenAI' : 'Gemini'];
  const speech: KeyOwner =
    settings.speechProvider === 'groq' ? 'Groq' : 'Gemini';
  if (settings.mode !== 'ai') return [speech];
  const answer: KeyOwner =
    settings.provider === 'openrouter' ? 'OpenRouter' : 'Gemini';
  return answer === speech ? [speech] : [speech, answer];
}

const MODE_NAME: Record<VoiceSettings['mode'], string> = {
  raw: 'Raw',
  ai: 'AI',
  live: 'Live',
};

/** One line that names the saved keys the active mode is missing, or null when none is. */
export function missingKeyLine(settings: KeySettings | null): string | null {
  if (!settings) return null;
  const saved: Record<KeyOwner, boolean> = {
    Gemini: settings.geminiKeySet,
    Groq: settings.groqKeySet,
    OpenRouter: settings.openrouterKeySet,
    OpenAI: settings.openaiKeySet,
  };
  const missing = requiredKeys(settings).filter((name) => !saved[name]);
  if (missing.length === 0) return null;
  return `${MODE_NAME[settings.mode]} needs your ${missing.join(' and ')} key. Save it below.`;
}
