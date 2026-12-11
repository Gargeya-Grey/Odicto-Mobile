import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it } from 'vitest';
import { LegacyGroqRow } from './LegacyGroqRow';

describe('LegacyGroqRow', () => {
  it('renders nothing when no Groq key is saved', () => {
    expect(
      renderToStaticMarkup(
        <LegacyGroqRow settings={{ groqKeySet: false }} onRemove={() => {}} />,
      ),
    ).toBe('');
    expect(
      renderToStaticMarkup(
        <LegacyGroqRow settings={null} onRemove={() => {}} />,
      ),
    ).toBe('');
  });

  it('says the saved key is unused and offers Remove, with no key input', () => {
    const html = renderToStaticMarkup(
      <LegacyGroqRow settings={{ groqKeySet: true }} onRemove={() => {}} />,
    );
    expect(html).toContain('Groq key');
    expect(html).toContain('Saved');
    expect(html).toContain('Odicto no longer uses this key');
    expect(html).toContain('aria-label="Remove saved Groq key"');
    expect(html).not.toContain('<input');
  });
});
