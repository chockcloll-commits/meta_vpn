# Fix log — Bug 4: custom colour picker («رنگ دلخواه») inverted + ugly

Branch: `fix/color-picker` (worktree `/home/hatch/workspace/meta-vpn-app-wt-color`,
detached HEAD at 8b07047). Coordinator consolidates into REMAINING.md / bugs.md at merge.

## Symptom (user's words, 2026-12-09 ~22:46 Tehran)

«مداد رنگی میرم کلا معکوس میره درستش کن خوشگل و قشنگش کن» — opening the
custom colour picker, dragging moves the thumb/value the opposite way.

## Root cause (verified, not assumed)

The app is RTL (`MetaTheme` forces `LocalLayoutDirection = Rtl`), but a colour
picker is a PHYSICAL widget. Three things must agree, and one didn't:

| piece | coordinate system | direction |
|---|---|---|
| SV/hue gradients (`Brush.horizontalGradient`) | physical — white/red at the LEFT edge | LTR |
| drag math (`change.position.x / width`, `offset.x / width`) | physical — x = 0 at the LEFT edge | LTR |
| thumb placement (`Modifier.offset` + Box `TopStart` alignment) | layout-direction aware — in RTL a positive x moves the thumb LEFT, base position is the RIGHT edge | **RTL — mirrored** |

So the thumb was drawn at physical x = (1 − fraction) · width: dragging right
moved the thumb LEFT, and on open the thumb sat on the mirrored colour. The
vertical axis was never affected (layout direction has no vertical component).

Evidence:
- Baseline screenshot (pre-fix, `colorpicker-light.png`, initial `#3B82F6`,
  h≈217, s≈0.76, v≈0.96): SV thumb at ~26% across (1−0.76) on the pale part of
  the square instead of 76% on the vivid blue; hue thumb at ~40% (1−0.60) over
  green/cyan instead of 60% over blue.
- Web picker (`www/app.js`, `paletteDrag`) uses physical math throughout —
  `(clientX − rect.left) / width` and thumb via CSS `left` — so the web
  version was never inverted; only the Compose port diverged.
- Post-fix PNGs (light/dark, 360 + 393px) show the thumbs on the picked
  colour; the new `ColorPickerRtlTest` pins thumb bounds to the value
  fractions in RTL (would fail on the old code).

Secondary bugs found while fixing (same RTL family, fixed in the same round):
- The hue-strip thumb (24dp) was a child of the 16dp clipped strip box, so it
  was clipped top and bottom into a pill.
- The hex label (`#F97316`) rendered as `F97316#` in RTL bidi for
  letter-leading hexes (SPEC §2.5.1 marks it `dir="ltr"`); digit-leading hexes
  rendered fine by luck.
- Taps did nothing: the old `detectDragGestures` only fires after touch slop,
  so tap-to-place (which the web picker has) was silently ignored.

## Fix

`android/app/src/main/java/com/meta/vpn/ui/color/ColorPickerScreen.kt`
(only file in main source changed, plus a Routes.kt comment):

1. **Inversion — force LTR inside the two drag surfaces** (`CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr)`
   around the SV square and the hue strip). Thumb, gradient and drag math now
   all use the same physical coordinates, exactly like the web picker. The
   rest of the sheet (header, labels, buttons) stays RTL.
2. **SPEC bottom sheet (§2.5.1)** — the nav-graph entry is now a `dialog`
   destination (`navigation-compose` `dialog()`) hosting a Material3
   `ModalBottomSheet` (rounded top 28dp, default drag handle,
   `skipPartiallyExpanded`, max height 92% of viewport, pinned footer).
   A `composable` destination would have replaced Settings with a blank
   surface; the dialog keeps Settings visible behind the dim. The outer
   navigation dialog's own dim is killed (`DialogWindowProvider.window.setDimAmount(0f)`)
   so only the sheet's scrim dims. Draft-until-confirm is unchanged:
   «لغو» / dim / × / swipe-down discard, «تأیید» applies + toast
   `رنگ دلخواه تنظیم شد`. No change to `AppViewModel`, `Theme.kt`,
   `deriveCustomAccent` or the confirm path — full-strength re-theme on
   confirm is untouched (no mint-leftover regression).
3. **Beauty** — sheet header (title + subtitle + × close, replacing the
   full-page `SubHeader`); live «پیش‌نمایش تم» strip under the preview
   showing the derived theme tokens (`metaColorScheme(CUSTOM, draft, dark)`:
   اصلی / کانتینر / پس‌زمینه with `Aa` in the on-colour); thumbs now
   draft-filled + 2.5dp white ring + shadow so they stay visible on white,
   clamped inside the surface (`thumbCenterPx`) so they are never half-cut
   by the clip; hairline borders on the square/strip; hue strip rebuilt as a
   24dp touch row with the 16dp rainbow pill centred (thumb no longer
   clipped); taps jump the thumb (manual `awaitEachGesture` loop: down
   applies immediately, moves track live).
