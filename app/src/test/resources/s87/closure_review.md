# S8-7 tether free preview closure — review record

`S87PreviewClosureTest` compares its report with the files in this directory. Each file is the analyzer's output, copied byte
for byte from `build/s87_closure_report/<buildType>/`. None of them was written by hand.

The roots are the classes of these sources:

- `ui/free/FreeSourceAlertPreviewQuotes.kt`
- `ui/free/FreeSourceAlertPreviewSession.kt`
- `ui/free/FreeSourceAlertPreviewSection.kt`
- `ui/free/FreeSourceAlertPreviewSheet.kt`
- `ui/alert/SourceAlertDraftRules.kt`
- `ui/alert/SourceAlertFields.kt` (from Revision 4)
- `ui/components/SubscribeCTA.kt`

## Files and variants

| file | variants | sha256 |
|---|---|---|
| closure_app_classes.txt | debug, ciMinified, benchmark, s5Benchmark (identical) | 43eb6fb1c761427bfb2f5e4484b6dcdac2caa93894d7da4f385efe94510079b5 |
| closure_callbacks.txt | all four (identical) | 349001cfcea3f1e43ead1b5447ad761c072fbef41cb845e7860d5c262f09c4a7 |
| closure_sources.txt | all four (identical) | b044673887fb29851a6652fab9b982d99715fcc4bc79b8d5190b1b2059a9ed7d |
| closure_versions.txt | all four (identical) | 7491fa63d0dab9261842f9b8f7d51e95f5191e381f25a717707614134a3a4faa |
| closure_uses.txt | debug | 94408677d6917f3ea28f2ecdac06083c9ca7d9c01db10733a97a587e7454d269 |
| closure_uses.release.txt | ciMinified, benchmark, s5Benchmark (identical) | d0cb76b973f5c82c7efc81848fa2850bdc304b796697b40adc24db8f71e5659c |

The two uses lists differ in three members only. All three differences are library versions, not new capabilities:

- `ClickableKt.clickable-…$default` has a different mangled name and descriptor.
- `SelectableKt.selectable-…$default` (from Revision 2) differs the same way.
- `ComposablesKt.getCurrentCompositeKeyHash` (the `Int` variant) is in the release list only. Until Revision 7 the debug
  list had the `Code` variant in its place; from Revision 8 the release list has the `Code` variant too, called by the
  `Layout` that the new sheet title bar inlines.

The reason is the one recorded for the bank preview closure (`s7e5d/closure_review.md` 개정 4): debug compiles against foundation
1.9.2, and the release variants against 1.7.2.

## Review of what is reached

- **Unresolved, and static writes outside a class initialiser:** zero in the debug and ciMinified reports
  (`unresolved_and_writes.txt` contains one LF byte in each). The table gives the shared expected digests for benchmark and
  s5Benchmark; CI checks those variants.
