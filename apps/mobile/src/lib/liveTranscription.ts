export const OPENAI_LIVE_MODELS = [
  { value: 'gpt-live-transcribe', label: 'GPT Live Transcribe' },
  { value: 'gpt-realtime-whisper', label: 'GPT Realtime Whisper' },
] as const;

/** The only Gemini Live model. Odicto sends nothing else to Gemini Live. */
export const DEFAULT_GEMINI_LIVE_MODEL = 'gemini-transcribe-live-1';

// Dedicated transcription model documented by Google; conversational audio models use a different setup.
export const GEMINI_LIVE_MODELS = [
  { value: DEFAULT_GEMINI_LIVE_MODEL, label: 'Gemini Transcribe Live 1' },
] as const;

/** Older builds saved this id. The phone reads it as the current model, so the app does too. */
const RETIRED_GEMINI_LIVE_MODELS = new Set(['gemini-3.5-transcribe-live']);

/** The model the phone will use for a stored id: blank or retired reads as the current one. */
export function normalizeGeminiLiveModel(stored: string | undefined): string {
  const id = (stored ?? '').trim();
  return id === '' || RETIRED_GEMINI_LIVE_MODELS.has(id)
    ? DEFAULT_GEMINI_LIVE_MODEL
    : id;
}

export function geminiLiveModelGroups(search: string, rawCurrent: string) {
  const current = normalizeGeminiLiveModel(rawCurrent);
  const query = search.trim().toLowerCase();
  const matches = (option: { value: string; label: string }) =>
    `${option.label} ${option.value}`.toLowerCase().includes(query);
  const included = GEMINI_LIVE_MODELS.filter(matches);
  const saved =
    current && !GEMINI_LIVE_MODELS.some((option) => option.value === current)
      ? [{ value: current, label: current }].filter(matches)
      : [];
  return [
    ...(included.length
      ? [{ label: 'Live transcription', options: included }]
      : []),
    ...(saved.length ? [{ label: 'Current model', options: saved }] : []),
  ];
}

export function geminiLiveModelLabel(rawCurrent: string) {
  const current = normalizeGeminiLiveModel(rawCurrent);
  return (
    GEMINI_LIVE_MODELS.find((option) => option.value === current)?.label ??
    current
  );
}

export function liveProviderOptions(openaiKeySet: boolean, current: string) {
  return [
    { value: 'gemini', label: 'Gemini' },
    ...(openaiKeySet || current === 'openai'
      ? [{ value: 'openai', label: 'OpenAI', disabled: !openaiKeySet }]
      : []),
  ];
}
