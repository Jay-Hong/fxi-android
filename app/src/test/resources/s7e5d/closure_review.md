# S7 E5d bytecode closure 검토 기록

근거: 합의 계획 r4 `e5d_gaphunt.claude.r4.md`(756445c6d56828c0a6eb8a8aa9d41f905af18ccf31842cc43f8d963b42a1a7ec) G13·G14 교체 D1. 시험은 `S7E5DBytecodeClosureTest`, 해석기는 `S7E5DClassClosure`다. 아래 목록 다섯이 이 기록으로 봉인된다. 목록이나 이 기록이 바뀌면 시험이 실패하고 다시 검토해야 한다.

| 목록 | SHA-256 |
| --- | --- |
| closure_app_classes.txt | 790c993f3afd852532febf48f1d46f53b40e166dd00678287545d1eca101af83 |
| closure_uses.txt | bd43d299253a1430506316e0d2e9c86f09fd9b53eb3dd15ca835ee2fe4514f07 |
| closure_callbacks.txt | 1e926f8b11b2b9c77a59f0a036470074055a1c9923d6aa068ce19b379083f585 |
| closure_sources.txt | df87b17586c510434886358fd98ab6714d5ae78d419d30e383df173ce7e64dc3 |
| closure_versions.txt | 7491fa63d0dab9261842f9b8f7d51e95f5191e381f25a717707614134a3a4faa |

이 목록은 참조 트리(`s7e5d-ref`)의 바이트에서 나왔다. land 트리의 독립 구현 바이트는 다르다. 그러므로 land 단계에서 그 바이트로 목록을 다시 만들고, 이 기록과 같은 항목으로 다시 검토해 봉인한다. PostS6 원장 재결속과 같은 단계다. 참조 봉인을 land 통과의 근거로 쓰지 않는다.

## 입력과 대응

- 해석 대상은 variant의 실제 runtime class다. main은 `build/intermediates/runtime_app_classes_jar/debug/.../classes.jar`, 시험 fixture는 debugUnitTest class 디렉터리다. 둘 다 시험 실행 직전의 compile 산출이다.
- 루트는 preview 소스 다섯에서 나온 class다. 같은 package에서 `SourceFile`이 그 소스인 class와, 이름으로 그 안에 중첩된 class(`Outer$…`) 전부다. inline 함수가 만든 객체(`…$$inlined$onDispose$1`)는 inline 함수의 `SourceFile`(`Effects.kt`)을 지니므로, 중첩 이름으로 잡고 바깥 class의 소스로 대응시킨다. 소스가 없는 대응은 `no-source`로 남아 봉인과 어긋난다. 이번 목록에는 없다.
- G12 Screen 배선 범위는 bytecode 루트에 넣지 않았다. 그 범위는 소스 수준 배선 검사(`S7E5DStructureTest` G12)가 데이터·제어 의존까지 본다. Screen class 전체를 루트로 하면 무료 화면 전부가 closure에 들어온다.

## app class (98개)

- preview 다섯 소스의 class: session·host·sheet·section·CTA·fields와 그 lambda, Compose 합성 class, coroutine 본문 class.
- 순수 editor model: `BankAlertEditor`·`BankAlertEditorInput`·`BankAlertEditorCheck`·`BankAlertEditorMode`·`BankAlertSubmit`·`BankAlertRepeatTexts`·`BankAlertThresholdTone`·`AlertConditionExtensionsKt`, 그리고 tag 객체 `AlertAddSheetTags`(소스 `AlertAddSheet.kt`).
- domain model과 DTO: `Bank`·`AlertCondition`·`AlertSetting`·`ExchangeRate`·`FreeTab`·`RepeatInterval`·`SupportedCurrency`·`RepeatIntervalChange`, 그리고 그 serializer와 `InstantSerializer`. 값과 직렬화뿐이다.
- `BankAlertDraft`·`BankAlertEdit`: `BankAlertEditor.submit`이 만드는 값 class다. class 단위 closure라서 submit 경로가 함께 들어왔다. 소스는 `BankAlertSettingsOwner.kt`이지만, owner class 자체(`BankAlertSettingsOwner`)는 closure에 없다. 이 소스 hash가 봉인에 들어가므로 owner 파일이 바뀌면 이 검토가 다시 열린다.
- theme: `ColorKt`·`RateLayoutMetrics`. 색 값과 layout 값이다.
- 임계값 스테퍼(개정 7): `ThresholdStepKt`와 그 누르기 제스처의 lambda·coroutine 본문 class 넷, 순수 계산 `ThresholdStepPolicy`(`Companion`)·`ThresholdStepEngine`(`Step`), 그리고 fields의 `ThresholdInputSection$1$1$1`.
- host의 test seam이 받는 읽기 전용 값 class 둘: `PreviewHostContext`(host·session의 불투명 식별자와 그 session이 적용한 binding)·`PreviewSignalOrigin`(signal이 발행된 session·binding·token). 개정 3.
- 한 줄 높이(개정 10): `OneLineHeightKt`(한 줄 `Text`를 지정한 줄 높이로 배치하는 layout modifier)와 `FreePreviewText`(무료 섹션의 배지·안내·추가 버튼 `TextStyle` 세 값을 가진 object).
- 시트 제목 막대(개정 11): `PreviewSheetTitleBarKt`와 그 측정 정책 `PreviewSheetTitleBar$2$1`, 닫기 버튼 글자의 `ComposableSingletons$PreviewSheetTitleBarKt`와 그 lambda. 시트 소스에 있던 같은 글자의 `ComposableSingletons$FreeBankAlertPreviewSheetKt$lambda-2$1`은 이 파일로 옮겨져 빠졌다.
- 공용 반복 카드·안내 행(개정 12): `AlertSheetSharedPartsKt`와 그 반복 메뉴의 lambda 둘(`…$SourceAlertRepeatCard$1$2$2`·`…$1$2$2$1$2`), 메뉴 항목 값 class `SourceAlertRepeatItem`. 은행 fields의 옛 메뉴 lambda 둘(`BankAlertEditorFieldsKt$RepeatSection$1$4`·`…$1$4$1$1`)은 빠졌다. 테더 fields의 `SourceAlertFieldsKt`(테더 격자·임계값)는 은행 closure에 닿지 않는다.
- 숫자칸 행(개정 13): `ThresholdStepKt$ThresholdConditionRow$1$1`(숫자칸과 조건 버튼을 한 줄에 둘지, 버튼을 숫자칸 아래로 내릴지 정하는 측정 정책)과 은행 fields가 그 행에 넘기는 composable lambda 둘(`BankAlertEditorFieldsKt$ThresholdInputSection$1$1`·`…$1$2`, 숫자칸과 조건 버튼).
- D26이 0으로 두는 capability class는 0이다. 시험의 `FORBIDDEN_APP`이 이를 강제한다.

