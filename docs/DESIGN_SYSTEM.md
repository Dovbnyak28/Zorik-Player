# Design system

Cinema V2 foundations and their compatibility/acceptance contracts are documented in
[CINEMA_V2_DESIGN_SYSTEM.md](CINEMA_V2_DESIGN_SYSTEM.md). This is the current shared-component API;
screen layouts and playback ownership are unchanged by this stage.

Every screen is built from the tokens in `ui/theme/` and the components in `ui/components/`
(mainly `DesignSystemControls.kt`). User-facing chrome uses the app wrappers (`PrimaryButton`,
`SecondaryButton`, `SegmentedControl`, `uaTextFieldColors`) rather than raw Material defaults.
Material3 remains allowed for behavior-heavy primitives such as dialogs, switches, text fields,
progress indicators, pull-to-refresh and menus, provided their colors and typography are mapped to
`UaTheme`. A bare `MaterialTheme.*` value is acceptable only inside a shared component that performs
that mapping; screens read `UaTheme.palette` and the named type tokens directly.

**Colors specifically go through `UaTheme.palette` (see "Themes" below), not a bare Color.kt
constant.** The color names below (`Void`, `Azure`, `LabelPrimary`, ...) are still where the
*values* live, but a composable reads them as `UaTheme.palette.void`, `UaTheme.palette.azure`,
`UaTheme.palette.labelPrimary`, etc. - lowerCamelCase, off the active palette - so the app has more
than one selectable look. Spacing/radii/typography/motion tokens are unaffected by this and stay
plain top-level constants.

## Color (`ui/theme/Color.kt`)

- **Backgrounds** - `Void` (app background), `VoidElevated` (theme-tinted lift for elevated surfaces),
  `Surface1`/`Surface2` (card and row backgrounds, `Surface2` is the "raised" one - selected chip,
  pressed round button, progress track).
- **Accent** - `Azure`/`Azure2`, and `AzureGradient` (linear gradient between them) for primary
  actions (play button, selected navigation and selected segments).
- **Route health semantics** - `RouteGreen`/`RouteAmber`/`RouteRed`, each with a matching `*Glow`
  color at low alpha for soft glows behind status dots.
- **Text** - `LabelPrimary` (main text), `LabelSecondary` (secondary/hint text),
  `LabelTertiary` (muted supporting/disabled labels, kept AA-readable on raised surfaces).
- **Lines** - `Hairline`, a near-transparent white for 1dp borders/dividers.

## Spacing & shape (`ui/theme/Dimens.kt`)

- **Spacing** - `ScreenHPadding`/`CardPadding` (20dp), `ItemPadding` (14dp), `GapS`/`GapM`/`GapL`
  (8/14/20dp) for gaps between rows and sections.
- **Radii** - `RadiusList` (20), `RadiusCard` (24), `RadiusItem` (16, chips/small cards),
  `RadiusField` (14, text fields), `RadiusSeg`/`RadiusSegInner` (12/9, `SegmentedControl` shell and
  its sliding highlight).
- **Button sizes** - `PlayButtonSize` (66), `RoundButtonSize` (48), `IconButtonSize` (48),
  `TouchTargetMin` (48, minimum tappable area regardless of visual size).

## Typography (`ui/theme/Type.kt`)

All styles are tabular-figure `TextStyle`s (no `MaterialTheme.typography.*`):
`LargeTitle`/`Title` (screen/section headers), `CardTitle` (card headings), `BodyText` (semibold
body), `BodyRegular` (regular body/labels), `Caption`/`CaptionSemibold` (secondary text),
`Micro`/`SectionLabel`/`PillText`/`LiveText`/`TabLabel` (small-scale specialty labels -
pill text, tab bar labels, health-ring numerals). Pick the closest semantic match rather than
reaching for `MaterialTheme.typography.bodyMedium` etc.

Punctuation in string resources has one form per language: the apostrophe is `’` (English and
Ukrainian alike, never `\'` or `ʼ`), a dash between words is a spaced `—`, and quotes are `“…”` in
English and `«…»` in Ukrainian, Russian and Spanish. A straight `"` is never used: unescaped, the
resource compiler drops it from the screen. Lint's `TypographyQuotes` and
`scripts/check-string-typography.sh` enforce this in CI.

