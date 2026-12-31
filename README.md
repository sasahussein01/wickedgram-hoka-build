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

## v8 (in progress, not published until verified)

- Connection: Supabase session auto-refresh, reconnect on network return,
  backoff polling, honest connection state in the original dialogs header.
- Stickers: bundled Arabic pack in the original sticker panel.
- Premium emoji: packs under `hoka-assets/emoji/<pack>/` (+ `packs.json`)
  appear in the original premium-emoji tab; `.tgs/.webm/.webp` supported,
  animated in panel and chat, send/receive via Hoka.
- Settings sweep: MTProto-only rows hidden or honestly blocked; profile
  edit saves to Supabase; logout clears the Hoka session; calls/search/
  contacts-sync no longer spin forever.
- Restyle: original Telegram Theme system, midnight-blue + electric cyan +
  violet attheme assets (light + dark), no Sukoon, no new screens.
- Stars/gifts/developer: run `supabase/hoka-v8-stars-gifts-admin.sql` once
  in the Supabase SQL editor. Stars are a server ledger, gifts a server
  catalog, the developer panel (Settings, Ava's account only) charges
  stars, grants gifts, bans/unbans (RLS-enforced), broadcasts and sends
  anonymous messages — all admin checks are server-side by `auth.uid()`.
- Publish order: build -> emulator gate (screenshots) -> release +
  manifest last, only when the workflow is run with `publish=true`.
- Gifts are the ORIGINAL Telegram star gifts (real IDs/prices, e.g.
  Love Heart `5170145012310081615` = 15 stars) with their original `.tgs`
  animations bundled under `hoka-assets/gifts/`; no invented gifts.
  Current catalog: heart 15, gift box 25, rose 25, Santa bear 50,
  cake 50, bouquet 50, rocket 50, champagne 50, trophy 100, ring 100,
  gem 100. Served from the Hoka Supabase server, rendered by the original
  GiftSheet/profile UI.
