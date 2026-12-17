# Omnidex GA (Android)

Wrapper app for **omni.gatcg.com** plus native Grand Archive tools.

| Tab | What it does |
|---|---|
| **Omnidex** | WebView of omni.gatcg.com. Cookies persist, popup sign-in windows, file upload, store-locator GPS, external links open in Chrome Custom Tabs. |
| **Tools** | The original native features: Profile (scores/emblems), Events (info, players, standings, pairings, decklists), Deck validator. IDs are read from the Omnidex WebView ("Ambil ID dari Omnidex"): current page URL, links, and the logged-in account's storage. |
| **Life** | Damage-counter tracker (starts at 0, shows remaining Life), generic named counters (Sheen, Preparation, Static, ...), Lv stepper that sets Life from champion card data (api.gatcg.com), undo/history, D6/coin/random first player, 2–4 players. Player 1 is at the bottom in 2P. |
| **Rules** | Live from rules.gatcg.com (the page linked from gatcg.com/article/rules): table of contents, changelog/rulings, full-text search, offline download, auto-refresh when the changelog's newest entry changes. |

## Build with GitHub
1. Create an empty GitHub repo, then:
   ```bash
   git init && git add . && git commit -m "Omnidex GA"
   git branch -M main
   git remote add origin https://github.com/<you>/<repo>.git
   git push -u origin main
   ```
2. Open **Actions → Android CI**. When it finishes, download the `omnidex-debug-apk` artifact and install it.
3. Release: `git tag v1.1 && git push --tags` publishes a GitHub Release with the APK.
4. Optional signed release: add secrets `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`.

## Google login
Google blocks sign-in inside embedded WebViews. The app uses a "Chrome-like" user agent and drops the
`X-Requested-With` header (Settings → *Mode kompatibel login Google*, on by default). This is not an
official Google feature and may stop working; if blocked, the app offers **Login lewat Chrome**.
A fully supported native login would need Grand Archive to authorize this app for accounts.gatcg.com.

## Keeping the login
- **Same signature on every build**: `app/omnidex-shared.keystore` signs debug and release builds, so a new APK updates the
  installed app in place (no uninstall) and cookies/data stay. Do not delete or regenerate this file. If you uninstall an APK
  that was signed with an older, different key, Android requires one uninstall (login is lost once).
- **Uninstall / new phone**: Omnidex tab -> Settings -> *Simpan sesi login ke file* (AES-GCM encrypted with your passphrase),
  then *Pulihkan sesi dari file* after reinstalling. Best-effort: cookies + omni.gatcg.com localStorage.
- Android Auto Backup rules also include the WebView cookies (works for Google-backup restores, not for sideloaded installs).

## In-app update (GitHub Releases)
Omnidex tab -> Settings -> *Cek update*. The app reads `releases/latest` of the repo (auto-filled from `GITHUB_REPOSITORY`
on GitHub Actions builds, editable in Settings), compares the tag (`v1.2`) with the installed version, downloads the APK
and opens the system installer. It also checks silently at most every 12 hours. Requirements: public repo, tags like `v1.2`,
APK attached to the release (the workflow does this), and "install unknown apps" allowed for this app once.

## Language & theme
- UI is English by default; Settings -> Language switches to Bahasa Indonesia (`Strings.kt`: add `"English" to "Indonesia"` pairs to translate more).
- Glass theme (`Glass.kt`): gradient + soft blobs background, translucent panels, floating bottom navigation, floating Omnidex controls.

## Phone vs tablet
`Adaptive.kt`: `isTablet()` = smallest width >= 600dp, `isWide()` = tablet and width >= 700dp.
Phone: floating bottom nav, single pane. Tablet: floating side rail; Cards and Rules become list + detail panes in landscape;
Life shows a 2x2 grid with bigger controls. The calculator locks rotation (phone: portrait, tablet: current orientation); toggle with the lock icon.
