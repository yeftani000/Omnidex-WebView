# Omnidex GA (Android)

A wrapper app for **omni.gatcg.com** plus native Grand Archive tools. Kotlin + Jetpack Compose, glass-style UI.
English by default, Bahasa Indonesia in Settings → Language.

| Tab | What it does |
|---|---|
| **Omnidex** | WebView of omni.gatcg.com. Cookies persist, sign-in popup windows, file upload, store-locator GPS, external links open in Chrome Custom Tabs. A floating, draggable, collapsible control pill (back / reload / home / open in Chrome) remembers its state. |
| **Cards** | Card browser on api.gatcg.com: search by card name or effect text, Set / Type / Element / Class filters, cached API responses with next-page prefetch, endless scroll with skeleton loaders, local WebP thumbnail cache. Detail view with editions, errata/rulings, legality, and flip for double-sided cards (any number of faces the API reports). |
| **Tools** | Profile (season scores/emblems), Events (info, players, standings, pairings, decklists), and a **Deck builder** with built-in validation (card search, tap a card for full details, main/material/sideboard, saved decks, copy/share/save-as-file export, import, validate). Player/Event IDs can be read from the Omnidex WebView ("Get IDs from Omnidex"). |
| **Life** | Fullscreen damage-counter calculator with a centre orb (tap: wheel with exit / players / dice / history / undo / rotation lock / layout; hold: new game) and tap-for-details player sheets (Spirit, Champion, Lv, Life modifier, counters): damage starts at 0 and shows remaining Life; Spirit (Lv 0) and Champion pickers with card art as the panel background; Life auto-set per level from card data; Life modifier; generic named counters (Sheen, Preparation, Static, …); undo/history; D6 / coin / random first player; 2–4 players; rotation lock. |
| **Rules** | Live from rules.gatcg.com: table of contents, changelog/rulings, full-text search, offline download, auto-refresh when the changelog changes. |
| **Settings** | Language, Google sign-in compatibility mode, login session save/restore/log out, update check, image cache. |

Phone: floating bottom navigation, single pane. Tablet (smallest width ≥ 600 dp): floating side rail; Cards and Rules become list + detail panes in landscape; Life uses a 2×2 grid (2 players in landscape: side by side / facing / stacked, switchable). See `Adaptive.kt`.

## Build with GitHub
- `.github/workflows/android.yml` runs `gradle :app:assembleDebug` on every push to `main` (no Gradle wrapper is committed; CI pins Gradle 8.9 and JDK 17). Download the `omnidex-debug-apk` artifact from the run.
- Release: `git tag v1.2 && git push --tags` publishes a GitHub Release with the APK.
- compileSdk/targetSdk 34, minSdk 24, Compose BOM 2024.09.00, Haze 1.0.0 (blur needs Android 12L / API 32+; older versions show only the tint).

## Signing and updates
`app/omnidex-shared.keystore` signs both debug and release builds, so each new APK installs over the old one and keeps data and login.
**This key and its password are in the repo.** Anyone with repo access could sign an APK that installs over yours. Before wider distribution,
create a new key, store it in GitHub Secrets (`KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`), and remove it from the repo
(existing installs then need one reinstall; save the login session first).

In-app update: Settings → *Check for updates*. Reads `releases/latest` of the repo (filled from `GITHUB_REPOSITORY` on CI builds), compares the tag
(`v1.2`) with the installed version, downloads the APK and opens the system installer. Needs a public repo and "install unknown apps" allowed once.

## Google sign-in
Google blocks sign-in inside embedded WebViews. The app uses a Chrome-like user agent and drops the `X-Requested-With` header
(Settings → *Google sign-in compatibility mode*, on by default). This is not an official Google feature and may stop working; if blocked, the app offers
**Sign in with Chrome**. A supported native login would need Grand Archive to authorize the app for accounts.gatcg.com.

## Keeping the login
- Same signature on every build (see above) → updates keep app data.
- After uninstall or on a new phone: Settings → *Save login session to file…* (AES-GCM, your passphrase), then *Restore session from file…* after reinstalling.
  Best effort: cookies + omni.gatcg.com localStorage.
- Android Auto Backup rules include the WebView cookies (works for Google-backup restores, not for sideloaded installs).

## Code map (`app/src/main/java/com/example/omnidex/`)
`MainActivity.kt` activity/tabs/layout · `Glass.kt` theme, background, nav bar, press animation · `Adaptive.kt` phone/tablet · `OmniWeb.kt` WebView, popup, session ·
`Cards.kt`, `Thumbs.kt` card browser and thumbnail cache · `Tools.kt`, `Api.kt` profile/events/validator and API calls · `LifeCounter.kt`, `Rules.kt`, `Settings.kt` ·
`Strings.kt` translations (add `"English" to "Indonesia"` pairs) · `Updater.kt` · `SessionBackup.kt`.

## Known notes
- `MainActivity.kt` contains a temporary crash reporter (shows the stack trace of the previous crash on next launch). Remove it once the app is stable.
- `haze()` wraps the content; the floating nav bar must stay outside it, not as a child. The tablet rail has no blur.
