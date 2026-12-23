import {
  Capacitor,
  registerPlugin,
  type PluginListenerHandle,
} from '@capacitor/core';

export type OnboardingStatus = {
  microphone: boolean;
  imeEnabled: boolean;
  imeSelected: boolean;
  overlay: boolean;
  notifications: boolean;
  /** Whether this build ships the floating microphone at all. */
  overlaySupported: boolean;
  /** Whether copied text is saved; null when the saved choice cannot be read. */
  clipboardSaving: boolean | null;
};
const plugin = registerPlugin<{
  status(): Promise<OnboardingStatus>;
  requestMicrophone(): Promise<void>;
  requestNotifications(): Promise<void>;
  openKeyboardSettings(): Promise<void>;
  showKeyboardPicker(): Promise<void>;
  openOverlaySettings(): Promise<void>;
  setClipboardSaving(options: { enabled: boolean }): Promise<void>;
  addListener(
    eventName: 'statusChanged',
    listener: () => void,
  ): Promise<PluginListenerHandle>;
}>('OdictoOnboarding');
export const onboarding = {
  supported: Capacitor.getPlatform() === 'android',
  status: () => plugin.status(),
  requestMicrophone: () => plugin.requestMicrophone(),
  requestNotifications: () => plugin.requestNotifications(),
  openKeyboardSettings: () => plugin.openKeyboardSettings(),
  showKeyboardPicker: () => plugin.showKeyboardPicker(),
  openOverlaySettings: () => plugin.openOverlaySettings(),
  setClipboardSaving: (enabled: boolean) =>
    plugin.setClipboardSaving({ enabled }),
  /**
   * Fires when something changed outside the page while it stays on screen: the
   * default or enabled keyboards (the system picker), the floating microphone (the
   * tile in the shade), the mode or the clipboard switch (the keyboard).
   */
  onStatusChanged: (listener: () => void) =>
    plugin.addListener('statusChanged', listener),
};