## library 사용 (431개, 종류·owner·member·descriptor)

모두 읽었다. 묶음별 판단은 다음과 같다.

- Compose ui·runtime·foundation·material·material3·animation(240): layout·text·shape·graphics·painterResource·testTag·icon·ModalBottomSheet·SheetState·DropdownMenu·Button·Divider·Text·Icon, 스테퍼의 pointer input(누르기·길게 누르기)·semantics(역할·설명·비활성·onClick)·material icon(`Add`·`Remove`)·`rememberUpdatedState`, 한 줄 높이의 layout modifier(`layout`·`Measurable.measure`·`Placeable`의 폭·높이·첫 기준선·`place`·`Constraints.copy`·`constrainHeight`·`roundToPx`)와 무료 글자 스타일의 `LocalTextStyle`·`TextStyle.merge`·`getLineHeight`·`FontWeight.Normal`(개정 10), 시트 제목 막대의 `Layout`(`MeasurePolicy`·`Constraints`의 최소·최대 높이와 최대 폭·`Constraints(…)`·`placeRelative`)과 `TextOverflow.Ellipsis`(개정 11), 공용 반복 카드의 `UnfoldMore` 아이콘과 메뉴 항목의 `selected` semantics(개정 12), 숫자칸 행의 여러 내용 `Layout`(`MultiContentMeasurePolicy`·`createMeasurePolicy`·`combineAsVirtualLayouts`·`Constraints(…)`·`hasBoundedWidth`·`Alignment.Vertical.align`·`MeasureScope.roundToPx`)과 표본 폭을 재는 `rememberTextMeasurer`·`TextMeasurer.measure`·`TextLayoutResult.getSize`·`TextStyle.copy`(개정 13), composer·effect(DisposableEffect·LaunchedEffect의 `createCompositionCoroutineScope`)·state·CompositionLocal 읽기다. saveable·`LocalContext`·`LocalUriHandler`·clipboard·focus·haptic·window·lifecycle 사용은 0이다.
- JDK(65): `Object`·`String`·`StringBuilder`·박싱·`Math.abs/floor/max/min/round`·`Long/Number.longValue`·`ArrayList`·`Double` 판정·`Enum.valueOf/clone`(enum의 표준 생성 코드)·`LinkedHashMap` 복사·`CharSequence`·`Iterable/Iterator/Collection/List/Map/Set`·`NumberFormat`·`Locale.KOREA`·예외 생성자. 입출력·network·thread·reflection은 0이다.
- Kotlin 표준(58): collections·ranges·text·Pair·Lazy·enum entries·intrinsics·coroutine intrinsics·`SuspendLambda`·`RestrictedSuspendLambda`(제스처 본문)·`Ref$BooleanRef`·함수 interface(개정 10의 layout lambda `Function3` 포함), 개정 11의 int `coerceIn`·`coerceAtLeast`, 개정 12의 `collectionSizeOrDefault`(반복 항목의 `mapIndexed`), 개정 13의 `single`(숫자칸 행의 측정 목록).
- kotlinx.coroutines: `launch`·`ensureActive`, 스테퍼의 `coroutineScope`·`isActive`·`delay`·`Job.cancel` 여섯. kotlinx.datetime: `Instant`의 parse·toString·hashCode. kotlinx.serialization(37): domain model serializer의 생성 코드이며 encode·decode뿐이다.
- 나머지: kotlinx.coroutines 6, kotlinx.datetime 4, kotlinx.serialization 37, app의 SAM 1, resource 20. 합 431.
- invokedynamic: `LambdaMetafactory`(lambda, SAM은 `FunctionN#invoke`와 `FreeAlertPreviewOpener#open`)와 `StringConcatFactory` 둘만 있다. 다른 bootstrap과 `CONSTANT_Dynamic`은 0이다(있으면 해석기가 풀리지 않은 것으로 보고한다).
- resource: `R$drawable`의 은행 아이콘 20개(BankIcon).

## 함수값 호출 지점 (26개)

모두 preview가 받은 함수값을 부르는 곳이다. 연결은 참조 소스에서 확인했다.

| 지점 | 부르는 것 |
| --- | --- |
| `BankAlertEditorFieldsKt.BankAlertEditorFields$lambda$12…` 다섯 | `onInput`(은행 선택·임계값 입력·스테퍼 한 칸·조건·반복). preview에서는 host의 `session.edit(token, …)`이다. |
| `ThresholdStepKt…` 여덟 | 스테퍼가 받은 함수값: 입력 상자의 `content`(입력란), 한 번 누르기의 `current` 읽기와 `onStep` 쓰기, 접근성 `onClick`과 제스처 안의 같은 누르기, 길게 누르기(`hold`)의 `current`·`onStep`. `onStep`은 위 스테퍼 한 칸으로 이어진다(개정 7). 숫자칸 행이 `combineAsVirtualLayouts`로 묶은 숫자칸·조건 버튼(fields가 넘긴 composable)을 그리는 지점 하나(개정 13). |
| `BankAlertEditorFieldsKt$SegmentedBankGrid$1…` | 은행 칸의 `onBankSelected` → 위 은행 선택 |
| `BankAlertEditorFieldsKt.RepeatSection$lambda$37…`(개정 12, 개정 13에서 번호만 바뀜) | 반복 항목의 `onSelect`가 메뉴를 닫고 `onRepeatSelected` → 위 반복 |
| `FreeAlertPreviewSessionKt.FreeAlertPreviewHost(…)` Function4 | host의 `content(opener)`. Screen이 넘긴 composable이며 G12가 본다. |
| `FreeAlertPreviewHost$1$1` Function1 | `hide` seam의 기본값 `{ it() }`이 실제 hide를 부른다. |
| `FreeAlertPreviewHost$10$1` Function0·Function1·Function2 | 전달 effect의 `onSubscribe`(Root, 제거 뒤 유효할 때만), `onEvent("delivered …")`, `beforeDeliver` seam(개정 3부터 signal의 origin을 받으므로 Function2) |
| `PreviewSheet$finish` Function1 | `onSignal` → host의 `signal` 상태 |
| `PreviewSheet$lambda$31$lambda$30` Function1 | `onEvent("shown …")` |
| `PreviewSheet…$$inlined$onDispose$1.dispose` Function1 | `onEvent("removed …")` |
| `FreeAlertPreviewHost$lambda$14$lambda$13` Function1 | `onContext(PreviewHostContext(…))`: invalidate 뒤 매 composition의 문맥 보고(개정 3) |
| `FreeAlertPreviewHost…$$inlined$onDispose$1.dispose` Function1 | `onContext(null)`: host 이탈(개정 3) |
| `PreviewSheet$requestHide$1` Function2 | `hide` seam(실제 hide closure를 받는다) |

