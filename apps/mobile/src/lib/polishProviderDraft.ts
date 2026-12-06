import { DEFAULT_GEMINI_MODEL } from './geminiModels';
import type { VoiceSettings } from '../native/voice';

export type PolishProvider = VoiceSettings['polishProvider'];
export type PolishModels = Partial<Record<PolishProvider, string>>;

const DEFAULT_MODELS: Record<PolishProvider, string> = {
  gemini: DEFAULT_GEMINI_MODEL,
  openrouter: 'google/gemma-4-26b-a4b-it:free',
};

export function switchPolishProvider(
  models: PolishModels,
  currentProvider: PolishProvider,
  currentModel: string,
  nextProvider: PolishProvider,
  saved?: { provider: PolishProvider; model: string },
) {
  const remembered = {
    ...(saved ? { [saved.provider]: saved.model } : {}),
    ...models,
    [currentProvider]: currentModel,
  };
  return {
    remembered,
    model: remembered[nextProvider] ?? DEFAULT_MODELS[nextProvider],
  };
}