- **App classes reached (93).** All of them are these:
  - the tether preview's own classes: session, state, signal, host lambdas, `requestHide`, the sheet and its
    `ComposableSingletons`, the section, the quotes and the tags;
  - the shared `SourceAlertDraftRules` and the value type `SourceAlertEditorInput`;
  - `PreviewHostContext` and `PreviewSignalOrigin`, the bank file's read-only seam values;
  - `SourceAlertRowPolicy` and its companion;
  - pure domain models: `AlertCondition`, `Exchange`, `FreeRate.Grouped`, `SourceRate`, `RateSanity`, `RepeatInterval`, `FreeTab`,
    `SupportedCurrency`, `Bank` and `ExchangeRate`;
  - `RepeatIntervalChange`;
  - `AlertConditionExtensionsKt`;
  - the CTA and its tags;
  - from Revision 2, the threshold stepper: `ThresholdStepKt` with the four lambda and coroutine classes of its press gesture,
    and the pure `ThresholdStepPolicy` (with its companion) and `ThresholdStepEngine` (with `Step`);
  - from Revision 2, `SourceIconKt`, the exchange logo;
  - from Revision 4, the sheet fields shared with the premium sheet: `SourceAlertFieldsKt` with its four lambda classes, and
    its value types `SourceAlertCell`, `SourceAlertHelperLine` and `SourceAlertRepeatItem`;
  - from Revision 6, `OneLineHeightKt`, the layout that sets a one-line text to a named line height, and `FreePreviewText`,
    the free teasers' three text styles;
  - from Revision 8, the sheet title bar: `PreviewSheetTitleBarKt` with its measure policy, and the close button's text in
    `ComposableSingletons$PreviewSheetTitleBarKt` and its lambda (the sheet's own `…lambda-2$1` for that text left);
  - from Revision 9, the repeat card and note row every alert sheet shares: `AlertSheetSharedPartsKt` with the repeat menu's
    two lambda classes, which left `SourceAlertFieldsKt` (it keeps the other two); the value type `SourceAlertRepeatItem`
    keeps its name and is now declared in that file;
  - from Revision 10, the threshold row: its measure policy `ThresholdStepKt$ThresholdConditionRow$1$1`, and the two
    composable lambdas the fields hand it (`SourceAlertFieldsKt$SourceAlertThresholdSection$1$1` and `…$1$2`, the
    field and the condition button);
  - the theme colours.

  A few classes arrive because the analyzer follows a whole class at a time:
  - `SourceAlertRowPolicy.adopt` pulls in `SourceAlertSetting`, its serializer and `InstantSerializer`;
  - `FreeTab` pulls in `SupportedCurrency` and `Bank`;
  - `FreeRate.Grouped` pulls in `ExchangeRate`.

  They are pure models and serializers. None of them is an owner, repository, store, permission, push, topic or network class.
- **Not reached:** `SourceAlertEditor` (the premium object, with its submit and result types), `SourceAlertEditorSheet`,
  `SourceAlertSection*`, `SourceAlertSettingsOwner`, `SourceHistory*` and `LastSelectedSourceMemory`. `C02` keeps all of them out
  whether or not they appear in these lists.
- **Sources (30).** From Revision 2 the list also names `ui/alert/ThresholdStep.kt` and `ui/components/SourceIcon.kt`, and
  from Revision 4 `ui/alert/SourceAlertFields.kt`, and from Revision 6 `ui/components/OneLineHeight.kt` and
  `ui/free/FreePreviewText.kt`, and from Revision 8 `ui/free/PreviewSheetTitleBar.kt`, and from Revision 9
  `ui/alert/AlertSheetSharedParts.kt`. The
  list names `ui/alert/SourceAlertEditor.kt` because the value type `SourceAlertEditorInput` is declared in that file. Its other
  classes are not reached. The list names `ui/free/FreeAlertPreviewSession.kt` because `PreviewHostContext`
  and `PreviewSignalOrigin` are declared there.
- **Library members.** They are Compose UI, Material 3 sheet, kotlinx serialization (from the reached serializers), kotlinx
  datetime, collections, `BigDecimal`, `NumberFormat` and `R$drawable`. From Revision 2 they also include the stepper's pointer
  input, semantics, `Add`/`Remove` icons and coroutine `delay`/`isActive`, and the logo's `Image`, `painterResource` and saturation
  `ColorMatrix` with ten exchange drawables. From Revision 4 they also include the fields' repeat menu (`DropdownMenu`,
  `DropdownMenuItem` and the `selected` semantics), the `Repeat`, `UnfoldMore`, `Numbers` and `CurrencyBitcoin` icons, the
  picker's `BoxWithConstraints`, `VerticalDivider` and logo scale animation, the picker's whole-pixel cell widths
  (`getConstraints`, `Constraints.getMaxWidth`, `LocalDensity` read through `Composer.consume`, `roundToPx`, `toDp` and
  `coerceAtLeast`), and the `Cyan`, `Yellow` and `Gray` colours.
  From Revision 6 they also include the one-line height's layout modifier (`layout` with its measure lambda,
  `Measurable.measure`, the `Placeable`'s width, height, first baseline and `place`, `Constraints.copy`, `constrainHeight`
  and `roundToPx`) and the teaser text's `LocalTextStyle`, `TextStyle.merge` and `getLineHeight`.
  From Revision 8 they also include the title bar's `Layout` (`MeasurePolicy`, the `Constraints` minimum and maximum
  height, `Constraints(…)` and `placeRelative`), `TextOverflow.Ellipsis`, `Math.max(int, int)` and int `coerceIn`.
  From Revision 10 they also include the threshold row's `Layout(contents)` (`MultiContentMeasurePolicy`,
  `createMeasurePolicy`, `combineAsVirtualLayouts`, `hasBoundedWidth`, `Alignment.Vertical.align`,
  `MeasureScope.roundToPx`), the sample width's `rememberTextMeasurer`, `TextMeasurer.measure`,
  `TextLayoutResult.getSize` and `TextStyle.copy`, and `listOf` and `single`.
  From Revision 12 they also include the 달러선물 mark of the shared logo source, which the preview does not draw:
  `matchParentSize`, `Modifier.then`, `ColorPainter`, `defaultMinSize`, `alpha`, `Role.Image` and the drawable `ic_source_krx`.
  There is no saving, notification manager, system service,
  `Context`, SharedPreferences, reflection, Firebase or Hilt member. `C02` checks this with `FORBIDDEN_USE`.
