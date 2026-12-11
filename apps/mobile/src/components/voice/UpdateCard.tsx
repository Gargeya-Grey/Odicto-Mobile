import { describeUpdate } from '../../lib/updateCard';
import type { UpdateStatus } from '../../native/update';
import { Group, Row } from './controls';

/**
 * "Odicto 1.2.0 is available" with its Download button: one row, for Home
 * and for Settings under "Check now". Nothing when up to date. "Not now"
 * shows only where `onDismiss` is given.
 */
export function UpdateOfferRow({
  status,
  onDownload,
  onDismiss,
}: {
  status: UpdateStatus | null;
  onDownload: () => void;
  onDismiss?: () => void;
}) {
  const text = describeUpdate(status);
  if (!text) return null;
  return (
    <Row
      title={text.title}
      secondary={text.line}
      below={() => (
        <div className="voice-actions">
          <button
            type="button"
            className="voice-btn voice-btn-primary"
            onClick={onDownload}
          >
            Download
          </button>
          {onDismiss && (
            <button
              type="button"
              className="voice-btn voice-btn-tertiary"
              onClick={onDismiss}
            >
              Not now
            </button>
          )}
        </div>
      )}
    />
  );
}

/** The update offer as a card at the top of Home, with Download and Not now. */
export function UpdateCard({
  status,
  onDownload,
  onDismiss,
}: {
  status: UpdateStatus | null;
  onDownload: () => void;
  onDismiss: () => void;
}) {
  if (!describeUpdate(status)) return null;
  return (
    <section className="voice-section" aria-label="Update available">
      <Group>
        <UpdateOfferRow
          status={status}
          onDownload={onDownload}
          onDismiss={onDismiss}
        />
      </Group>
    </section>
  );
}