닫기·CTA·section 진입의 `onClick`은 함수값을 Compose component에 넘기는 곳이다. preview 코드가 부르지 않으므로 호출 지점이 아니다. 무엇을 넘기는지는 소스 수준 구조 시험과 기기 시험이 본다.

## static 쓰기와 풀리지 않은 것

둘 다 0이다. 자기 class 초기화 밖의 static 쓰기(top-level var·object 속성·다른 class field)와, 풀리지 않은 참조(app class 파일 부재·모르는 bootstrap·`CONSTANT_Dynamic`)가 생기면 시험이 실패한다.

## 의존 버전

`gradle/libs.versions.toml` 전체 hash로 결속했다. 어느 의존이 바뀌어도 다시 검토한다.

## 개정 1 (2026-11-16 06:07 KST)

- 기기 첫 실행(`dev/e5d_dev1.*`)에서 host의 열림→닫는 중 전이가 시트를 새로 만드는 결함이 드러났다(`when` 두 분기의 호출이 서로 다른 group). `FreeAlertPreviewHost`가 `PreviewSheet`를 한 곳에서 부르고, 열림·닫는 중의 차이(`enabled`)는 `PreviewSheet` 안의 비-composable `when`이 정하도록 고쳤다. 새 class는 없다.
- 그 결과 lambda class 두 개의 번호만 바뀌었다(`FreeAlertPreviewHost$8$1` → `$7$1`, `PreviewSheet$lambda$24$lambda$23` → `$lambda$23$lambda$22`). `closure_uses.txt`·`closure_versions.txt`는 그대로, class 75·use 335·callback 15도 그대로다. 위 표의 해시 셋과 대응 표의 이름 둘을 갱신했다.

## 개정 2 (2026-11-18 19:13 KST)

- 근거: 합의 계획 r3 `e5d_devfix_plan.claude.r3.md`(77163efa527add4cf675bee56bbf5efdf4c50363585cdb3eacf8ddb53bb99686) X1·X6. 기기 3차에서 teaser의 펼침이 lazy item 안 `remember`라서 만료(위쪽 item 증감)와 스크롤 이탈로 사라졌다(`dev/e5d_probe3.out.txt`). 펼침을 page가 갖도록 옮겼다.
- 바뀐 바이트: `FreeBankAlertPreviewSection.kt`는 `expanded: Boolean`과 `onToggle: () -> Unit`을 받고 toggle의 `clickable(onClick = onToggle)`로 넘긴다. 자기 `remember`와 그 import 넷은 없어졌다. section 소스 SHA-256 7a9945fd453d226c1ad872544ba0884958e4ad2d2cccacde632383e9c39036c3.
- 재생성 결과를 본 뒤 봉인했다. 다섯 목록 중 `closure_sources.txt`의 section 줄만 바뀌었다. app class 75·library 사용 335·함수값 호출 지점 15는 그대로이고, class 이름 변화도 없다. `onToggle`은 preview 코드가 부르지 않고 Compose의 `clickable`에 넘기기만 하므로 호출 지점이 아니다(위 "닫기·CTA·section 진입의 `onClick`"과 같은 경우). 위 표의 `closure_sources.txt` 해시 하나를 갱신했다.
- 수동 연결: `onToggle`은 이제 section 밖에서 오는 함수값이다. Screen의 `FreeSnapshotTabContent`가 LazyColumn 밖, 조건 없이 `var previewExpanded by remember { mutableStateOf(false) }`(plain remember, 저장 0)로 상태를 갖고, item에서 `FreeBankAlertPreviewSection(expanded = previewExpanded, onToggle = { previewExpanded = !previewExpanded }, onOpen = onOpenPreview)`로 넘긴다. toggle은 그 Boolean만 뒤집는다. 최종 Screen 소스 SHA-256 b6aa3f72ba57a628fd7684f4a310daf7ed5eac37de7cf6838307fb6ceec042f8.
- Screen은 이 closure의 루트 다섯에 없다. 따라서 이 재봉인은 새 상태의 비영속성이나 부작용 부재를 검증하지 않는다. 그것은 `S7E5DStructureTest` G12의 `preview-state` 범위·`stateWiring`(선언 하나·위치·초기화의 허용 호출 `remember`·`mutableStateOf`·사용처는 section 인자뿐)과 그 음성 fixture 여섯, 기기 S03(복원 뒤 접힘)·S04(만료 뒤 유지)·S07(스크롤 왕복 뒤 유지)이 맡는다.

## 개정 3 (2026-11-18 22:05 KST)

- 근거: E5d-J J2 계획 r3 `e5dj_j2_plan.claude.r3.md`(190a20a90cb2e9c8184d24ce57633843618d013129ad4eddad8032720736d5c9)의 C1(C1_B_REQUIRED)·C3-1. fixture가 실제 host·session·binding과 signal의 origin을 대조하려면, 운영 seam이 그 값을 읽기 전용으로 넘겨야 한다(사건 순서로는 Closed에서의 binding 변경을 볼 수 없다).
- 바뀐 바이트(J1b):
  - `FreeAlertPreviewSession.kt`: session에 불투명 `identity`와 읽기 전용 `currentBinding`. host에 `onContext: (PreviewHostContext?) -> Unit` seam을 더한다. invalidate 뒤 매 composition에 `PreviewHostContext(hostKey, session.identity, session.currentBinding)`을 보고하고, host가 떠나면 null을 보고한다. `beforeDeliver`는 `PreviewSignalOrigin(wanted.origin.identity, wanted.binding, wanted.token)`을 받는다. 소스 SHA-256 dd53db2426b72b7a5affa37d5e0301eb883157e7b552c28e87daa0478f55f3af.
  - `FreeSnapshotScreen.kt`: `PreviewHostHooks`에 `beforeDeliver(origin)`·`onContext`·`onPage`, no-op 구현, host에 `onContext = hooks::onContext`. `FreeSnapshotTabs`→`FreeSnapshotTabContent`에 `onPage = hooks::onPage`를 넘긴다. page의 composition마다 `PreviewPageMount(tab)` 하나와 `DisposableEffect`의 mount·dispose 보고. 소스 SHA-256 21dc18ebfde460cc3dbd6b530e902f5d0d2cfde6a552c7a151fb52e19bfe177d.
