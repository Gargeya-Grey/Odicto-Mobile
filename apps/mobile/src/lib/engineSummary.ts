import type { VoiceSettings } from '../native/voice';
import { DEFAULT_GEMINI_MODEL } from './geminiModels';
import { normalizeGeminiLiveModel } from './liveTranscription';

/** The speech model of each speech provider, for Raw and the speech step of AI. */
export const RAW_ENGINE = 'gemini-transcribe-1';
export const GROQ_RAW_ENGINE = 'Groq · whisper-large-v3';

const DEFAULT_OPENROUTER = 'google/gemma-4-26b-a4b-it:free';
const DEFAULT_OPENAI_LIVE = 'gpt-live-transcribe';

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

type EngineSettings = Pick<
  VoiceSettings,
  | 'mode'
  | 'provider'
  | 'model'
  | 'liveProvider'
  | 'liveModel'
  | 'openaiLiveModel'
> &
  Partial<Pick<VoiceSettings, 'speechProvider'>>;

/** The engine readout for the active mode, such as `OpenRouter · gemma-4-26b`. */
export function engineLabel(settings: EngineSettings): string {
  if (settings.mode === 'raw')
    return settings.speechProvider === 'groq' ? GROQ_RAW_ENGINE : RAW_ENGINE;
  if (settings.mode === 'live') {
    if (settings.liveProvider === 'openai')
      return `OpenAI Live · ${compactModelName(
        settings.openaiLiveModel || DEFAULT_OPENAI_LIVE,
      )}`;
    return `Gemini Live · ${compactModelName(
      normalizeGeminiLiveModel(settings.liveModel),
    )}`;
  }
  if (settings.provider === 'openrouter')
    return `OpenRouter · ${compactModelName(settings.model || DEFAULT_OPENROUTER)}`;
  return `Gemini · ${compactModelName(settings.model || DEFAULT_GEMINI_MODEL)}`;
}

type CapabilitySettings = Partial<
  Pick<
    VoiceSettings,
    | 'hinglishOutput'
    | 'glideTypingEnabled'
    | 'autocorrectEnabled'
    | 'spokenLanguage'
  >
>;

/**
 * Short tags for the features that are on. Older native builds omit glide
 * typing (treated as on) and Hinglish (treated as off), as Settings does.
 */
export function capabilityChips(settings: CapabilitySettings): string[] {
  const chips: string[] = [];
  if (settings.hinglishOutput === true) chips.push('Hinglish');
  if (settings.glideTypingEnabled !== false) chips.push('Glide');
  if (settings.autocorrectEnabled === true) chips.push('Autocorrect');
  const language = settings.spokenLanguage?.trim();
  if (language) chips.push(language.toUpperCase());
  return chips;
}

export type EngineSummary = { engine: string; chips: string[] };

export function summarizeEngine(
  settings: (EngineSettings & CapabilitySettings) | null,
): EngineSummary | null {
  if (!settings) return null;
  return { engine: engineLabel(settings), chips: capabilityChips(settings) };
}
