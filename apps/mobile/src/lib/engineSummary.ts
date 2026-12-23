import type { VoiceSettings } from '../native/voice';
import { DEFAULT_GEMINI_MODEL } from './geminiModels';
import { SPOKEN_LANGUAGE_OPTIONS } from './spokenLanguages';

const DEFAULT_OPENROUTER = 'google/gemma-4-26b-a4b-it:free';

/** Trailing slug parts that name a variant, not the model. */
const VARIANT_PART = /^(?:it|instruct|chat|latest|preview|exp|a\d+b|\d{6,8})$/i;

/**
 * A short model name for a one-line readout: no vendor prefix, no `:free`
 * style tag, no variant suffixes. `google/gemma-4-26b-a4b-it:free` reads
 * `gemma-4-26b`. A slug that would shrink to nothing stays as it was.
 */
export function compactModelName(slug: string, drop: string[] = []): string {
  const trimmed = slug.trim();
  const base = trimmed.slice(trimmed.lastIndexOf('/') + 1).split(':')[0];
  const parts = base.split('-');
  while (
    parts.length > 1 &&
    (VARIANT_PART.test(parts[parts.length - 1]) ||
      drop.includes(parts[parts.length - 1].toLowerCase()))
  )
    parts.pop();
  return parts.join('-') || trimmed;
}

/** The AI provider and a short model name, such as `OpenRouter · gemma-4-26b`. */
export function answerModelLabel(
  provider: string | undefined,
  model: string | undefined,
): string {
  return provider === 'openrouter'
    ? `OpenRouter · ${compactModelName(model || DEFAULT_OPENROUTER)}`
    : `Gemini · ${compactModelName(model || DEFAULT_GEMINI_MODEL)}`;
}

type EngineSummary = {
  label: 'Speech engine' | 'AI model' | 'Live engine';
  name: string;
  /** The Settings topic that changes it. */
  topic: 'speech' | 'ai' | 'live';
  /** Voice facts that are on: Hinglish, and a chosen spoken language by its name. */
  chips: string[];
};

type EngineSettings = Pick<
  VoiceSettings,
  | 'mode'
  | 'provider'
  | 'model'
  | 'liveProvider'
  | 'speechProvider'
  | 'hinglishOutput'
  | 'spokenLanguage'
>;

/** The Home readout for the active mode. */
export function summarizeEngine(
  settings: EngineSettings | null,
): EngineSummary | null {
  if (!settings) return null;
  const language = SPOKEN_LANGUAGE_OPTIONS.find(
    (option) => option.value !== '' && option.value === settings.spokenLanguage,
  )?.label;
  const chips = [
    settings.hinglishOutput ? 'Hinglish' : '',
    language ?? '',
  ].filter(Boolean);
  if (settings.mode === 'ai')
    return {
      label: 'AI model',
      name: answerModelLabel(settings.provider, settings.model),
      topic: 'ai',
      chips,
    };
  if (settings.mode === 'live')
    return {
      label: 'Live engine',
      name: settings.liveProvider === 'openai' ? 'OpenAI' : 'Gemini',
      topic: 'live',
      chips,
    };
  return {
    label: 'Speech engine',
    name: settings.speechProvider === 'groq' ? 'Groq' : 'Gemini',
    topic: 'speech',
    chips,
  };
}