## Motion (`ui/theme/Motion.kt`)

- **Navigation transition** (`DUR_NAV = 220ms`) - top-level destination changes use a short,
  directional slide/fade. The transition is skipped when Android reduced-motion is enabled.

- `EaseSpring` - the standard easing curve for all token-driven animations.
- `DUR_FEEDBACK` (120ms) - draw-only press/release feedback; `DUR_PRESS` (250ms) - horizontal selection slides.
- `DUR_ENTER` (220ms) + `STAGGER_MS` (30ms) - list/grid entry for the first 10 items only, via
  `Modifier.staggeredEntry`. Later items appear immediately; returning to a recycled row does not
  replay its entrance. Maximum first-screen delay plus animation is 490ms (9 × 30 + 220).
- `GLIDE_MS` (2200ms) - the loading skeleton's shimmer sweep (`ui/components/Skeleton.kt`).
- `DUR_RING` (1400ms) - the ring that leaves a Cast/DLNA button while a session is live
  (`ui/components/LiveRing.kt`).
- `BREATHE_MS` (2000ms) - the player overlay's ambient pulse.
- **Reduced motion** - stagger, shimmer and live-ring effects read Android's animator-duration
  scale through `ui/theme/SystemMotion.kt`. At scale `0` content appears immediately, shimmer becomes
  static and connection state keeps a non-animated ring.
- **Rule 2 (press feedback)** - `controlFeedback` scales only drawing, preserving click/focus bounds:
  `PRESS_SCALE_PLAY`/`PRESS_SCALE_ROUND` (0.97), `PRESS_SCALE_ICON` (0.96). App reduced effects and
  Android animator scale zero suppress this motion. Do not transform the interactive target itself.

## Components (`ui/components/DesignSystemControls.kt` unless noted)

- **§5.1 `GradientPlayButton`** - the main circular play/pause control (`AzureGradient` fill, glow
  shadow, `PRESS_SCALE_PLAY`).
- **§5.2 `RoundIconButton`** - secondary round icon button (prev/next), `Surface1`/`Surface2`
  swap on press.
- **§5.3 `StatusPill`** - small rounded status label, colored by `StatusPillVariant`
  (Good/Proxy/Bad -> Route Green/Amber/Red).
- **§5.4 `SegmentedControl`** - equal-width segmented control with an animated sliding highlight.
  Use for a row of **at most 4 short, mutually-exclusive options** that comfortably fit the screen
  width (e.g. list density, buffer size). For more options, or options whose labels are long
  phrases, use a chip row instead (see `SettingsChip` below). At narrow widths/large fonts the
  component measures labels and switches to full-width single-choice options, preserving words and 48dp targets.
- **§5.5 `GlowStatusDot`** - a status dot with a soft glow, same `StatusPillVariant` palette as
  `StatusPill`.
- **§5.6 `TrackProgress`** - thin non-interactive progress track for list rows, plus a bold
  interactive variant for the player.
- **§5.7 `SecondaryButton`** - text button for secondary actions (export/import, "use suggested
  URL", "open" links). `Surface1`/`Surface2` background swap on press (same interaction pattern as
  `RoundIconButton`), theme-dependent border, `RadiusItem` corners, `ButtonLabel` text in
  `LabelPrimary` (or `LabelTertiary` when `enabled = false`). Use this instead of Material's
  `OutlinedButton`.
- **§5.9 `TabBarLabel`** - tab bar label chrome shared by `GlassTabBar` items.
- **§5.10** - lives in `GlassTabBar.kt`; the tonal navigation dock with an icon-only active indicator.
- **§4 rule 3** - lives in `ui/player/PlayerScreen.kt`; the transient toast-style gesture indicator
  (fade in/out overlay) used for seek/volume/brightness/resize-mode feedback during playback. The
  reference pattern for any other "brief transient feedback over content" need.

### Entry, loading and live-state motion

Three small components, each the one implementation of an effect that should look the same wherever
it appears:

- **`ui/components/EntryStagger.kt`** - `rememberEntryStagger(resetKey)` + `Modifier.staggeredEntry`.
  Fades and lifts lazy-list items in as a wave. The state object exists because a lazy list disposes
  items that scroll away: without a record that outlives the item, scrolling back replays the fade.
  Pass the *same key the list uses*, and a `resetKey` that changes only when the content genuinely
  does (a new playlist, a new filter) - not on every recomposition.
