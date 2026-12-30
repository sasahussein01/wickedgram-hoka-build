# Wickedgram × Hoka — build + forced-update server

This repo builds Wickedgram with Telegram MTProto disabled and Supabase
(hoka-chat) sign-in inside the ORIGINAL Telegram phone-number page
(`LoginActivity.PhoneView` + Google button), and it is also the
forced-update server.

- Update manifest (checked by the app on every open):
  `https://raw.githubusercontent.com/sasahussein01/wickedgram-hoka-build/main/updates/latest.json`
- APKs: GitHub Releases `hoka-v<N>` (arm64-v8a + x86_64), SHA-256 + size in
  the manifest. The app asks for the install-unknown-apps permission first,
  then shows a non-dismissible forced-update dialog, downloads in-app,
  verifies SHA-256, and opens the Android installer.

## Publish a future update (one step)

1. Bump `HokaConfig.VERSION` in `hoka-src/HokaConfig.java` and
   `HOKA_BUILD_NUMBER` in `.github/workflows/build.yml` to the same new
   number; update `HOKA_NOTES_AR`.
2. Push and run the **build** workflow. CI builds both ABIs with the stable
   signing key (Actions secrets), publishes the release assets, and writes
   `updates/latest.json` last — that is the moment the forced dialog
   appears on John's phone at next open.