4. Hex label forced LTR (bidi fix above).

`android/app/src/main/java/com/meta/vpn/ui/navigation/Routes.kt`: comment
only — colorPicker is a bottom-sheet dialog, not a full-screen destination.

## Tests

New `android/app/src/test/java/com/meta/vpn/ui/color/ColorPickerRtlTest.kt`
(6 tests, Robolectric native graphics, density 1.0):
- `svThumbSitsOnThePickedColourInRtl` — `#ff0000` opens with the SV thumb at
  the right/top edge and the hue thumb at the left edge.
- `thumbsTrackMidValuesInRtl` — `#3b82f6` thumbs at ~76% / ~60% (the exact
  bug-report colour), explicitly NOT at the mirror positions.
- `tapOnSvSquareFollowsTheFingerInRtl` — tap at 25% → hex `#806060` AND
  thumb at 25% (old code got the hex right, thumb wrong).
- `tapOnHueStripFollowsTheFingerInRtl` — tap at 50% → `#00FFFF`, thumb at 50%.
- `cancelAndConfirmPathsStillWork` — «تأیید» returns the draft hex, × cancels.
- `sheetDialogDismissesOnCancel` — the `dialog` + `ModalBottomSheet` stack
  opens and «لغو» pops it in a bare NavHost (no crash, no double pop).

Screenshot tests (`AllScreensScreenshotTest`, existing two updated with an
explicit `dark` flag + 4 new): `colorpicker-light/dark` (411px),
`colorpicker-light/dark-360`, `colorpicker-light/dark-393` — distinct hues per
shot (blue `#3b82f6`, mint `#2dbe8c`, orange `#f97316`, violet `#8b5cf6`).

## Verification (local; CI does NOT run on fix/* branches)

Command (worktree `android/`; the wrapper could not download Gradle through
the egress proxy, so the cached distribution binary was invoked directly —
same Gradle 8.11.1; `node_modules` symlinked and
`capacitor-cordova-android-plugins/` copied from the main checkout, both
untracked/ignored, main checkout untouched; `ANDROID_HOME=/home/hatch/android-sdk`):

```
JAVA_TOOL_OPTIONS="-Djava.net.preferIPv4Stack=true -Duser.home=/home/hatch" \
GRADLE_USER_HOME=/home/hatch/.gradle JAVA_HOME=/home/hatch/jdk-17.0.16+8 \
ANDROID_HOME=/home/hatch/android-sdk <cached gradle-8.11.1>/bin/gradle \
:app:testDebugUnitTest --offline
```

- Filtered run (`ColorPickerRtlTest` + `AllScreensScreenshotTest.colorpicker_*`):
  BUILD SUCCESSFUL — 6/6 RTL + 6/6 screenshots, 0 failures.
- Full suite (`:app:testDebugUnitTest`): first attempt died with "Gradle build
  daemon disappeared unexpectedly" (no test failure — daemon gone mid-run);
  retried with `--no-daemon` (22m16s): **214/215 passed**. The one failure was
  `LoginHomeScreenshotTest.login_dark` — `AppNotIdleException` (Compose did
  not go idle in 60s) inside the Home screen's `setContent`, a screen this
  change does not touch; re-run alone it passes 6/6 — contention flakiness
  under parallel load from sibling worktrees, not a regression.
  AllScreensScreenshotTest 50/50, ColorPickerRtlTest 6/6, everything else
  green.

PNGs eyeballed (in
`~/workspace/goals/meta-vpn-android-app/hidden_files/compose-ui/screenshots/`):
`colorpicker-light-360`, `colorpicker-dark-360`, `colorpicker-light-393`,
`colorpicker-dark-393` (+ updated `colorpicker-light/dark`). All thumbs sit on
the picked colour in both themes and both widths; hue thumb is a full circle;
preview + derived-theme strip read correctly; × header and footer clean.
The light-393 shot is what caught the hex bidi bug (`F97316#`); after the LTR
fix the hex reads `#F97316`.

## Still unverified / needs a decision

- **Real device:** the sheet is rendered by `ModalBottomSheet` inside a
  navigation `dialog` destination (nested dialogs). It works under Robolectric
  (dismiss test green), but the real-phone behaviour (sheet animation,
  drag-to-dismiss, dim, back press, tour interplay when the palette opens
  mid-tour) is unverified until the next build lands on Arshia's phone.
  Tour hiding on palette-open is preserved by the existing route-change logic
  (`TourOverlayHost` hides on user navigation; the dialog destination still
  changes `currentRoute` to `colorPicker`).
- **Screenshot gate caveat:** the PNGs render `ColorPickerScreen` directly,
  not the `ModalBottomSheet` chrome (handle, rounded top, dim) — the sheet
  lives in its own dialog window, which the decor-view capture cannot see.
  The chrome is stock Material3; only the content is custom.
- No open question for Arshia: he already called the presentation
  («خوشگل و قشنگش کن») and SPEC §2.5.1 specifies the bottom sheet.