- **`ui/components/Skeleton.kt`** - `rememberShimmer()` + `SkeletonBlock`/`SkeletonTextLine`/
  `SkeletonBadge`. One shimmer clock per screen, shared by every block on it; independent clocks
  twinkle instead of sweeping. Use a skeleton, not a spinner, wherever the shape of what is coming is
  known (see `ui/channels/GroupsSkeleton.kt`).
- **`ui/components/LiveRing.kt`** - `Modifier.liveRing(active, color)`. A slow ring leaving a
  circular button while something is genuinely live. Draws and animates nothing when `active` is
  false.
- **`ui/components/OpenTransform.kt`** - `Modifier.openTransform(key)`. Scales and fades a screen in
  as it opens over what the user was looking at, once per `key`. The player's video is a
  `SurfaceView`, which cannot follow that layer, so the player uses `rememberOpening(key)` and
  provides `LocalOpeningInProgress`; `Modifier.coverWhileOpening()` on the video paints it black
  until the layer is gone. Anything else that puts a translucent or scaled layer over the video
  needs the same treatment.
- **`ui/components/ArtworkTone.kt`** - `rememberArtworkTone` + `Modifier.artworkWash`. Borrows only
  the *hue* of a channel logo to wash the surface it sits on (`icons/ArtworkTonePolicy.kt` does the
  pixel maths). Skipped where `UaTheme.palette.wallpaperTexture` is false - Midnight is true black on
  purpose.