- **Callbacks (24).** Rows 1–8 of `closure_callbacks.txt` belong to the threshold stepper's SourceFile (`ThresholdStep.kt`),
  rows 9–19 to the session/host SourceFile, rows 20–24 to the sheet's. Mapped by owner, descriptor and the source
  (`FreeSourceAlertPreviewSession.kt:205–311` for the session/host):
  - rows 1–2: a hold reading `current` and writing `onStep`;
  - row 3: a short press ending inside the gesture;
  - row 4 (from Revision 10): the threshold row drawing the field and the condition button it is handed, through the
    function `combineAsVirtualLayouts` makes of them for `Layout(contents)`;
  - row 5: the accessibility `onClick` taking the same step;
  - rows 6–7: one step reading `current` and writing `onStep`;
  - row 8: the stepper box's `content`, the threshold field;
  - row 9: the default `hide` seam invoking its `realHide`;
  - rows 10–12: the delivery effect invoking `onSubscribe`, `onEvent` and `beforeDeliver`;
  - rows 13–14: the host's and the modal's disposal reports (`onContext(null)`, `removed`);
  - row 15: `requestHide` invoking `hide`;
  - row 16: the context report;
  - row 17: `content(opener)`;
  - row 18: `finish` passing the signal on;
  - row 19: the `shown` report;
  - rows 20–24: the sheet's condition, repeat choice (which also closes the menu), source, stepper step and threshold text
    inputs, each through `onInput`.

  From Revision 4 `SourceAlertFields.kt` hands these lambdas to Compose components without invoking any of them, so it has no
  callback site; `C02` would reject one there. From Revision 9 the repeat card and its menu items are drawn by
  `AlertSheetSharedParts.kt`, which likewise only hands `onExpand`, `onDismiss` and each item's `onSelect` to Compose.

  The screen supplies its own `onSubscribe` and uses the default seams (the `FreeSourceAlertPreviewHost(…)` call in
  `FreeSnapshotScreen.kt`). No other class invokes a function value. `C02` also rejects any callback site outside these three
  files or with another function arity, and in `ThresholdStep.kt` any site other than the eight of `STEPPER_CALLBACK_SITES` or one
  found more than once. The reachable
  `RepeatIntervalChange.Keep` is the edit rejection's reference (`FreeSourceAlertPreviewSession.kt:125`); it is not a choice.

## Regeneration

These files depend on the hashes of the reached production sources, which are listed in `closure_sources.txt`. If any of those
bytes change, the files must be regenerated from the test's report and reviewed again. A failing first run is not approved by
copying it automatically.

## Revision 1 (2026-12-09 KST)

- Reason: the S10-16 S6 scope decision `R4c/S10/s10_9/release_review/decision_s1016_s6_scope.r1.md`
  (83eaeb00233638ad9b811c4320fab0ae4960c27caffa22719e4dc2f44e87509d). On a phone at large font the sheet's close button and title
  overlapped, so the header of `ui/free/FreeSourceAlertPreviewSheet.kt` became a `Row` instead of a `Box`: close first, the title
  with `weight(1f)`, and no `Modifier.align(...)` on either. Final sheet source SHA-256
  819580efbd4e220730cd988cc8c7031e3a2815b58f1eee25bdbc632072950420.
- The debug report (`build/s87_closure_report/debug/`) was reviewed before sealing. App classes, callbacks and versions are byte for
  byte the sealed ones. The report has no unresolved references or static writes outside a class's own initialiser.
  In `closure_sources.txt` only the sheet's line changed.
  Three library members left the uses list and none joined: `BoxScope.align`, `Alignment$Companion.getCenterStart` and
  `Alignment$Companion.getTopStart` (the header `Box` was the only place in these classes that referenced it). `Row`,
  `RowScope.weight` and `Alignment$Companion.getCenterVertically` were already in the list.
- The release uses list is the sealed one without the same three lines. The ciMinified unit tests check that it matches. The table
  above now names the new hashes for `closure_sources.txt`, `closure_uses.txt` and `closure_uses.release.txt`.

## Revision 2 (2026-12-11 KST)

