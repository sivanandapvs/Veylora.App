# Veylora OTT Theme & Profile Hub Redesign

This document covers the cohesive Veylora visual design system, theme/Night modes, contrast rules, edge-to-edge behavior, and unified Profile Hub.

---

## 1. Centralized Design Tokens (`ui/src/shared/kotlin/com/tmplayer/ui/theme/`)

- **Schemes & Modes (`Palette.kt`, `Appearance.kt`)**:
  - `TmSchemes.Dark`: Near-hueless deep cinema obsidian ground (`#080713`) with stepped surface containers (`surfaceContainerLow` `#15181B`, `surfaceContainerHigh` `#23272A`) and high-contrast muted/primary text (`muted` >= 4.5:1, verified by `ThemeTokensTest`).
  - `TmSchemes.Light`: Crisp daylight ground (`#F6FAFD`) with matching surface steps (`#FFFFFF` / `#EAEEF2`) and >= 15:1 hero contrast.
  - `TmSchemes.Night`: Near-black evening ground (`#080809`) with softer contrast text (`#DAD8DE` / `#AAA6B0`) and neutral slate surfaces (`#131315`..`#28282D`).
  - `TmSchemes.Black` (`pureBlack()`): True `#000000` OLED ground enabled automatically under `ThemeChoice.LiquidAmoled` or when Pure Black is toggled in `System` (dark) or `Dark` modes (`pureBlackGround`).
  - `LocalLiquidAmoled` & `Floating` (`Surfaces.kt`): `LiquidGlass` translucent fill (`0.88f`) and icy-blue edge hairline (`#72D8F5` at `0.32f` alpha), shared `Corner` (`ExtraSmall`, `Small`, `Medium`, `Large`, `ExtraLarge`), `Focus` (`Edge = 3.dp`, `Ring = 2.dp`), `Floating.DialogShape`, `FloatingTone`, and `focusRing`/`focusDrawn`.
  - Localized `ThemeChoice` strings under `en.json` (`theme.liquid`, `theme.liquid_detail`, `theme.liquid_short`, `theme.night`, `theme.night_detail`), replacing previous hardcoded `"Liquid AMOLED"` / `"Liquid"` strings.

---

## 2. Edge-to-Edge System Bars & Cross-Screen Consistency

- **`SyncSystemBars()` (`app/src/main/java/com/tmplayer/ui/theme/Theme.kt`)**: Extracted from `MainActivity` and shared across activities (`MainActivity` and `TorBoxActivity`) to keep Android status bar icons, navigation bar icons (`isAppearanceLightStatusBars = !dark`, `isAppearanceLightNavigationBars = !dark`), and window drawable background (`Tone.background`, null on TV to prevent overdraw) aligned with `TMPlayerTheme`, eliminating white flashes on transitions and theme switches.
- **`TorBoxActivity` OTT Redesign (`app/src/main/java/com/tmplayer/torbox/TorBoxActivity.kt`)**: Audited all screens/dialogs in `app/`; replaced the final stock Material screen (`Surface`/`Card`/`Button`/`OutlinedButton`/`AlertDialog`) with `enableEdgeToEdge()`, `SyncSystemBars()`, `Tone.background`/`Tone.surface`/`Tone.outline`/`Tone.danger`, styled `OutlinedTextField` + `focusRing`, `TmButton`, `TmSecondaryButton`, destructive `TmButton(destructive = true)`, `TmAlertDialog`, `BrandLockup`, and localized `strings.torboxSubtitle`.
- **Android Night Bridge (`AppNightMode.kt`)**: Syncs `UiModeManager.setApplicationNightMode(...)` on API 31+ phones cleanly.

---

## 3. Interactive Theme & Night Mode Live Preview (`AppearancePreview.kt`, `SettingsScreen.kt`)

- `AppearancePreview` renders a live OTT showcase card (gradient poster, title/subtitle typography scale, accent progress bar, Play CTA button) plus a horizontally scrollable **5-Preset Preview Strip** (**System**, **Light**, **Dark**, **Night**, **Liquid**) built directly from `TmSchemes.of(...)` so users can compare grounds/surfaces/accents side-by-side and tap any preset for instant live switching.
- Verified by `AppearancePreviewAndThemeTest` (`app/src/test/java/com/tmplayer/ui/theme/AppearancePreviewAndThemeTest.kt`) and `ThemeTokensTest` (including Night and Pure Black contrast assertions).

---

## 4. Unified OTT Profile Hub (`TouchNav.kt`, `TvTopBar.kt`, `MainActivity.kt`)

- **Phone (`TouchNav` & `ProfilePopover`)**: Displays the viewer's avatar + display name + connected provider indicator (`Telegram`, `Telegram · TorBox`), `ViewingSummary` counters (`Watching`, `Watched`, `Starred`), list destinations (`Favourites`, `Downloads`, `History`, `Watch Later`), and direct shortcuts to `TorBox`, `Sync & backup` (`SettingsPage.Account`), `Theme` (`SettingsPage.Appearance`), `Settings`, and app `Update`.
- **Android TV (`TvTopBar`)**: Mirrors the same `TorBox`, `Sync & backup`, and `Theme` quick-launch actions inside the Account `TvMenu` alongside existing library, refresh, and Settings actions.