- 재생성 결과를 본 뒤 봉인했다. app class 75→78(`PreviewHostContext`·`PreviewSignalOrigin`·host의 새 onDispose 객체, 나머지는 lambda 번호 이동), library 사용 335 그대로, 함수값 호출 지점 15→17이다. 새 지점은 둘이다: `onContext` 보고, host 이탈 때의 `onContext(null)`. 전달 effect의 `beforeDeliver`는 Function1→Function2다. 위 표의 해시 셋과 대응 표의 이름·행을 갱신했다.
- 수동 연결:
  - Screen이 `hooks::beforeDeliver`·`hooks::onContext`·`hooks::onPage`를 넘긴다. 출하·benchmark type의 accessor(`src/e5dHooksDefault/java`)는 `NoPreviewHostHooks`이고, 세 메서드는 모두 `Unit`이다.
  - page seam은 Screen 안에 있어 이 closure의 루트가 아니다. 대신 `S7E5DStructureTest`의 `seamWiring`(P 시험이 부르는 `reach`의 일부)이 범위로 검사한다. 대상은 다음과 같다.
    - 두 단계 onPage 전달(host → `FreeSnapshotTabs` → `FreeSnapshotTabContent`).
    - plain remember mount 하나와, 그 선언 바로 뒤에 공백만 두고 이어지는 effect. 그래서 사이에 중괄호 없는 조건을 끼울 수 없다. 그 묶음의 중괄호 소유 범위(`previewExpanded`와 같은 본문)와 LazyColumn 앞 위치도 본다.
    - 같은 mount의 mount/dispose 보고, no-op 구현의 정확한 본문.
    - host setup 여섯 문장(`val session` 선언부터 철회까지)의 연속 묶음. 그래서 조건부 실행과 순서 변경을 거부한다.
    - signal origin의 문자열과 생성 횟수.
  - 음성 fixture 열여섯(`P_theSeamWiringCatchesEachBreak_andLeavesTheRestAlone`, 중괄호 없는 조건 넷 포함)이 각 위반을 겨눈 tag로 잡아야 그 시험이 통과한다. 이 재봉인으로 page seam의 비영속성·부작용 부재를 검증했다고 쓰지 않는다.
  - host 쪽 새 seam의 실제 동작(Closed에서의 binding 이동, 새 owner의 새 session, 이탈 때 null, 보류된 전달의 origin)은 기기 H17이 맡는다.

## 개정 4 (2026-11-20 01:42 KST)

- 근거: push(`2c82da32`) 뒤 CI는 `testDebugUnitTest`의 `E5dJourneyStructureTest`에서 실패해 나머지 unit 세 변형을 실행하지 않았다. 무수정 같은 HEAD의 로컬 CI parity r0에서 이 closure 시험이 `testCiMinifiedUnitTest`·`testBenchmarkUnitTest`·`testS5BenchmarkUnitTest`에서 실패했다. 위 목록은 debug variant의 class에서만 만들고 봉인했다(위 '입력과 대응'의 `…/debug/…`).
- 원인: class가 쓰는 library member는 그 variant가 compile하는 library 판을 따른다. catalog가 같아도 판은 build type마다 다르다. debug만 `debugImplementation`으로 ui-tooling·ui-test-manifest를 더하고, debug의 compile classpath는 Compose foundation 1.9.2로 풀린다(`dependencyInsight`: "version resolved in configuration ':app:debugRuntimeClasspath' by consistent resolution", 그 runtime 경로에 ui-tooling-android 1.9.2). ciMinified·benchmark는 1.7.2다(BOM 2024.09.00). 그래서 위 '의존 버전'의 catalog hash 결속은 variant별 해석까지는 잡지 못한다.
- 비교: app class·함수값 호출 지점·소스·버전 목록은 debug와 benchmark·s5Benchmark가 같다. 다른 것은 library 사용 335개 중 둘뿐이고, benchmark와 s5Benchmark의 사용 목록은 바이트가 같다.
  - debug `ClickableKt.clickable-oSLSa3U$default`(`MutableInteractionSource` 인자가 있는 판) ↔ release 계열 `ClickableKt.clickable-XHw0xAI$default`(그 인자가 없는 판). 같은 `Modifier.clickable(…)` 호출이 판에 따라 다른 overload로 묶였다.
  - debug `ComposablesKt.getCurrentCompositeKeyHashCode (…)J` ↔ release 계열 `ComposablesKt.getCurrentCompositeKeyHash (…)I`. inline된 foundation 본문의 판 차이로 보인다(추정, 호출 지점을 따로 추적하지 않았다).
  - 둘 다 Compose foundation·runtime의 member이고 새 owner·package·capability가 아니다.
- 봉인: library 사용 목록을 build type별로 둔다. debug는 `closure_uses.txt`(그대로), ciMinified·benchmark·s5Benchmark는 `closure_uses.release.txt`다. 목록에 없는 build type은 봉인이 없어 실패한다. 판이 바뀌어 사용이 달라지면 그 build type에서 실패하고 다시 검토한다. 네 build type 모두를 확인하려면 unit 시험 네 변형을 모두 돌려야 한다(CI workflow는 넷을 순서대로 호출하지만, 같은 run 블록의 앞 명령이 실패하면 뒤 명령은 실행되지 않는다).

| 목록 | SHA-256 |
| --- | --- |
| closure_uses.release.txt | 12609f052a1b3a0d240aa8441823b0914cf8a4f2ca425c999df200ca2db0cdb6 |

- 범위 밖: 현재 parity r0의 dependencyInsight에서 debug compile은 foundation 1.9.2, ciMinified·benchmark compile은 1.7.2다. s5Benchmark 사용 목록은 benchmark와 바이트가 같다. 이 개정은 의존 판을 바꾸지 않으며, debug에서 수행한 기기 시험을 release 계열 의존 판의 동작 증거로 확대하지 않는다.

## 개정 5 (2026-11-22 17:04 KST)

- 근거: S8-5c 범위 합의 `R4c/S8/s8_5c_scope.agreed.record.r1.md`(8932b861e56a63c32bbbcdcfc018e6ce9859b2d30e802bef9934e4a1d06b7bbc). 은행 toggle 접수가 그보다 먼저 시작한 GET을 무효화하도록 `BankAlertSettingsOwner.requestRow`의 toggle 분기에 `revision++` 한 줄(과 주석 한 줄)을 넣었다. 최종 owner 소스 SHA-256 c1b861daa1e4458198210d69cb7b6dc42b677de509a6b7a759a1625bc705ede5.
- 위 '입력과 대응'의 `BankAlertDraft`·`BankAlertEdit` 항목대로, closure에 든 것은 같은 소스의 두 값 class이고 owner class 자체는 여전히 없다. 바뀐 줄은 owner class의 private 함수 안에 있어 두 값 class의 바이트와 무관하다.
- 재생성 결과(debug, `R4c/S8/s8_5c_impl/t1/closure_report/`)를 본 뒤 봉인했다. 다섯 목록 중 `closure_sources.txt`의 owner 줄만 바뀌었다. app class·library 사용(debug)·함수값 호출 지점·버전 목록은 봉인과 바이트가 같고, 풀리지 않은 것과 초기화 밖 static 쓰기는 0이다. 위 표의 `closure_sources.txt` 해시 하나를 갱신했다. release 계열 사용 목록(`closure_uses.release.txt`)은 unit 시험 세 변형에서 다시 확인한다.