- Reason: the S10-22 S6 scope decision `R4c/S10/s10_9/release_review/decision_s1022_s6_scope.r2.md`
  (1d4d28c84764a8965b98625197d91651d83c620cebfb66323486bff631f41e60). UI polish unit 1 gave the tether threshold input iOS's −/＋
  stepper (P-37) and the exchange picker its logos. `ui/free/FreeSourceAlertPreviewSheet.kt` wraps its threshold field in
  `ThresholdStepperBox` (`ThresholdStepPolicy.INTEGER`) from the new `ui/alert/ThresholdStep.kt`, each step going to `onInput`,
  and its picker cells became `selectable` with the logo label `SourceCardLabel`. `ui/alert/SourceAlertDraftRules.kt` now holds
  `normalize`, moved from `ui/alert/SourceAlertEditor.kt` with `allowZero` for the step's start value; the editor delegates to it
  and adds `stepValue`. `domain/model/Exchange.kt` carries the logo drawables, drawn by the new `ui/components/SourceIcon.kt`.
  Final source SHA-256: sheet
  81b6490b07102c1020a7c3e6f33ddf73f60d4b37548081e1972525fe5c029189, stepper
  273d112611445c0551e3668630eb0e5a612750b47fc9bbb4853bd560889fec5f, logo
  d78e088388acdd96149d45a81907b9fedc0f8824042e838c0c762c4702075470.
- The debug and ciMinified reports (`R4c/polish_r1/seal_r1/`, deltas in `debug_delta.txt` and `release_delta.txt` there) were
  reviewed before sealing. There are no unresolved references or static writes outside a class's own initialiser, and `C02`
  passes in both variants. Versions are unchanged.
  - App classes 66→77: the stepper's nine classes, `SourceIconKt`, and the sheet lambda holding the stepper's field; none left.
  - Uses 302→385 (+84, −1): the stepper's and the logo's members described above, ten exchange drawables, and `selectable`
    (the picker cells, which were `clickable`). The one that left is `TextAlign$Companion.getEnd`, the field's end alignment
    before the stepper box. There is still no saving, notification manager, system service, `Context`, SharedPreferences,
    reflection, Firebase or Hilt member.
  - Callbacks 15→23: the stepper's seven, and the sheet's inputs renumbered with one more (the stepper step).
  - Sources: the sheet, `SourceAlertDraftRules`, `SourceAlertEditor` and `Exchange` lines changed; the stepper and logo were added.
- The release uses list differs from debug in the members listed above. Its change from the sealed release list is the debug
  change, except that the new `selectable` comes in its release form. The ciMinified unit tests matched it; benchmark and
  s5Benchmark are checked in CI (their lists have so far been identical). The table above names the new hashes.

## Revision 3 (2026-12-12 KST)

- Reason: the S10-25 S6 scope decision `R4c/S10/s10_9/release_review/decision_s1025_s6_scope.r1.md`. UI polish r2 (U6) moved
  the kimchi and comparison −/＋ onto iOS's `.fx` and `.integer` schedules and added two pure pieces to the stepper file
  `ui/alert/ThresholdStep.kt`: the policy `ThresholdStepPolicy.FX` (the 0.1 grid, no snap) and `ThresholdStepEngine.landed`,
  which carries a hold on after a value stored off the grid is set onto it. The stepper composables and the BANK and INTEGER
  values did not change. Final stepper SHA-256 a240371dffe67a506eeeeb097df7c1f1b5ebc28b3090cc779bb0eacd55cb2c4f.
- The debug and ciMinified reports (`R4c/polish_r2/seal_r2a/`) were reviewed before sealing. There are no unresolved
  references or static writes outside a class's own initialiser, and `C02` passes in both variants.
  - Of the files, only the stepper line of `closure_sources.txt` changed. App classes (77), uses (both lists), callbacks (23,
    so `STEPPER_CALLBACK_SITES` is unchanged) and versions are byte-identical. The new members come in at class granularity;
    the tether preview steps with INTEGER alone, so FX and `landed` do not run on this path, and the members `landed` uses
    were already listed.
- The table above names the new hash for `closure_sources.txt`. The ciMinified unit tests matched it; benchmark and
  s5Benchmark are checked in CI.

## Revision 4 (2026-12-12 KST)

