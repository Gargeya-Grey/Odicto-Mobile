import { registerPlugin } from '@capacitor/core';

export type VoiceSettings = {
  enabled: boolean;
  mode: 'raw' | 'ai' | 'live';
  provider: 'gemini' | 'openrouter';
  model: string;
  liveModel: string;
  liveProvider: 'gemini' | 'openai';
  /**
   * Who turns speech into text in Raw and in the speech step of AI. The phone
   * reports the provider it will use: the user's choice, or Groq on a phone
   * that has a Groq key and no Gemini key. Older native builds omit it;
   * treat missing as Gemini.
   */
  speechProvider: 'gemini' | 'groq';
  openaiLiveModel: string;
  openaiKeySet: boolean;
  spokenLanguage: string;
  vocabularyHints: string[];
  systemPrompt: string;
  /** How the AI prompt combines with Odicto's built-in instructions. */
  systemPromptMode: 'append' | 'replace';
  polishProvider: 'gemini' | 'openrouter';
  polishModel: string;
  polishSystemPrompt: string;
  polishSystemPromptMode: 'append' | 'replace';
  groqKeySet: boolean;
  haptics: boolean;
  /** 0 off, 1 light, 2 medium, 3 strong. Replaces the old boolean for the user. */
  hapticLevel: number;
  tapTolerance: 0 | 1 | 2;
  autocorrectEnabled: boolean;
  /** On-device glide (swipe) typing. Older native builds omit it; treat missing as on. */
  glideTypingEnabled: boolean;
  /** Romanized Hindi for Raw, AI and Live. Older native builds omit it; treat missing as off. */
  hinglishOutput: boolean;
  keySize: 'small' | 'medium' | 'large';
  keyFont: 'system' | 'instrument';
  pinnedEmoji: string[];
  showTextPreview: boolean;
  paused: boolean;
  geminiKeySet: boolean;
  openrouterKeySet: boolean;
  openSettings?: boolean;
};
export type OpenRouterModel = {
  id: string;
  name: string;
  free: boolean;
  contextLength: number;
  reasoning: boolean;
};
/** One question to a provider: does this key work? `rejected` means the provider says the key is wrong. */
export type KeyCheck = {
  provider: 'gemini' | 'groq' | 'openrouter' | 'openai';
  result: { verdict: 'works' | 'rejected' | 'unknown'; message: string };
};
export type GeminiModel = { id: string; name: string };
export type HistoryItem = {
  id: string;
  text: string;
  /**
   * `confirmed`, `accepted_unverified`, `rejected_stale`, `typing_stopped` (Live
   * had typed a part) or `incomplete`.
   */
  outcome: string;
  createdAt: number;
};
/** Words the keyboard learned from "+ Word". Stored only on this device. */
export type PersonalWordsResult = { words: string[] };

export type OdictoVoicePlugin = {
  status(): Promise<VoiceSettings>;
  openrouterModels(): Promise<{ models: OpenRouterModel[] }>;
  geminiModels(): Promise<{ models: GeminiModel[] }>;
  /** Asks the key's own provider whether the key works. Stores nothing. */
  checkKey(request: {
    provider: KeyCheck['provider'];
    key: string;
  }): Promise<KeyCheck['result']>;
  save(
    settings: Partial<VoiceSettings> & {
      geminiKey?: string;
      groqKey?: string;
      openrouterKey?: string;
      openaiKey?: string;
    },
  ): Promise<void>;
  /** Up to 200 rows, newest first. */
  history(): Promise<{ entries: HistoryItem[] }>;
  deleteHistory(request: { id: string }): Promise<void>;
  clearHistory(): Promise<void>;
  feedback(): Promise<void>;
  /** Optional: older native builds do not have the personal dictionary. */
  personalWords?(): Promise<PersonalWordsResult>;
  addPersonalWord?(args: { word: string }): Promise<PersonalWordsResult>;
  removePersonalWord?(args: { word: string }): Promise<PersonalWordsResult>;
  clearPersonalWords?(): Promise<PersonalWordsResult>;
};

export const voice = registerPlugin<OdictoVoicePlugin>('OdictoVoice');
