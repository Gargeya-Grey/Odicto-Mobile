import type { VoiceSettings } from '../../native/voice';
import { showLegacyGroqKey } from '../../lib/providerKeys';
import { Chip, Row } from './controls';

/**
 * Odicto no longer uses Groq. A key saved by an older version stays in
 * Android Keystore until the user removes it, so this row exists only while
 * that key does. It has no input: nothing can save a Groq key any more.
 */
export function LegacyGroqRow({
  settings,
  onRemove,
}: {
  settings: Pick<VoiceSettings, 'groqKeySet'> | null;
  onRemove: () => void;
}) {
  if (!showLegacyGroqKey(settings)) return null;
  return (
    <Row
      title="Groq key"
      badge={<Chip>Saved</Chip>}
      secondary="Odicto no longer uses this key. Remove it to delete it from this phone."
      action={
        <button
          type="button"
          className="voice-link"
          aria-label="Remove saved Groq key"
          onClick={onRemove}
        >
          Remove
        </button>
      }
    />
  );
}
