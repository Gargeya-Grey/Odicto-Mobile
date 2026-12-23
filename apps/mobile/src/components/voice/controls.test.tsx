import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it } from 'vitest';
import { ConfirmInPlace, Row, Switch } from './controls';

const noop = () => undefined;

describe('Row', () => {
  it('does not describe a control with help that is closed', () => {
    const html = renderToStaticMarkup(
      <Row
        title="Glide typing"
        secondary="One short line."
        info="A long hidden explanation."
        trailing={({ describedBy }) => (
          <Switch
            label="Glide typing"
            checked={false}
            onChange={noop}
            describedBy={describedBy}
          />
        )}
      />,
    );
    const described = /aria-describedby="([^"]*)"/.exec(html)?.[1];
    expect(described).toMatch(/-s$/);
    expect(described).not.toContain('-i');
  });
});

describe('ConfirmInPlace', () => {
  it('asks the question with a danger answer and Cancel', () => {
    const html = renderToStaticMarkup(
      <ConfirmInPlace
        label="Confirm removing the key"
        question="Remove your Gemini key from this phone?"
        action="Remove"
        onConfirm={noop}
        onCancel={noop}
      />,
    );
    expect(html).toContain('role="group"');
    expect(html).toContain('aria-label="Confirm removing the key"');
    expect(html).toContain('<p>Remove your Gemini key from this phone?</p>');
    expect(html).toMatch(/data-tone="danger"[^>]*>Remove<\/button>/);
    expect(html).toMatch(/>Cancel<\/button>/);
  });

  it('holds both answers still while work runs', () => {
    const html = renderToStaticMarkup(
      <ConfirmInPlace
        label="x"
        question="?"
        action="Remove"
        onConfirm={noop}
        onCancel={noop}
        disabled
        busy
      />,
    );
    expect(html.match(/disabled=""/g)).toHaveLength(2);
  });
});