## 개정 6 (2026-12-09 KST)

- 근거: S10-16 S6 범위 결정 `R4c/S10/s10_9/release_review/decision_s1016_s6_scope.r1.md`(83eaeb00233638ad9b811c4320fab0ae4960c27caffa22719e4dc2f44e87509d). 실기기 큰 글씨에서 시트 머리부의 닫기와 제목이 겹쳐, `FreeBankAlertPreviewSheet.kt`의 머리부를 `Box`에서 `Row`로 바꿨다. 닫기가 먼저 오고 제목은 `weight(1f)`를 받으며, 두 요소의 `Modifier.align(...)`은 지웠다. 최종 sheet 소스 SHA-256 274241827957ae292253c326f6c303c5e6d60f046f622afea4060b701f691fa1.
- 재생성 결과(debug, `build/s7e5d_closure_report/`)를 본 뒤 봉인했다. app class 78·함수값 호출 지점 17·버전 목록은 봉인과 바이트가 같고, 풀리지 않은 것과 초기화 밖 static 쓰기는 0이다. `closure_sources.txt`는 sheet 줄만 바뀌었다. library 사용은 둘이 빠지고 더해진 것은 없다(335→333): `BoxScope.align`과 `Alignment$Companion.getCenterStart`. `Row`·`RowScope.weight`·`Alignment$Companion.getCenterVertically`는 이미 목록에 있었다(같은 closure의 다른 Compose 코드가 쓴다). 위 표의 `closure_uses.txt`·`closure_sources.txt` 해시와 library 사용 절의 개수를 갱신했다.
- release 계열 사용 목록은 같은 두 줄을 뺀 것이고, 개정 4의 표를 이 표가 대신한다. ciMinified unit 시험에서 이 바이트와 같음을 확인한다.

| 목록 | SHA-256 |
| --- | --- |
| closure_uses.release.txt | 6c7d8380dc1e595c9b2c44e404c0e388002c6795c8d3eb4e492ef5d3a9302202 |

## 개정 7 (2026-12-11 KST)

- 근거: S10-22 S6 범위 결정 `R4c/S10/s10_9/release_review/decision_s1022_s6_scope.r2.md`(1d4d28c84764a8965b98625197d91651d83c620cebfb66323486bff631f41e60). UI 다듬기 단위 ①(P-37)에서 은행 알림의 임계값 입력에 iOS의 −/＋ 스테퍼를 붙였다. `BankAlertEditorFields.kt`의 `ThresholdInputSection`이 입력란을 새 파일 `ThresholdStep.kt`의 `ThresholdStepperBox`(`ThresholdStepPolicy.BANK`)로 감싸고, 한 칸 이동은 `onInput`의 임계값으로 들어간다. `BankAlertEditor.kt`에는 스테퍼의 출발값(`stepValue`, 0 허용·저장은 여전히 `check`가 거부)이 더해졌다. 최종 소스 SHA-256: fields b6e57dc5d699e76e4b5d80bffe6db66cbd3f8e3608767b9f6577655d394fe82a, editor 6afac745ffc2b94bfe566aaf2ab4cce5fab99264ab245a632ed3f74ad0a6a681, stepper 273d112611445c0551e3668630eb0e5a612750b47fc9bbb4853bd560889fec5f.
- 재생성 결과(debug `R4c/polish_r1/seal_r1/debug/`, ciMinified `R4c/polish_r1/seal_r1/ciMinified/`, 증감 `R4c/polish_r1/seal_r1/debug_delta.txt`·`release_delta.txt`)를 본 뒤 봉인했다. 풀리지 않은 것과 초기화 밖 static 쓰기는 0이고, `FORBIDDEN_APP`에 걸리는 class도 0이다. 버전 목록은 그대로다.
  - app class 78→88: 위 '임계값 스테퍼' 항목의 열 개가 더해지고 빠진 것은 없다.
  - library 사용 333→385(+53, −1): 더해진 것은 위 묶음별 서술의 스테퍼 몫(pointer input·semantics·icon·coroutine의 `coroutineScope`·`isActive`·`delay`·`Job.cancel`·`Math`·`Ref$BooleanRef`·collections)뿐이다. 빠진 하나는 `TextAlign$Companion.getEnd`로, 입력란의 오른쪽 정렬이 스테퍼 상자로 바뀌며 사라졌다. 입출력·network·thread·reflection·saveable·`LocalContext`·haptic은 여전히 0이다.
  - 함수값 호출 지점 17→25: fields의 람다가 다시 번호 매겨지고(`$lambda$8…` 넷 → `$lambda$12…` 다섯, 늘어난 하나가 스테퍼 한 칸), 스테퍼 일곱이 더해졌다. S87 시험의 `STEPPER_CALLBACK_SITES`가 같은 일곱 지점을 고정한다.
  - `closure_sources.txt`: editor·fields 줄이 바뀌고 stepper 줄이 더해졌다.
- 위 표의 해시 넷과 개수·묶음 서술을 갱신했다. release 계열 사용 목록은 debug와의 차이가 개정 4의 두 줄(`clickable`·`getCurrentCompositeKeyHash`) 그대로이며, 증감은 debug와 같다. 아래 표가 개정 6의 표를 대신한다. ciMinified unit 시험에서 이 바이트와 같음을 확인했고, benchmark·s5Benchmark는 CI에서 확인한다(지금까지 세 변형의 목록은 같았다).

| 목록 | SHA-256 |
| --- | --- |
| closure_uses.release.txt | 851ff70bc2d7738ba482f21312e03af15f0d67c0f56ee5b0843b42a598a41197 |

## 개정 8 (2026-12-12 KST)