- **`ui/components/ChannelIcon.kt`** - a channel's logo on a plate, or its initials on a coloured
  tile while there is none. The plate is light, or dark for a logo drawn in white
  (`icons/LogoPlatePolicy.kt` decides from the logo's pixels before it is shown). Its colours live in
  `ui/theme/ChannelLogoPlateColors.kt` and are the same on every theme: a plate contrasts with the
  logo its provider drew, not with the card around it. Pinned by `ChannelLogoPlateScreenshotTest`.

### Banner pattern (`DownloadStatusBanner`, `IconTierBanner`)

Non-modal, dismissible status strips: a `Surface1`-to-`Surface2` vertical gradient background, 1dp
`Hairline` border, rounded corners, a title row (`TabLabel` style, `LabelPrimary`) with a small
`IconButton`+`Icons.Filled.Close` (`LabelSecondary` tint) to dismiss, and optional detail content
below. `DownloadStatusBanner` is pinned above the content with `statusBarsPadding()` and only
rounds its bottom corners (it sits flush against the top of the screen); `IconTierBanner` is
inline content with all four corners rounded. Reuse this pattern - rather than `Toast` or a new
one-off shape - for any other "explain transient/dismissible state inline" need.

### `SettingsChip`

An internal composable in `ui/settings/SettingsComponents.kt`. It uses radio-selection semantics,
a leading checkmark and a minimum 48dp height. Unselected: `surface2` / `labelSecondary`.
Selected: `azure` / `accentOnFill` for both text and checkmark; never `labelPrimary` on the accent
fill. `PaletteContrastTest` checks these actual pairs with sRGB luminance and alpha compositing.

Language and EPG source choices use `SettingsChoiceRow`: a labelled row opens a scrollable radio
dialog, so long localized choices do not require sideways scrolling. Short presets still use
`SegmentedControl`.

### Navigation and player menus

- Bottom navigation keeps visible labels at large font scales. `navigationBarHeight(fontScale)`
  is shared with mini-player positioning; changing one without the other would create overlap.
  Ordinary labels name the destination (`Home` / `Channels` / `Favorites` / `Settings`).
  At font scale 1.5 and above the dock uses two rows with at least 104dp total height;
  `TabBarItem.largeTextLabel` supplies meaningful localized short words while
  `contentDescription` retains the full destination name. `LargeTextNavigationTest` verifies one-line,
  non-overflowing labels at 320dp / 200% in EN/UK/RU/ES; never hide the labels to make them fit.
  Root content also reserves `miniPlayerContentPadding` outside its scroll viewport while the mini
  player is visible. A search target must be above the overlay, not merely inside screen bounds.
  The flat dock has no outer vertical gap or animated glow. Its height and system inset are
  shared with the attached mini-player positioning; do not add independent bottom offsets.
- Top-level tabs are siblings. Back returns from a non-Home tab directly to Home, then exits.
  Saved histories from older builds normalize to the currently selected destination.
  Nested screens consume Back first; browsing with a collapsed player does not stop playback.
- `ScreenHeader` owns the single contextual title, optional Back and phone remote action.
  Settings owns this header itself; the root supplies only status/update banners and system inset
  there. Do not render a second global Settings title above a subpage title.
- Settings has six task-oriented pages: appearance/language, playlists/guide, playback, parental
  control, data/backup, and help/about. `SettingsSearch` maps localized controls to these pages;
  opening a result brings that control into view and highlights it without changing its value.
- The player uses `PlayerActionsSheet` for secondary actions. Chromecast keeps its native SDK button
  (`PlayerCastButton`); "Other TVs" (`OtherTvButton`) opens `DlnaDeviceSheet`, which has explicit
  connecting, cancellation, failure and retry UI. TV actions remain player-only.
- The on-screen Back and Android Back collapse the player. The mini-player close action ends it.
- Source deletion requires confirmation. Favorites exposes removal and reordering in edit mode,
  not in the ordinary play-focused rows. Cancelling a drag restores the pre-drag order.

### Phone remote and TV browsing

- Phone remote modes use selected radio semantics and an accent-filled active choice, not a disabled
  button. Selecting the current mode is a no-op; changing presentation does not reconnect the client.
  `RemoteModeSelector` stacks the choices on narrow screens or with large fonts. Check EN/UK/RU/ES
  at 320dp / 200% before restoring an equal-width-only layout.
- Direction controls use the shared vector glyph and retain 72dp targets. The center OK action is
  visually primary and has a localized spoken Select label. The touchpad also exposes Select and
  four directional accessibility actions; these must not duplicate ordinary tap/swipe commands.
- Connected status has both a checkmark and text. The touchpad boundary remains visible without
  adding a glow, background timer or a new palette outside `ui/theme`.
- An empty TV favorites view explains the star action. No search matches, no saved favorites and
  no playlist are different states; do not recommend another import when saved favorites are usable.
  Empty search results provide a clear action below the field, reachable with Down. Clearing brings
  focus back to search; a trailing icon alone is not proof of D-pad reachability.
- The language form and Continue action share the same 640dp width cap, including short landscape
  screens. Apply `widthIn(max = ContentMaxWidth)` before `fillMaxWidth()` so the cap takes effect.

## Themes (`ui/theme/UaPalette.kt`, `CinemaPalette.kt`, `MidnightPalette.kt`, `Theme.kt`, `Background.kt`)

The app has four visual styles, selected through a readable choice dialog in Settings.
Daylight provides light phone chrome; the player and Android TV retain a dark palette.
Theme changes preserve the player's composition and native video view.

| Theme | Background | Accent | Character |
| --- | --- | --- | --- |
| `AppTheme.AZURE` | deep blue-black, cached colour field | electric blue to mint | cool, crisp, modern |
| `AppTheme.CINEMA` (default) | ink-blue, layered tonal panels | champagne to gold | media-first, rounded rectangular controls |
| `AppTheme.MIDNIGHT` | true `#000000`, flat | lavender to ice blue | vivid OLED option, maximum contrast |
| `AppTheme.DAYLIGHT` | white-to-grey field, tonal white cards | deep blue | high contrast phone navigation |

`AppTheme.SYSTEM` is a phone appearance preference, not a fifth palette: it resolves to Daylight
or Midnight from the current Android night mode. Persist SYSTEM, not the resolved palette.
TV hides the phone-only Daylight/System choices and resolves restored values to Midnight.
The existing Cinema default and explicit style selections remain unchanged.

They're deliberately spread across the axes rather than being three shades of the same idea: Azure
and Cinema differ in accent family while using static cached colour fields. No raster wallpaper is decoded. Midnight keeps the background truly unlit and textureless
while adding color through controls, not by lifting its black canvas.

**Midnight's vivid accents do not tint the canvas.** Lavender and ice-blue add a clear identity to
active controls and selection, while the true-black background stays untouched for OLED viewing.
Status remains separately encoded by `routeGreen`, `routeAmber` and `routeRed`.

### How it works

- **`UaPalette`** is a `data class` holding every semantic color plus a handful of per-theme
  shape/font toggles (`displayFontFamily`, `vignette`, `wallpaperTexture`, `pillButtons`,
  `secondaryButtonStyle`, `isDark`). `AzureUaPalette`, `CinemaUaPalette`, `MidnightUaPalette` and `DaylightUaPalette` are the
  concrete values - `AzureUaPalette` is built straight from the existing Color.kt constants, so
  Azure's rendering is byte-for-byte what it was before this system existed.
- **`wallpaperTexture`** is a historical field name for ambient decoration. Midnight returns
  a true-black fill; Daylight uses a quiet vertical colour field. No bitmap texture is loaded.
- **`appBackground(plain = true)`** uses an opaque theme background for forms/settings. Other
  destinations use a cached gradient, with a faint radial field only when effects are enabled.
- **`panelSurface`** provides cached tonal fills and graduated borders for cards and the dock.
  Featured cards can draw a restrained broadcast-ring motif and a 6dp shadow outside reduced-effects
  mode. Scrolling item cards have no elevation layer. New surfaces are contrast-tested.
- **Navigation** keeps the full tab selectable and its label outside the tonal icon indicator.
  Large text retains the two-row layout and full accessibility descriptions.
- **`LocalUaPalette`** (a `staticCompositionLocalOf<UaPalette>`) carries the active palette down
  the tree; **`UaTheme.palette`** is the `@Composable` accessor components actually call.
  `staticCompositionLocalOf` is deliberate, not an oversight - a theme switch is meant to force the
  *entire* subtree to recompose immediately, which is the opposite of what `compositionLocalOf`'s
  finer-grained invalidation would give you.
- **`ZorikTheme(theme: AppTheme, content)`** (in `Theme.kt`) is the actual root: it picks the
  palette for `theme`, provides it via `LocalUaPalette`, and builds the Material3 `ColorScheme`
  from it too (so Material internals - ripples, `OutlinedTextField`, etc. - track the theme as
  well, even though new UI code shouldn't be reading `MaterialTheme.colorScheme.*` directly).
- **`AppPreferences.appTheme`** (default `AppTheme.CINEMA`) persists the choice.
  `AppViewModel.selectAppTheme` writes it and updates `AppUiState.appTheme`; `MainActivity` passes
  that straight into `ZorikTheme(theme = uiState.appTheme)`, so picking a theme in Settings
  recomposes the whole app on the spot - no restart.

### Rules for adding a new theme

1. Add the enum case to `AppTheme`.
2. Write a new `UaPalette` value (see `CinemaPalette.kt` for the shape: a handful of `private val`
   base colors, then the full `UaPalette(...)` constructor call). Every field needs a real value -
   there's no "inherit from Azure" shortcut, so a half-finished theme won't compile.
3. Wire it into `ZorikTheme`'s `when (theme)` branch in `Theme.kt`.
4. Add its name string to all 4 locales and a `SegmentedControl` option in Settings' theme picker
   (`SettingsScreen.kt`) if it should be user-selectable yet.
5. **Never introduce a `Color(0x...)` literal or a hardcoded shape/font choice inside a screen or
   component to special-case the new theme.** If an existing screen needs a color the palette
   doesn't have yet, add the field to `UaPalette` (with a value for *every* existing theme) rather
   than branching on `UaTheme.palette == CinemaUaPalette` or similar at the call site - components
   read the palette, they don't know which theme they're in.
6. `scripts/check-no-hardcoded-colors.sh` (run in CI) fails the build on any `Color(0x...)` under
   `ui/` outside `ui/theme/` - that's the enforcement mechanism for rule 5.
   `scripts/check-glow-not-text.sh` is the other half: a `*Glow` field is a ~50%-alpha fill, and a
   new theme's background is exactly what turns "a bit dim" into "fails contrast" (see the doc on
   `UaPalette.azureGlow`).
7. Record goldens for it: a `captureThemed` case in `DesignSystemScreenshotTest`, and - if the theme
   changes anything structural rather than only hues, as `wallpaperTexture` does - a populated one
   in `HomeDashboardScreenshotTest`, where an empty screen would show nothing.
8. Re-record `ThemePickerScreenshotTest`. **Every theme added narrows the theme picker**: its
   `SegmentedControl` gives each segment `weight(1f)`, and a weight decides how much room a segment
   gets - it cannot create a place to wrap. A name that outgrows its share doesn't truncate, it goes
   two lines tall and takes the whole control with it. Check all four locales; the longest name is
   rarely the English one.
9. Compute the contrast ratios rather than eyeballing them. Body text on `void`/`surface1` should
   clear WCAG AA (4.5:1), large display type and icons 3:1. Record the numbers in a comment next to
   the color, as `CinemaPalette.kt` and `MidnightPalette.kt` do - the next person changing a hue by
   "just a little" needs to know what the margin was.

### Small (<12sp) accent text

`UaPalette.accentText` exists because a theme's accent hue can look thin/washed-out as small plain
text (badges, "view all" links) even when it reads fine on icons or larger text - Cinema's gold is
the motivating case, see `UaPalette.kt`'s doc comment on the field. Icon tints and larger accent
text keep using `UaPalette.azure`; only Caption/Micro-scale text runs should use `accentText`.

## §D Depth (`ui/theme/Depth.kt`)

Flat, single-color surfaces read as cheap - a few subtle "raised"/"sunken" treatments break that up
without turning into a full skeuomorphic style.

- **Tokens** - `UaPalette.edgeHighlightNeutral`/`edgeHighlightStrong`/`edgeHighlightAccent` (border
  tones for [raisedSurface]), `shadowSoft` (ambient/spot shadow color), `surfaceLiftAmount` (how
  much lighter/darker the gradient's far edge gets, as a [lighten]/[darken] fraction). Cinema's
  neutral edges are cool blue-grey, matching its ink-blue palette - see
  `CinemaPalette.kt`.
- **`Modifier.raisedSurface(shape, base, edgeColor, shadow)`** - a top-to-bottom gradient from a
  lightened `base` to `base`, plus a thin edge-highlight border. `shadow` defaults to `false`.
- **`Modifier.sunkenSurface(shape, base)`** - the inverse (darkened-to-base gradient), no border, no
  shadow ever - used for recessed input chrome (text fields).
- **`lighten(Color, fraction)`/`darken(Color, fraction)`** - pure color-blend functions (no
  Compose/Android dependency), unit-tested at the 0f/1f/out-of-range boundaries in `DepthTest.kt`.

### Performance rules

- Never allocate a `Brush`/`Paint` directly in a composable body on every recomposition -
  `raisedSurface`/`sunkenSurface` cache theirs via `remember(base, liftAmount)`, rebuilding only
  when the surface's own color actually changes, not on every recomposition.
- **`shadow = true` is forbidden on anything inside a `LazyColumn`/`LazyGrid` item** - a per-row
  shadow re-triggers layer compositing on every scroll frame for every visible row. Use
  `raisedSurface(shadow = false)` (the default) for list rows; the gradient/border alone is cheap.

### The focused-glow rule

Only four places in the app may use an **accent-colored** glow (`spotColor`/`ambientColor` beyond
`UaPalette.shadowSoft`'s neutral tone): the play button (`GradientPlayButton`, `azureGlow`), the
current-programme progress indicator, the live indicator, and the selected bottom-navigation pill.
Nowhere else - a glow on every raised surface reads as visual noise instead of drawing the eye to
what's actually live/actionable.
`raisedSurface` itself never glows for this reason; a glowing control layers its own
`.shadow(spotColor = ...)` separately, the same way `GradientPlayButton` already does.

### Display type

`UaPalette.displayFontFamily` is consumed through `Type.kt`'s `DisplayTitle`/`DisplayName` styles,
not read directly at call sites - see the "Typography" section above for the base styles they
wrap. Cinema deliberately uses Android's offline `FontFamily.SansSerif`, matching the rest of the
app so long titles keep predictable metrics across OEMs and locales. A future iteration can still
swap in an actually-bundled OFL font file by changing just `CinemaPalette.kt`'s
`displayFontFamily` value.

## Player interaction contract (2026-09-06)

- Play/Pause follows Media3 `playWhenReady`, not `isPlaying`: buffering still offers Pause.
  Local controls are disabled while a remote receiver owns playback. Previous/Next expose disabled
  semantics at unavailable boundaries, including a one-channel session. Live wrap-around changes
  update both availability and preview without restarting the stream.
- Fullscreen preserves the 66 dp primary control and existing secondary touch targets. The ellipsis
  opens More; brightness/volume step buttons live in a scrollable sheet accessible from both layouts,
  instead of permanently covering a second row of video. Gestures remain an optional shortcut.
- Controls hide only after an idle interval of at least 3 seconds, extended by accessibility timeout
  preferences. Pointer activity restarts it; an open sheet, held pointer, keyboard focus or touch
  exploration holds controls visible. Closing a sheet gives a fresh interval.
- The full channel picker remains the route to untruncated names. Search is debounced and cancellable
  on the playlist CPU worker, with indices scoped to the current playback session.
- Midnight never starts artwork-tone resolution or bitmap sampling for its disabled color wash.

## §E Equal-share rows

A `Row` of labeled icon buttons whose item count can vary at runtime (a conditional item like
`PlayerScreen`'s "previous channel" quick-setting, only shown once `PlayerUiState.hasPreviousChannel`
is true) must give every item `Modifier.weight(1f)`. Without it, `Arrangement.SpaceEvenly` only
affects *positioning*, not the width each child is measured with - each `Column` sizes to its label's
intrinsic width, and once the row runs out of room the last items get squeezed into whatever space is
left, wrapping their `Text` character-by-character instead of onto a clean second line. Pair
`weight(1f)` with `textAlign = TextAlign.Center` and `maxLines = 2` on the label so a two-word label
wraps cleanly rather than clipping or overflowing. This was found on `PlayerScreen`'s
`QuickSettingsRow` going from 5 to 6 items; the same risk applies to any other variable-count icon
row built the same way.

**Equal shares are necessary but not sufficient - the real constraint is the longest single word.**
An earlier version of this section cited `"Співвідношення"` as an example of a label that wraps
cleanly under these rules. It does not, and the app shipped it: at 14 characters it is one word with
no break point, so a sixth of the row width leaves Compose nothing to do but break it mid-word, and
the Ukrainian player read `Співвідно / шення`. Weights control how much room each item *gets*; they
cannot create a place to wrap. So when adding an item to a row like this, check every locale for the
longest **word**, not the longest string - and where a term is unavoidably long, translate it as two
short words instead of one long one (`"Формат кадру"`, not `"Співвідношення"`). Roughly: keep the
longest word under about 9 characters for a six-item row at 411dp.

## Future Lite banner placements (2026-10-03)

Advertising is disabled until a provider and permission flow are deliberately installed.
The only allowed phone slots are the bottom of populated Home content and a non-overlay
footer below Channels. No player, mini-player, remote-control, TV or first-run placements.
Premium prevents renderer mounting, rather than hiding a view that already requested ads.

`BannerAdSlot` has zero layout footprint for disabled, blocked, Premium, paused or no-fill
states. Only a ready renderer uses `BannerAdFrame`: localized advertising label, existing
semantic typography/colors, centered content capped at 640dp. Do not substitute shimmer,
placeholder cards or a permanent blank footer for an unavailable ad. Follow the adapter
lifecycle/privacy contract in `docs/archive/LITE_ADVERTISING_FOUNDATION_2026-10-03.md`.

### Reduced visual effects

The setting in General removes decorative motion, background blooms and shadows. Static tonal cards
and the quiet background gradient remain so low-end devices retain the same visual hierarchy.
It defaults on for low-end tiers until an explicit user choice is stored. Android's Remove animations
setting still takes precedence. `AppAppearanceTheme` observes only the effective Boolean, not cache
or icon counters. `UaPlayerTheme` keeps video controls dark without remounting their content.
System bar icon contrast follows the visible root/player; API 24/25 retain a black navigation background.

### Visual refresh — 2026-11-10

Use the shared rounded Material shapes for fields and dialogs. Titles, body copy and captions
have separate weights and line heights. Home exposes library counters without expanding diagnostics;
favorites use a leading media shelf. Recovery states use compact cards with reachable actions in short
windows. Guided-tour actions stay outside the scrolling description, including at 200% font scale.
See `docs/archive/VISUAL_REFRESH_2026-11-10.md` for verification and preview references.