- Reason: the S10-26 S6 scope decision `R4c/S10/s10_9/release_review/decision_s1026_s6_scope.r1.md`. UI polish r2 (U3–U5)
  gave the tether alert sheets iOS's layout. The premium sheet and this free preview now draw their bodies from the new
  `ui/alert/SourceAlertFields.kt`: the header, a one-row logo picker, the threshold section with the stepper, a repeat card
  whose intervals open in a menu, and the info banner. `ui/alert/SourceAlertDraftRules.kt` gained `addRepeatBanner` for the
  banner's repeat line, `domain/model/Exchange.kt` gained `selectionColorHex` for the picker's selection tint, and the logo
  label `SourceCardLabel` was deleted from `ui/components/SourceIcon.kt`. `SourceAlertFields.kt` is a root because the free
  sheet's composition now runs through it. Final source SHA-256: fields
  21123c98a3831ebab093cf71b550377de5d828f2c230d8a1ad652549197c3154, sheet
  d9665475fbcd509bb0ff9e538604858420744fe060452079ac8b59830b7cb5a2, draft rules
  fa5baa1e6c74ff7ccfc20b598d873b98504d23e1a66da06108b2046fd0f88fe6, exchange
  edb9e67ec44b32c9c0e7b28b24d4a6619befb5aa9c5f235c5c72ec140b85444b, logo
  31ab20a88244cb389fdf4282ac2167ab18ac10621e0abe6ac8919f514e7d60b8, editor
  5a607829e5e16bc423b42f90feb2ac93f7630d4f775f7d64a1bb58a5063faf09.
- The debug and ciMinified reports (`R4c/polish_r2/seal_r2b2/`) were reviewed before sealing. A later comment-only change to
  the fields and exchange files (the iOS names in one KDoc line each) changed only those two sources lines
  (`R4c/polish_r2/seal_r2b3/`; every other S87 report file is byte-identical). There are no unresolved
  references or static writes outside a class's own initialiser, and `C02` passes in both variants. Versions are unchanged.
  - App classes 77→84: the fields' file class, its four lambda classes and its three value types joined. The sheet lambda
    that held the stepper's field left; the field is now in the fields' threshold section.
  - Uses 385→411 (+31, −5): the members described above, and `Collection.isEmpty`, `listOfNotNull`, `throwIndexOverflow`,
    `Arrangement.getSpaceBetween`, `Alignment$Companion.getTopStart`, `fillMaxSize`, `CircleShape`, `Boolean.booleanValue`
    and `Number.floatValue`. `TextOverflow.Companion`, `TextOverflow$Companion.getEllipsis` and `RowScope.weight` with its
    `fill` argument left with `SourceCardLabel`; `chunked` and `Color$Companion.getTransparent` left with the old
    three-column grid. There is still no saving, notification manager, system service, `Context`, SharedPreferences,
    reflection, Firebase or Hilt member.
  - Callbacks 23→23: rows 1–18 are byte-identical. The sheet's five were renamed and reordered (rows 19–23 above).
  - Sources 25→26: `SourceAlertFields.kt` was added, and the sheet, `SourceAlertDraftRules`, `SourceAlertEditor`, `Exchange`
    and `SourceIcon` lines changed.
- The release uses list's change from the sealed release list is the debug change line for line. The two lists still differ
  in the three members named above. The table above names the new hashes for every file except `closure_versions.txt`.

## Revision 5 (2026-12-13 KST)

- Reason: the S10-28 S6 scope decision `R4c/S10/s10_9/release_review/decision_s1028_s6_scope.r1.md`. The exchange 코빗
  changed its name to 디지털엑스. `domain/model/Exchange.kt` gives `KORBIT` the name `디지털엑스` and a new field
  `graphToggleName` (`엑스` for it, the display name for the others), which only the graph's series switch reads, and its KDoc
  says the two logo files are the exchange's new PNGs. The code `korbit` and the resource names stay. Final source SHA-256
  f2abae853266c8b13d07ef308fbc1142d1212dcdfd7fb8559572e72262787ee8.
- The debug and ciMinified reports (`R4c/digitalx/seal_dx2/`) were reviewed before sealing. There are no unresolved
  references or static writes outside a class's own initialiser, and `C02` passes in both variants.
  - Of the files, only the exchange line of `closure_sources.txt` changed. App classes (84), uses (both lists), callbacks (23)
    and versions are byte-identical. The new field is read only by the graph's switch, which is not in this closure. The
    preview reaches the new name as data, and reaches the new logos as the same drawable fields.
- The table above names the new hash for `closure_sources.txt`. The ciMinified unit tests matched it; benchmark and
  s5Benchmark are checked in CI.

## Revision 6 (2026-12-13 KST)