- 근거: S10-25 S6 범위 결정 `R4c/S10/s10_9/release_review/decision_s1025_s6_scope.r1.md`. UI 다듬기 r2의 U6에서 김프·비교 알림의 −/＋를 iOS `.fx`·`.integer` 일정으로 바꾸며, 스테퍼 파일 `ThresholdStep.kt`의 순수 계산에 둘을 더했다: 정책 `ThresholdStepPolicy.FX`(0.1 격자, snap 없음)와, 격자 밖 값을 맞춘 뒤 길게 누름을 이어 가는 `ThresholdStepEngine.landed`. 스테퍼 composable(`ThresholdStepButton`·`ThresholdStepperBox`)과 BANK·INTEGER의 값은 바뀌지 않았다. 최종 소스 SHA-256: stepper a240371dffe67a506eeeeb097df7c1f1b5ebc28b3090cc779bb0eacd55cb2c4f.
- 재생성 결과(debug `R4c/polish_r2/seal_r2a/debug/`, ciMinified `R4c/polish_r2/seal_r2a/ciMinified/`)를 본 뒤 봉인했다. 풀리지 않은 것과 초기화 밖 static 쓰기는 0이고, `FORBIDDEN_APP`에 걸리는 class도 0이다.
  - 다섯 목록 중 `closure_sources.txt`의 stepper 줄 하나만 바뀌었다. app class 88·library 사용 385(release 계열 목록 포함)·함수값 호출 지점 25·버전 목록은 바이트가 같다. 새 메서드는 class 단위로 이 closure에 들어오지만, 은행 preview가 쓰는 정책은 BANK뿐이라 FX와 `landed`는 이 경로에서 실행되지 않는다. `landed`가 쓰는 멤버(`isFinite`·`abs`·자기 class의 계산)는 이미 목록에 있었다.
- 위 표의 `closure_sources.txt` 해시 하나를 갱신했다. ciMinified unit 시험에서 같은 바이트를 확인했고, benchmark·s5Benchmark는 CI에서 확인한다.

## 개정 9 (2026-12-13 KST)

- 근거: S10-27 S6 범위 결정 `R4c/S10/s10_9/release_review/decision_s1027_s6_scope.r1.md`. UI 다듬기 r3에서 `RateLayoutMetrics.kt`에 iOS compact 구간(`Compact`, 폭 375dp 미만에서 `fromWindow`가 고른다)과 기준 은행 이름 크기 `referenceLabelFontSize`(getter, `diffFontSize` − 2)를 더했다. Phone·Tablet의 값은 바뀌지 않았다. 최종 소스 SHA-256 38c9a1c5ea36244561905cacdcae27c7a3e87bb0958560ef4db188ba3a40872d.
- 재생성 결과(debug `R4c/polish_r3/seal_r3/debug/`, ciMinified `R4c/polish_r3/seal_r3/ciMinified/`)를 본 뒤 봉인했다. 풀리지 않은 것과 초기화 밖 static 쓰기는 0이고, `FORBIDDEN_APP`에 걸리는 class도 0이다.
  - app class 88·함수값 호출 지점 25·버전 목록은 바이트가 같다. `Compact`는 `RateLayoutMetrics` companion의 값이라 새 class가 없다.
  - library 사용 385→387(+2, −0): `referenceLabelFontSize` getter의 `TextUnit.getValue-impl (J)F`와 `TextUnitKt.getSp (F)J`다. preview 경로는 이 getter를 부르지 않지만, class 단위 closure라 그 본문의 사용이 들어온다. release 계열 목록에도 같은 두 줄이 더해졌다.
  - `closure_sources.txt`: `RateLayoutMetrics.kt` 줄 하나만 바뀌었다.
- 위 표의 `closure_uses.txt`·`closure_sources.txt` 해시와 library 사용 절의 개수를 갱신했다. 아래 표가 개정 7의 표를 대신한다. ciMinified unit 시험에서 이 바이트와 같음을 확인했다.

| 목록 | SHA-256 |
| --- | --- |
| closure_uses.release.txt | b8ff6a575405575ef5adc991e4bcaa48f0af623f2c100bd128317cbf889b8156 |

## 개정 10 (2026-12-13 KST)

- 근거: S10-29 S6 범위 결정 `R4c/S10/s10_9/release_review/decision_s1029_s6_scope.r1.md`. UI 다듬기 r4에서 무료 은행 알림 미리보기의 배지·안내·추가 버튼 글자를 iOS 값으로 줄이고(새 파일 `ui/free/FreePreviewText.kt`), 배지·추가 버튼과 구독 CTA의 한 줄 상자를 지정한 줄 높이로 맞췄다(새 파일 `ui/components/OneLineHeight.kt`). section과 CTA가 이 둘을 쓰고, sheet에는 배지 tag 상수 하나가 더해졌다. 최종 소스 SHA-256: section 97889e9f6a6ab00a90f09ad39714c49aa98384eb026ca284a374cd4dca409757, sheet 37c606ccf6b5744a91db8fe047a205094f1c3aca6585d5ea15939d6931dc56ef, CTA 021037d2ec6e904c780b85698202a5ebcdb0e185dc5f0a86748f587e4970d1e2, 글자 스타일 53a6d5052ed74d144c48ecea871fdae460f99383d199483bef0ed46936065d1a, 한 줄 높이 88e5d8453d35ea9ae12459f3fe69338c4dc3e204682df53f9d4f23fa5b527c08.
- 재생성 결과(debug `R4c/polish_r4/seal_r4b/debug/`, ciMinified `R4c/polish_r4/seal_r4b/ciMinified/`, 증감 `R4c/polish_r4/seal_r4b/delta.r1.txt`)를 본 뒤 봉인했다. 풀리지 않은 것과 초기화 밖 static 쓰기는 0이고, `FORBIDDEN_APP`에 걸리는 class도 0이다. 함수값 호출 지점 25와 버전 목록은 바이트가 같다.
  - app class 88→90: `OneLineHeightKt`·`FreePreviewText`가 더해지고 빠진 것은 없다.
  - library 사용 387→405(+18, −0): Compose 17(위 묶음 서술의 한 줄 높이 layout modifier와 글자 스타일 몫)과 그 measure 블록의 lambda(`Function3`, Kotlin 표준) 1이다. 입출력·network·thread·reflection·saveable·`LocalContext`·haptic은 여전히 0이다.
  - `closure_sources.txt` 21→23: 한 줄 높이·글자 스타일 줄이 더해지고 CTA·section·sheet 줄이 바뀌었다.
- 위 표의 해시 셋(app class·uses·sources)과 app class·library 사용 절의 개수·묶음 서술을 갱신했다. release 계열 사용 목록은 debug와의 차이가 개정 4의 두 줄(`clickable`·`getCurrentCompositeKeyHash`) 그대로이며, 증감은 debug와 같다. 아래 표가 개정 9의 표를 대신한다. ciMinified unit 시험에서 이 바이트와 같음을 확인했고, benchmark·s5Benchmark는 CI에서 확인한다.

| 목록 | SHA-256 |
| --- | --- |
| closure_uses.release.txt | 3b057a9894e3511fc0f8226b0762f1a477dba555da5a426947759b23d6ccea57 |

## 개정 11 (2026-12-14 KST)

