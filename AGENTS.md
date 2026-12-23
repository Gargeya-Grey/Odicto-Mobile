# Odicto agent guide

## Workflow

1. Read `docs/architecture.md` before changing the boundary between React and Kotlin.
2. Preserve the single npm lockfile.
3. Run the narrow package checks while editing, then `npm run verify` before completion.
4. For Android work, run `npm run build` and `npm run android:sync` after any change under `apps/mobile/src` (the Gradle build refuses an old web build: `checkWebAssets`), then run `gradlew.bat :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest :app:lintDebug` from `apps/mobile/android` with JDK 21 and SDK 35. Lint must end with 0 errors: its `NewApi` check is what keeps Android 6 (`minSdkVersion` 23) from crashing on a newer call. Record physical-device checks separately; automated checks are not proof of host-app insertion or overlay/IME reliability.

## Runtime boundaries

- Kotlin owns Android IME focus, secure-field policy, overlay, microphone foreground service, Room, DataStore, Keystore, and cursor insertion.
- React owns onboarding, settings, and history presentation.
- Odicto has no server. Kotlin calls the providers directly with the user's own keys. Do not add a backend, a managed key, or an Odicto server address without the owner's decision.

## Security invariants

- A build contains no key and no secret. Every provider key is the user's own (BYOK): it uses Android Keystore and is transmitted only for the selected request, to its own provider.
- Audio is request-scoped and unretained, with one exception (owner's decision, 23 Dec 2026): the recording of a failed dictation stays in memory, never on disk, for at most 10 minutes (a retry already on its way may finish) so the user can tap Retry. It is erased on success, on Cancel, on expiry and when a new recording starts, and it is sent again only on that tap, to the provider the user has chosen. History remains device-only.
- Logs exclude audio, transcripts, prompts, context, tokens, and credentials.
- Every insertion revalidates the operation, active editor session/target, selection, and `EditorPolicy`. API acceptance is not confirmed insertion; report delivery separately from local history persistence, keep explicit Copy recovery, and never auto-retry ambiguous delivery.
- Voice input is refused in password, phone, numeric/payment-like, no-personalized-learning, and unsupported fields. Emoji and clipboard follow the same rule. Ordinary typing stays allowed in numeric and phone fields. The floating control stays on screen in protected fields but disabled rather than hidden.
- `DictationCoordinator` routes insertion to the Odicto IME while it is the active keyboard. The build is a single version and ships no accessibility service: Google Play Protect blocks an APK installed from a browser or file manager when it declares that permission, so the Odicto IME is the only insertion channel. Do not add `BIND_ACCESSIBILITY_SERVICE`, SMS or notification-listener permissions. The floating microphone dictates only while Odicto is the active keyboard.
- Clipboard capture is off on a new install until the user turns it on in the setup row or the clipboard panel (the Paste suggestion needs it). When on, it is automatically local only while Odicto is the default IME in an eligible field and Android permits access; honor the disable switch and skip marked-sensitive clips. Keep 50 exact-text unpinned entries plus persistent pins in the dedicated DataStore. Read `docs/privacy-and-security.md` before changing capture, retention, or editor guard reads.
- Cursor gestures stay disabled during voice/AI selection work. Emoji and clipboard panels replace the key grid. Preserve strict key bounds and synchronous configured key haptics; keyboard-only layout changes leave the floating overlay's appearance and gestures unchanged.
- The update check is the only request the app makes on its own: main app open, at most once an hour, only while the user's switch is on, to GitHub's public release list. It sends nothing identifying, reads only version numbers, never downloads or installs, and builds the release-page URL from the validated version, never from the response. Read `docs/android-development.md` ("Update check") before changing it.
- Light and dark are one setting (`AppearanceStore`, default follows the phone) for the app, the keyboard and the floating microphone. Native colours come only from `values/odicto_colors.xml` and `values-night/odicto_colors.xml` (identical names) through a context built by `OdictoTheme.themed`; do not add colour literals to Kotlin or XML, and add every new colour to both files. A theme change rebuilds views, so views read their colours once at construction. Read `docs/architecture.md` before changing it.
- Use the keyboard microphone when overlay behavior is unavailable.

## Branch references

- Android permissions, IME, overlay, foreground recording, or device tests: read `docs/android-development.md` and `docs/research/mobile-platform-constraints.md`.
- Providers, models, keys, data handling, logging, or disclosures: read `docs/privacy-and-security.md`.
- Releases, version bumps, or release signing: read `CONTRIBUTING.md#releases-maintainer`.