- Reason: the S10-29 S6 scope decision `R4c/S10/s10_9/release_review/decision_s1029_s6_scope.r1.md`. UI polish r4 set the
  free teasers' badge, notice and add button to iOS's sizes (the new `ui/free/FreePreviewText.kt`), and made the badge, the
  add button and the subscription footer one line as tall as its line height (the new `ui/components/OneLineHeight.kt`). The
  tether section and `SubscribeCTA` use them, and the sheet gained one badge tag constant. Final source SHA-256: section
  51435e2c486d0951b35e0181faf6639dd7a1e9549e5aa9db97bab6dc6c355d0b, sheet
  b454aedcb659271dd421a4637aa45226d3c29894141b45dacb6515126a1c0997, CTA
  021037d2ec6e904c780b85698202a5ebcdb0e185dc5f0a86748f587e4970d1e2, text styles
  53a6d5052ed74d144c48ecea871fdae460f99383d199483bef0ed46936065d1a, line height
  88e5d8453d35ea9ae12459f3fe69338c4dc3e204682df53f9d4f23fa5b527c08.
- The debug and ciMinified reports (`R4c/polish_r4/seal_r4b/`) were reviewed before sealing. There are no unresolved
  references or static writes outside a class's own initialiser, and `C02` passes in both variants. Callbacks (23) and
  versions are byte-identical.
  - App classes 84→86: `OneLineHeightKt` and `FreePreviewText` joined. None left.
  - Uses 411→428 (+17, −0): the Revision 6 members named above. There is still no saving, notification manager, system
    service, `Context`, SharedPreferences, reflection, Firebase or Hilt member.
  - Sources 26→28: the two new files joined, and the section, sheet and CTA lines changed.
- The release uses list's change from the sealed release list is the debug change line for line. The two lists still differ
  in the three members named above. The table above names the new hashes for every file except `closure_callbacks.txt` and
  `closure_versions.txt`.

## Revision 7 (2026-12-14 KST)

- Reason: the S10-30 S6 scope decision `R4c/S10/s10_9/release_review/decision_s1030_s6_scope.r1.md`. iOS's tether alert sheet
  writes no 원 after the threshold, so `ui/alert/SourceAlertFields.kt` no longer draws the `Text("원")` beside the threshold
  input. The premium sheet and this preview share that body. Final source SHA-256
  b5fba2ed1a5d958bf54d655b060f05133e9c9d60635354994ebc265b6755ff86.
- The debug and ciMinified reports (`R4c/polish_r5/seal_r5a/`) were reviewed before sealing. There are no unresolved
  references or static writes outside a class's own initialiser, and `C02` passes in both variants.
  - Of the files, only the fields line of `closure_sources.txt` changed. App classes (86), uses (both lists), callbacks (23)
    and versions are byte-identical: the removed text was one more call of `Text`, which the fields still use.
- The table above names the new hash for `closure_sources.txt`. The ciMinified unit tests matched it; benchmark and
  s5Benchmark are checked in CI.

## Revision 8 (2026-12-14 KST)

- Reason: the S10-31 S6 scope decision `R4c/S10/s10_9/release_review/decision_s1031_s6_scope.r1.md`. UI polish r6 put the free preview sheets' title in the
  middle of the bar as iOS does, through a title bar the three sheets share (the new `ui/free/PreviewSheetTitleBar.kt`);
  made the threshold box and the condition button one height (`ThresholdStep.kt`, `SourceAlertFields.kt`); set the tether
  fields' number, condition and notice text smaller, toward iOS, and gave the repeat card and notice parameters the comparison
  sheet also uses (`SourceAlertFields.kt`); and made the subscription footer lower (`SubscribeCTA.kt`). Final source
  SHA-256: title bar 14d3e64a231e143e4d6a99aef9bff656d6dcb3a61e38cda244301ac366b3b659,
  sheet c95316451e4de7fd97ed05396d3ad1ff5619009ed7b2579a9e00318f6c4e3533,
  fields f2f5234d0b00558f3b6d25dc6ff944efac9b81edf6d9a1359e7208c2944607e7,
  stepper d1aaaf7dede0aebbb5ce72605b33dd201db73047cfbaf6d8a40099bfe9300bb6,
  CTA a8486bb254c76b7d952e817e2a82f087107850f7ed50c83afb63055a3da455b4.
- The debug and ciMinified reports (`R4c/polish_r6/seal_r6a/`, delta `R4c/polish_r6/seal_r6a/delta.r1.txt`) were reviewed
  before sealing. There are no unresolved references or static writes outside a class's own initialiser, and the
  forbidden checks of `C02` pass in both variants. Versions are byte-identical.
  - App classes 86→89 (−1 +4): the four title bar classes joined; the sheet's close text lambda moved there.
  - Uses 428→437 (+9, −0): the Revision 8 members named above. There is still no saving, notification manager, system
    service, `Context`, SharedPreferences, reflection, Firebase or Hilt member.
  - Callbacks (23): the sheet's five rows were renumbered (`…$lambda$25$lambda$24…` became `…$lambda$24$lambda$23…`)
    because the close text left the sheet. Their owners, arities and the inputs they write are unchanged. The title bar
    hands `onClose` to `TextButton` without invoking it, so it has no callback site.
  - Sources 28→29 (−4 +5): the title bar joined, and the sheet, fields, stepper and CTA lines changed.