- 근거: S10-31 S6 범위 결정 `R4c/S10/s10_9/release_review/decision_s1031_s6_scope.r1.md`. UI 다듬기 r6에서 무료 미리보기 세 시트의 제목을 iOS처럼 막대 가운데에 두는 공용 제목 막대(새 파일 `ui/free/PreviewSheetTitleBar.kt`)를 만들었다. 숫자칸·조건 버튼을 같은 높이로 맞추고 숫자·안내 글자를 줄였으며 (`ThresholdStep.kt`·`BankAlertEditorFields.kt`), 구독 CTA의 높이와 글자를 줄였다(`SubscribeCTA.kt`). 최종 소스 SHA-256: 제목 막대 14d3e64a231e143e4d6a99aef9bff656d6dcb3a61e38cda244301ac366b3b659, sheet a2b9af061ccf51f73cececbaa2a65484303f89a5b9377eaa7ef01bf0358eae97, CTA a8486bb254c76b7d952e817e2a82f087107850f7ed50c83afb63055a3da455b4, 스테퍼 d1aaaf7dede0aebbb5ce72605b33dd201db73047cfbaf6d8a40099bfe9300bb6, fields 2fe249a100ea1fbbbc62c2d580de1aa3a31fc24ab630302cf36f3299fbcc89e6.
- 재생성 결과(debug `R4c/polish_r6/seal_r6a/debug/`, ciMinified `R4c/polish_r6/seal_r6a/ciMinified/`, 증감 `R4c/polish_r6/seal_r6a/delta.r1.txt`)를 본 뒤 봉인했다. 풀리지 않은 것과 초기화 밖 static 쓰기는 0이고, `FORBIDDEN_APP`에 걸리는 class도 0이다. 함수값 호출 지점 25와 버전 목록은 바이트가 같다. 제목 막대는 닫기 함수를 `TextButton`에 넘길 뿐 부르지 않는다.
  - app class 90→93(−1 +4): 위 '시트 제목 막대' 항목의 넷이 더해지고, 옮겨진 닫기 글자 lambda 하나가 빠졌다.
  - library 사용 405→416(+11, −0): Compose 8(`MeasurePolicy`·`Constraints`의 `getMaxHeight`·`getMaxWidth`·`getMinHeight`·`Constraints(…)`·`placeRelative`·`TextOverflow.Companion`과 `getEllipsis`), JDK 1(`Math.max(int,int)`), Kotlin 표준 2(int `coerceIn`·`coerceAtLeast`). 입출력·network·thread·reflection·saveable·`LocalContext`·haptic은 여전히 0이다.
  - `closure_sources.txt` 23→24(−4 +5): 제목 막대 줄이 더해지고 sheet·CTA·스테퍼·fields 줄이 바뀌었다.
- 위 표의 해시 셋(app class·uses·sources)과 app class·library 사용 절의 개수·묶음 서술을 갱신했다. release 계열 사용 목록의 증감은 debug의 열한 줄에 `ComposablesKt.getCurrentCompositeKeyHashCode` 한 줄을 더한 것이다. 제목 막대가 inline한 `Layout`이 부르는 것으로 debug 목록에는 이미 있던 줄이며, ciMinified 보고서에서도 풀렸다. 그래서 두 목록의 차이는 이제 `clickable`의 mangled 이름과 release에만 있는 `getCurrentCompositeKeyHash`(Int 판)다. 아래 표가 개정 10의 표를 대신한다. ciMinified unit 시험에서 이 바이트와 같음을 확인했고, benchmark·s5Benchmark는 CI에서 확인한다.

| 목록 | SHA-256 |
| --- | --- |
| closure_uses.release.txt | fd638d2dd232f71aa785d1bb04a161156a074fb3dcc93698de1a179241bf530d |

## 개정 12 (2026-12-14 KST)

- 근거: S10-32 S6 범위 결정 `R4c/S10/s10_9/release_review/decision_s1032_s6_scope.r3.md`. UI 다듬기 r7에서 은행 알림 시트의 반복 카드와 안내 행을 테더·비교·김프 시트와 iOS처럼 그리도록, 그 둘을 새 파일 `ui/alert/AlertSheetSharedParts.kt`(`SourceAlertRepeatCard`·`SourceAlertRepeatItem`·`AlertBannerRow`)로 옮기고 은행 fields가 그것을 쓴다. 알약만 메뉴를 열고, 현재 항목이 선택·굵게 표시되며, 안내 아이콘은 24dp 상자 안에서 글자의 세로 가운데에 오고, 남은 개수 아이콘은 공용 고리다. 최종 소스 SHA-256: 공용 419caed6e6049402597bfe170b970da08c56d13d5547f96480a0f198e619b65c, fields b006eb6a6310cbe79fb6604e0eadb426ed8c78544ffb2c0e44c8422b7935d90c.
- 재생성 결과(debug `R4c/polish_r7/seal_r7a/debug/`, ciMinified `R4c/polish_r7/seal_r7a/ciMinified/`, 증감 `R4c/polish_r7/seal_r7a/delta.r1.txt`)를 본 뒤 봉인했다. 풀리지 않은 것과 초기화 밖 static 쓰기는 0이고, `FORBIDDEN_APP`에 걸리는 class도 0이다. 버전 목록은 바이트가 같다. 공용 파일은 받은 함수값을 `clickable`·`DropdownMenu`·`DropdownMenuItem`에 넘길 뿐 부르지 않는다.
  - app class 93→95(−2 +4): 위 '공용 반복 카드·안내 행' 항목 그대로다.
  - library 사용 416→419(+4, −1): 더해진 것은 Compose 2(`UnfoldMore` 아이콘, `SemanticsPropertiesKt.setSelected`), JDK 1(`Collection.add`), Kotlin 표준 1(`collectionSizeOrDefault`) — 뒤 둘은 반복 항목 목록을 만드는 `mapIndexed`의 inline 본문이다. 빠진 것은 옛 안내 행의 `Modifier.then` 1이다. 입출력·network·thread·reflection·saveable·`LocalContext`·haptic은 여전히 0이다.
  - 함수값 호출 지점 25→25(−1 +1): 반복 선택의 `onRepeatSelected` 호출 지점이 옛 메뉴 lambda class에서 fields 파일의 static lambda로 옮겨졌다. descriptor `(ZLkotlin/jvm/functions/Function1;Lcom/jay/fxi/data/remote/dto/RepeatIntervalChange;Landroidx/compose/runtime/MutableState;)Lkotlin/Unit;`와 부르는 함수(`Function1`)는 같다.
  - `closure_sources.txt` 24→25(−1 +2): 공용 파일 줄이 더해지고 fields 줄이 바뀌었다.
  - 봉인 뒤 두 파일의 iOS 설명 주석만 고쳐(줄 수 같음) 보고서를 `R4c/polish_r7/seal_r7b/{debug,ciMinified}/`로 다시 만들었다. `R4c/polish_r7/seal_r7b/delta.r1.txt`대로 바뀐 것은 `closure_sources.txt`의 두 소스 줄뿐이고 나머지 목록은 바이트가 같다.
