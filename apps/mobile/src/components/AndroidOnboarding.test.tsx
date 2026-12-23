import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it, vi } from 'vitest';
import type { OnboardingStatus } from '../native/onboarding';

vi.mock('../native/onboarding', () => ({ onboarding: { supported: true } }));
const { AndroidOnboarding } = await import('./AndroidOnboarding');

const done: OnboardingStatus = {
  microphone: true,
  imeEnabled: true,
  imeSelected: true,
  overlay: false,
  notifications: false,
  overlaySupported: true,
  clipboardSaving: false,
};
const list = (keys?: { ready: boolean }) =>
  renderToStaticMarkup(
    <AndroidOnboarding
      status={done}
      keys={
        keys && { ...keys, label: 'Add your Gemini key', open: () => undefined }
      }
    />,
  );

describe('AndroidOnboarding', () => {
  it('is not complete while the key is missing', () => {
    const html = list({ ready: false });
    expect(html).toContain('Add your Gemini key');
    expect(html).not.toContain('Setup complete');
  });

  it('is complete once the key is saved, and where no key is asked for', () => {
    expect(list({ ready: true })).toContain('Setup complete');
    expect(list()).toContain('Setup complete');
  });
});