- The release uses list's change from the sealed release list is the debug change plus
  `ComposablesKt.getCurrentCompositeKeyHashCode`, which the debug list already had and which resolves in the ciMinified
  report. The table above names the new hashes for every file except `closure_versions.txt`.

## Revision 9 (2026-12-14 KST)

- Reason: the S10-32 S6 scope decision `R4c/S10/s10_9/release_review/decision_s1032_s6_scope.r3.md`. UI polish r7 made the bank alert sheet draw its repeat card and note
  rows as the tether, comparison and kimchi sheets and iOS do, by moving `SourceAlertRepeatCard`, `SourceAlertRepeatItem`
  and the note row (now `AlertBannerRow`) out of `SourceAlertFields.kt` into the new `ui/alert/AlertSheetSharedParts.kt`,
  which the bank fields use too. The tether sheet draws exactly what it drew before. Final source SHA-256:
  shared parts 419caed6e6049402597bfe170b970da08c56d13d5547f96480a0f198e619b65c,
  fields 042a5c9c490536a30469cd9afa9b8433c67535f526cdc2b8ad46d9895fd6ddff.
- The debug and ciMinified reports (`R4c/polish_r7/seal_r7a/`, delta `R4c/polish_r7/seal_r7a/delta.r1.txt`) were reviewed
  before sealing. There are no unresolved references or static writes outside a class's own initialiser, and the
  forbidden checks of `C02` pass in both variants.
  - App classes 89→90 (−2 +3): the repeat menu's two lambda classes moved from `SourceAlertFieldsKt` to
    `AlertSheetSharedPartsKt`, and that file class joined.
  - Sources 29→30 (−1 +2): the shared parts joined and the fields line changed.
  - Uses (both lists), callbacks (23) and versions are byte-identical: the moved code calls the same members.
  - Roots 35→32 in both variants (`roots.txt`, which is not sealed): the two repeat menu lambda classes and
    `SourceAlertRepeatItem` are no longer classes of a root source, because they left `SourceAlertFields.kt`. They are
    still reached, the lambdas under their `AlertSheetSharedPartsKt` names, through the fields' calls into the shared
    parts. `AlertSheetSharedParts.kt` is not made a root: it hands its callbacks to Compose without calling them.
  - After sealing, only the iOS comments of the shared parts and the bank fields were corrected (same line count). The
    reports were made again (`R4c/polish_r7/seal_r7b/{debug,ciMinified}/`); per `R4c/polish_r7/seal_r7b/delta.r1.txt`
    only the shared parts' line of `closure_sources.txt` changed here.
- The table above names the new hashes of the two files that changed.

## Revision 10 (2026-12-15 KST)

- Reason: the S10-34 S6 scope decision `R4c/S10/s10_9/release_review/decision_s1034_s6_scope.r1.md`. UI polish r8 stopped the bank and tether threshold field
  from cutting `1470.10` to `147(` in a narrow window (e.g. 320dp). `ui/alert/ThresholdStep.kt` gains the threshold row
  `ThresholdConditionRow`: when the field cannot hold the sample `8888.88` and 4dp of cursor room, the condition button
  goes 8dp under it, at the start (iOS `ThresholdConditionLayout`); otherwise it is laid out as the old `Row` was. The
  tether fields use it for their threshold row. Final source SHA-256:
  stepper fe78a520f6d1336f3fd42018418300ad1c98fa1a8d885e3a259d43df119e5436,
  fields 8aaf8de8ae21f6f28dd126a628e8a3beafe2bebd66aa9b0515b20dd9063b07bf.