- 위 표의 해시 넷(app class·uses·callbacks·sources)과 app class·library 사용 절의 개수·묶음 서술, 함수값 호출 지점 표의 반복 행을 갱신했다. release 계열 사용 목록의 증감은 debug와 같다(두 목록의 차이는 개정 11 그대로 `clickable`의 mangled 이름과 release에만 있는 `getCurrentCompositeKeyHash`다). 아래 표가 개정 11의 표를 대신한다. ciMinified unit 시험에서 이 바이트와 같음을 확인했고, benchmark·s5Benchmark는 CI에서 확인한다.

| 목록 | SHA-256 |
| --- | --- |
| closure_uses.release.txt | ab14b283c019976f00541a43987152868e51984c4710c6310b84e2475b1e03bf |

## 개정 13 (2026-12-15 KST)

- 근거: S10-34 S6 범위 결정 `R4c/S10/s10_9/release_review/decision_s1034_s6_scope.r1.md`. UI 다듬기 r8에서 은행·테더 알림의 숫자칸이 좁은 창(예: 320dp)에서 `1470.10`을 `147(`로 자르던 것을 고쳤다. 스테퍼 파일 `ui/alert/ThresholdStep.kt`에 숫자칸 행 `ThresholdConditionRow`를 더해, 숫자칸이 표본 `8888.88`과 커서 여유 4dp를 담지 못하는 폭이면 조건 버튼을 숫자칸 8dp 아래 시작 쪽으로 내린다(iOS `ThresholdConditionLayout`). 담을 수 있으면 예전 `Row`와 같은 배치다. 은행 fields는 임계값 행을 이 행으로 바꿨다. 최종 소스 SHA-256: 스테퍼 fe78a520f6d1336f3fd42018418300ad1c98fa1a8d885e3a259d43df119e5436, fields d2e3d449bffaab608449c8b4c0c4340a7bb8944b90143c1343baac1a3677d04e.
- 재생성 결과(debug `R4c/polish_r7/s1034/seal_r8a/debug/`, ciMinified `R4c/polish_r7/s1034/seal_r8a/ciMinified/`, 증감 `R4c/polish_r7/s1034/seal_r8a/delta.r1.txt`)를 본 뒤 봉인했다. 풀리지 않은 것과 초기화 밖 static 쓰기는 0이고, `FORBIDDEN_APP`에 걸리는 class도 0이다. 버전 목록은 바이트가 같다.
  - app class 95→98(+3): 위 '숫자칸 행' 항목 그대로다.
  - library 사용 419→431(+12, −0): Compose 11(위 묶음의 개정 13 항목), Kotlin 표준 1(`single`). 입출력·network·thread·reflection·saveable·`LocalContext`·haptic은 여전히 0이다.
  - 함수값 호출 지점 25→26(−4 +5): 숫자칸 행의 지점 하나(`Function2`, `combineAsVirtualLayouts`가 돌려준 묶음)가 더해졌다. 나머지는 같은 파일 안 lambda의 번호만 바뀌었다: 스테퍼의 `ThresholdStepButton$lambda$6$lambda$5`(`Function0`·`Function1`) → `$lambda$8$lambda$7`, `$lambda$9$lambda$8$lambda$7` → `$lambda$11$lambda$10$lambda$9`, 은행 fields의 `RepeatSection$lambda$38$lambda$37$lambda$36` → `$lambda$37$lambda$36$lambda$35`. descriptor와 부르는 함수는 같다. S87 시험의 `STEPPER_CALLBACK_SITES`는 여덟 지점으로 갱신했다.
  - `closure_sources.txt` 25→25(−2 +2): 스테퍼와 fields 줄이 바뀌었다.
- 위 표의 해시 넷과 app class·library 사용 절의 개수·묶음 서술, 함수값 호출 지점 절의 개수와 스테퍼·반복 행을 갱신했다. release 계열 사용 목록의 증감은 debug와 같다. 아래 표가 개정 12의 표를 대신한다. ciMinified unit 시험에서 이 바이트와 같음을 확인했고, benchmark·s5Benchmark는 전체 JVM 4변형 실행과 CI에서 확인한다.

| 목록 | SHA-256 |
| --- | --- |
| closure_uses.release.txt | 5a9a6f5d568003d39baf22213a4a2a84bf53cc8d8ae286648de23a54f7164a8d |

## 개정 14 (2026-12-16 KST)

- 근거: S10-38 S6 범위 결정 `R4c/S10/s10_9/release_review/decision_s1038_s6_scope.r3.md`(acdfde527c555aead876e4b1efa5543a4b21ec57c843567202a765481e30637e). K3b(알림 누름의 ON 경로)에서 `BankAlertSettingsOwner`에 알림 누름(`onBankTap`)의 once 표시와 그 누름에 묶인 GET(`AlertTapRead`·대기열 `pendingTapReads`·`Chain.tap`)을 더하고, 푸시와 누름의 once 표시를 `markOnce` 하나로 모았다. 최종 owner 소스 SHA-256 9cb2f0b600725e88081b0cc3e794156bdc99c963799600741415383df160dac9.
- 위 '입력과 대응'의 `BankAlertDraft`·`BankAlertEdit` 항목대로, closure에 든 것은 같은 소스의 두 값 class이고 owner class 자체는 여전히 없다. 바뀐 줄은 owner class와 그 private class(`Chain`) 안에 있어 두 값 class의 바이트와 무관하다.
- 재생성 결과(debug `R4c/polish_r7/k3b/seal_r3/debug/`, ciMinified `R4c/polish_r7/k3b/seal_r3/ciMinified/`, 증감 `R4c/polish_r7/k3b/seal_r3/delta.r3.txt`)를 본 뒤 봉인했다. 다섯 목록 중 `closure_sources.txt`의 owner 줄만 바뀌었다(25→25, −1 +1). app class 98·library 사용(debug·release 계열 두 목록)·함수값 호출 지점·버전 목록은 봉인과 바이트가 같고, 풀리지 않은 것과 초기화 밖 static 쓰기는 0이다. 위 표의 `closure_sources.txt` 해시 하나를 갱신했다. ciMinified unit 시험에서 이 바이트와 같음을 확인했고, benchmark·s5Benchmark는 전체 JVM 4변형 실행과 CI에서 확인한다.
