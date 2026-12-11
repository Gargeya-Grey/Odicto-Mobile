import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it } from 'vitest';
import type { UpdateStatus } from '../../native/update';
import { UpdateCard, UpdateOfferRow } from './UpdateCard';

const noop = () => undefined;
const offered: UpdateStatus = {
  enabled: true,
  available: true,
  version: '1.12.0',
  current: '1.11.1',
  checkedAt: 1,
  failed: false,
};
const row = (status: UpdateStatus | null, onDismiss?: () => void) =>
  renderToStaticMarkup(
    <ul>
      <UpdateOfferRow status={status} onDownload={noop} onDismiss={onDismiss} />
    </ul>,
  );

describe('UpdateOfferRow', () => {
  it('offers Download where the user checked, without Not now', () => {
    const html = row(offered);
    expect(html).toContain('Odicto 1.12.0 is available');
    expect(html).toContain('>Download</button>');
    expect(html).not.toContain('Not now');
  });

  it('adds Not now only where a dismiss action exists', () => {
    expect(row(offered, noop)).toContain('>Not now</button>');
  });

  it('renders nothing when there is no newer version or the check is off', () => {
    expect(row(null)).toBe('<ul></ul>');
    expect(row({ ...offered, available: false, version: null })).toBe(
      '<ul></ul>',
    );
    expect(row({ ...offered, enabled: false })).toBe('<ul></ul>');
  });
});

describe('UpdateCard', () => {
  it('is the same offer as a Home card with both actions', () => {
    const html = renderToStaticMarkup(
      <UpdateCard status={offered} onDownload={noop} onDismiss={noop} />,
    );
    expect(html).toContain('aria-label="Update available"');
    expect(html).toContain('>Download</button>');
    expect(html).toContain('>Not now</button>');
    expect(
      renderToStaticMarkup(
        <UpdateCard status={null} onDownload={noop} onDismiss={noop} />,
      ),
    ).toBe('');
  });
});