- The debug and ciMinified reports (`R4c/polish_r7/s1034/seal_r8a/`, delta `R4c/polish_r7/s1034/seal_r8a/delta.r1.txt`) were reviewed
  before sealing. There are no unresolved references or static writes outside a class's own initialiser, and the
  forbidden checks of `C02` pass in both variants once `STEPPER_CALLBACK_SITES` names the eight sites below.
  - App classes 90→93 (+3): the row's measure policy and the fields' two lambdas it is handed (see above).
  - Uses 437→450 debug and 438→451 release (+13 each, the same members): the row's `Layout(contents)`, the sample
    width's text measurer, `TextStyle.copy`, `listOf` and `single` (see above). None matches `FORBIDDEN_USE`.
  - Callbacks 23→24 (−3 +4): the row's one site (`Function2`, row 4) joined. The stepper's other sites only changed
    their numbers, with the same descriptors and arities: `ThresholdStepButton$lambda$6$lambda$5` (`Function0` and
    `Function1`) → `$lambda$8$lambda$7`, and `$lambda$9$lambda$8$lambda$7` → `$lambda$11$lambda$10$lambda$9`, which
    now sorts before them. `STEPPER_CALLBACK_SITES` in the test names these eight.
  - Sources 30→30 (−2 +2): the stepper and fields lines changed. Versions are byte-identical.
  - Roots 32→34 in both variants (`roots.txt`, which is not sealed): the fields' two new lambda classes belong to the
    root source `SourceAlertFields.kt`.
- The table above names the new hashes of the five lists that changed, and the callbacks section its new rows.

## Revision 11 (2026-12-15 KST)

- Reason: S10-37 K3a, the 달러선물 alerts on the dollar tab (design verdict `R4c/polish_r7/k3/design.astra.r1.log`). The tether editor's code now
  takes the tab's decimal places and asset: `SourceAlertDraftRules.seed`, `pick`, `formatThreshold` and `normalize`
  and the `SourceAlertEditor` delegates gain `digits` (default 0, the tether's whole won; 1 for the 달러선물's 0.1),
  `SourceAlertEditor.submit` gains `asset` (default the tether's `SourceAlertRowPolicy.SETTINGS_ASSET`), and the tether
  fields' `SourceAlertHeader` and `SourceAlertThresholdSection` take the tab's noun, pair code and step policy (defaults
  the tether's `테더`, `(USDT/KRW)` and `ThresholdStepPolicy.INTEGER`). The free preview passes none of them, so it
  draws and computes what it did. Final source SHA-256:
  rules 0e7da1d44f087d915ab3e3835a1ac0480ae995eda6255c5558e9bdc0596bfd8d,
  editor 77ddfba451d416711740d6915be00e37d2f955a871570d6faaa58aef991aed06,
  fields 8cab884b8628e1774b24a9c8fb062f391b5d06b71d0f9f158f2fe093160fe410.
- The debug and ciMinified reports (`R4c/polish_r7/k3/seal_r1/`, delta `R4c/polish_r7/k3/seal_r1/delta.r1.txt`) were reviewed before sealing.
  There are no unresolved references or static writes outside a class's own initialiser, and `C02` passes in both
  variants.
  - Of the files, only the three lines of `closure_sources.txt` for these sources changed. App classes (93), uses
    (both lists), callbacks (24) and versions are byte-identical: the new parameters are plain values and defaults,
    and the preview reaches the same members.
- The table above names the new hash for `closure_sources.txt`. After sealing, Debug `C03` passes and the ciMinified
  report is byte-identical to the seal. The archived ciMinified run (`R4c/polish_r7/k3/seal_r1/closure_ciMinified.log`)
  is from before the seal, when its two `C03` checks failed. Benchmark and s5Benchmark are checked in the full JVM run
  of the four variants and in CI.

## Revision 12 (2026-12-30 KST)

- Reason: S10-48, the user's report of 2026-12-30 that the 달러선물 wore the letters "달러" where iOS draws a gift box. The logo
  source `ui/components/SourceIcon.kt`, which the tether preview's exchange picker shares, gains the private `KrxMark`: a white
  gift box on the futures' violet. The free preview offers the five exchanges only and never names the 달러선물, so it does not draw
  it; the analyzer reaches it because it follows the whole class. Final source SHA-256: logo
  022127496a046d0a3273e46a5245442d653828f1212f5a7f839d27efe4fd83cf.
- The reports of the four variants (`R4c/release_h/krx_on/b14_s1048_closure_r1/`, before and after) were reviewed before sealing.
  There are no unresolved references or static writes outside a class's own initialiser, and `C01` and `C02` pass in all four
  variants.
  - Uses 450→457 debug and 451→458 release (+7 each, the same members, none left): `BoxScope.matchParentSize`, `Modifier.then`,
    the `ColorPainter` constructor, `defaultMinSize`, `Modifier.alpha`, `Role.Image` and the drawable `ic_source_krx`. None matches
    `FORBIDDEN_USE`.
  - Sources 30→30 (−1 +1): the logo line changed. App classes (93), callbacks (24), versions and the 34 roots are byte-identical.
- The table above names the new hashes of the three lists that changed. The after reports of benchmark and s5Benchmark are
  byte-identical to ciMinified's.
