import {
  useCallback,
  useEffect,
  useLayoutEffect,
  useRef,
  useState,
  type CSSProperties,
} from 'react';
import type { HistoryItem } from '../../native/voice';
import { copyToClipboard } from '../../lib/clipboard';
import { formatRelativeTime } from '../../lib/relativeTime';
import { Check, Copy, Trash2 } from './icons';

const COPIED_MS = 1200;

/**
 * Only what did not go in, or only a part of it, gets a badge. No badge is no claim: the line beside
 * the microphone says at once when the app never showed the words, and older
 * versions could not tell for any dictation.
 */
const BADGE: Record<string, string> = {
  incomplete: 'Incomplete',
  rejected_stale: 'Not inserted',
  typing_stopped: 'Typing stopped',
};

/** A clock that ticks every 30 s while a history list is on screen. */
export function useNow() {
  const [now, setNow] = useState(() => Date.now());
  useEffect(() => {
    const timer = window.setInterval(() => setNow(Date.now()), 30_000);
    return () => window.clearInterval(timer);
  }, []);
  return now;
}

/** Copy one entry and show a check on its button for 1.2 s. */
export function useCopyFeedback(
  onCopied: () => void,
  onCopyFailed: () => void,
) {
  const [copiedId, setCopiedId] = useState<string | null>(null);
  const timer = useRef<number | undefined>(undefined);
  useEffect(() => () => window.clearTimeout(timer.current), []);
  const copy = useCallback(
    (item: HistoryItem) => {
      void copyToClipboard(item.text)
        .then((copied) => {
          if (!copied) {
            onCopyFailed();
            return;
          }
          onCopied();
          setCopiedId(item.id);
          window.clearTimeout(timer.current);
          timer.current = window.setTimeout(() => setCopiedId(null), COPIED_MS);
        })
        .catch(onCopyFailed);
    },
    [onCopied, onCopyFailed],
  );
  return { copiedId, copy };
}

/** A row in the shape of a two-line entry, while the first read runs. */
export function SkeletonEntry() {
  return (
    <li className="voice-entry" aria-busy="true">
      <span className="voice-skeleton voice-skeleton-meta" />
      <span className="voice-skeleton-text">
        <span className="voice-skeleton voice-skeleton-line" />
        <span className="voice-skeleton voice-skeleton-line" />
      </span>
    </li>
  );
}

/** One history entry: when it was, the text, and a copy button (or, while editing, delete). */
export function HistoryEntry({
  item,
  now,
  copied,
  onCopy,
  onDelete,
  lines,
  expandable,
}: {
  item: HistoryItem;
  now: number;
  copied: boolean;
  onCopy: (item: HistoryItem) => void;
  /** Given in edit mode: delete takes the place of copy. */
  onDelete?: (item: HistoryItem) => void;
  /** Lines shown before the text is cut. */
  lines: number;
  /** Offer "Show more" when the text is cut. */
  expandable?: boolean;
}) {
  const text = useRef<HTMLParagraphElement>(null);
  const [expanded, setExpanded] = useState(false);
  const [cut, setCut] = useState(false);
  useLayoutEffect(() => {
    const element = text.current;
    if (!element || expanded) return;
    const measure = () =>
      setCut(element.scrollHeight > element.clientHeight + 1);
    measure();
    window.addEventListener('resize', measure);
    return () => window.removeEventListener('resize', measure);
  }, [item.text, expanded, lines]);

  const time = formatRelativeTime(item.createdAt, now);
  const badge = BADGE[item.outcome];
  return (
    <li className="voice-entry">
      <p className="voice-entry-meta">
        <time
          className="voice-num"
          dateTime={new Date(item.createdAt).toISOString()}
          title={new Date(item.createdAt).toLocaleString()}
        >
          {time}
        </time>
        {badge && (
          <>
            <span className="voice-sr"> · </span>
            <span className="voice-badge" data-outcome={item.outcome}>
              {badge}
            </span>
          </>
        )}
      </p>
      {onDelete ? (
        <button
          // Its own element, so a press cannot carry over from the copy button.
          key="delete"
          type="button"
          className="voice-icon-btn voice-copy"
          aria-label={`Delete dictation, ${time}`}
          onClick={() => onDelete(item)}
        >
          <Trash2 size={20} />
        </button>
      ) : (
        <button
          key="copy"
          type="button"
          className="voice-icon-btn voice-copy"
          data-copied={copied ? 'true' : undefined}
          aria-label={copied ? 'Copied' : 'Copy dictation'}
          onClick={() => onCopy(item)}
        >
          <span className="voice-copy-icon" data-icon="copy">
            <Copy size={20} />
          </span>
          <span className="voice-copy-icon" data-icon="check">
            <Check size={20} />
          </span>
        </button>
      )}
      <p
        ref={text}
        className="voice-entry-text"
        data-clamped={expanded ? undefined : 'true'}
        style={{ '--lines': lines } as CSSProperties}
      >
        {item.text}
      </p>
      {expandable && (cut || expanded) && (
        <button
          type="button"
          className="voice-link voice-entry-more"
          aria-expanded={expanded}
          onClick={() => setExpanded((value) => !value)}
        >
          {expanded ? 'Show less' : 'Show more'}
        </button>
      )}
      <span className="voice-sr" role="status">
        {copied ? 'Copied' : ''}
      </span>
    </li>
  );
}
