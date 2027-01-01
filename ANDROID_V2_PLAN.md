# Android v2.0.0 계획

```
Status                        : **SCOPE-FROZEN (2026-08-31)** — 범위·D-결정·슬라이스 경계·게이트 확정. 활성 미결정은 O1(비차단) 하나
동결 source baseline       : exchange-rate `2cb6624` · ios `a36682f` · android `676f320` (채집 당시 tracked worktree clean; 본 문서 2개는 docs 동결 커밋 `6cea639`에서 tracked 전환)
동결 기준 장비             : Samsung SM-F711N / Android 15(API 35) / OPENED / 120Hz (D31)
문서 identity              : docs 동결 커밋 **`6cea639`**이 확정한다 — 이후 개정은 개정 절차 기록과 함께
Document authorization        : GO — 문서 작성·보정 승인 (2026-08-30)
Plan approval                 : **APPROVED (2026-08-31)** — 이 계획을 작업의 기준으로 채택. 범위 재논의 종료,
                                개정은 아래 개정 절차로만. **슬라이스 착수는 여전히 개별 GO**(§7 도입부 체인)
Android implementation        : **S0~S10의 구현 커밋이 main에 land했다(2026-12-31 정리).** 남은 출시 조건은 §7의 S5·S11과
                                §10, 출시 원장이 소유한다. 아래는 2026-09-09~11-02의 진행 기록이며 "남은"·"다음"·"미수집"은
                                그때의 상태다. 그 뒤의 land는 각 슬라이스 '진행' 항목에 있다.
                                구현 커밋의 land는 슬라이스 완료가 아니다 — 아래 미충족 항목을 함께 읽을 것.
                                S3는 a~k-1 land(`4f50b64`). 남은 S3 = k-2 lease · k-3 D14 침묵 ·
                                REST bootstrap · topic last-known disk · FX cutover. C4는 구독자 목적지를
                                `PremiumTopicRoute`로 연결했다. ON 기기·legacy 동적 증거는 비공개 ciMinified 로컬 기기로
                                수집됐으며, ROOT-REFUSAL 기기 증거는 미수집이다.
                                L-4b·L-4c·L-4d·L-4e(E1~E6)·L-4f와 S1 회복 신호는 land했다.
                                S1 발급자 회복 경로와 topic 세션·grant 전달자의 runtime 배선은 C4에서 연결됐다.
                                C4 완료 판정은 ROOT-REFUSAL 기기 증거 미수집으로 PENDING_EVIDENCE다(동결 후 13번).
                                C2+b 첫 단위 F2(저장값 배너 해제, S3 'R4-c F2' 항목)는 JVM 계약으로 연결했고 기기
                                증거는 10-05 실기기 확인에서 수집했다(C2+b-3 항목).
                                C2+b-1은 화면 상태에 owner의 canonical topic snapshot을 싣고, 루프 한 턴의 중간
                                발행을 보류해 새 owner와 이전 가격·상태가 함께 발행되지 않게 했다(JVM 계약).
                                C2+b-2a는 탭별 수동 topic 재시도(`retryTopics`)를 세션에 연결했다(JVM 계약, 화면
                                연결 없음). C2+b-2b는 인증으로 끝난 수동 batch를 검증된 credential 회복 1건당 한 번,
                                남은 자동 의무와 한 command로 재개한다(JVM 계약, 동결 후 12번 (2)의 수동 batch 몫).
                                D14 보류 단위는 인증 FAILED로 시작하지 못한 D14 질문을 연결에 보존하고, 인증을
                                증명하는 ACK 뒤 한 번 재개한다(JVM 계약, 의도적 iOS 이탈).
                                C2+b-3은 premium 화면에 topic 배너와 "다시 시도"를 연결했다(JVM·에뮬레이터 계측
                                계약). 10-05 SM-F711N 기기 확인에서 F2 저장값 배너의 표시·해제와 오프라인·복귀 동작을
                                관찰했다. topic 줄 문구는 운영에서 자연 발생하지 않아 기기 미수집이다.
                                S3 그래프 관측 인계는 GObs-1(`ffda7b9`, 후보)·2a(`4233c4a`, 권위·재개)·2b-1(`c30d615`,
                                전달 중단)·2b-2(`b5e6501`, ACK·인증)로 연결했다(JVM 계약, dormant sink, 운영 배선 없음).
                                S4 Graph V2(FX)는 A1(`0265bdf`)부터 U1d(`355af6c`)까지 구현·테스트·정리 commit 45개로
                                요청·디스크·선택·화면·1일 live 봉 모델·관측 어댑터·live projection·발행·표면 가시성·
                                기록기 보존·폐기·연속성 reducer와 owner·topic sink·요청 복구 인계·holder 검증 읽기·메모리 purge
                                대상·graph REST 송신 guard·실제 issuer 그래프 통합 계약(U1a~U1d)을 쌓고 도달 불가 v1 graph 코드를
                                지웠다(JVM·에뮬레이터 계측 계약, 운영 배선 없음). 18번의 세 선행조건이 충족되어(동결 후 7번 대조 완료
                                10-08) RT01-A1(`6c6cadb`)부터 RT07(`43b72d8`)까지 commit 18개로 runtime 조립·은퇴 포트·
                                복구 예산·시간 계기·§9.1 migration을 dormant로 준비했다. 이어 통합과 critical cutover 배선(CC1~CC5-4)·
                                인수 하네스를 land했다. 인수 판정은 C01 조건부 통과·C02 통과·C03 조건부 통과로 S4 소비자 cutover 인수 조건부
                                통과다(S4 '진행' 항목).
                                S5는 S5-1·S5-2a·S5-2b·S5-3의 구현·시험 commit 6개(`1096d68`~`cbaad54`)와
                                S5-4 준비 commit 4개(`67f6fb6`~`fcbb6e8`: fixture·판정기·selector bridge·여정 소스)가
                                land했다(2026-10-13). S5-4 E(측정 도구·s5Benchmark fixture runtime·runner,
                                `7a05035`~`225d1b0`)와 cutover acceptance 하네스 대기 조건(`8b7de72`)이 이어
                                land했다(2026-10-14). 새 펌웨어 S0-f는 `launcher-smoke-a074f3c-r1`(source `a074f3c`)로
                                다시 봉인했다(2026-10-15, slice 7). slice 8 정식 측정 `s5-23bbe3f-r1`은 세 여정 모두
                                합격선 미달(verdict fail)로 끝나 S5는 미완료다. 2026-12-30 사용자 결정으로 v2.0.0의
                                성능 조건을 바꿨고(동결 후 21번) 후보 S0-f는 `launcher-smoke-ddb707d-r2`로 봉인했다. 새 정식 측정은 아직이다.
                                S6은 S6-1(`f7232fc`: KRX 관측 어댑터·프리미엄 KRX 행 projection)과 S6-2a(`5a7a0f1`: topic
                                bootstrap 재시도·분류 순수 정책)를 land했다(JVM 계약, 운영 호출자 0). 이어 S6-2b0a(`e0eef8e`: KRX
                                경합 상한 순수 정책, 운영 호출자 0, 2026-10-22)와 S6-2b0b(`f102623`: 그 상한의 PAC 배선, 스위치 기본
                                꺼짐, 2026-10-23), S6-2b-1a(`159cbbf`: KRX 허가 판정·예약 표지의 PAC 배선, 스위치 꺼짐, 2026-10-24),
                                S6-2b-1b-α(`da1f293`: KRX 소비자 판정과 송신 표지 운반, 스위치 꺼짐, 2026-10-27),
                                S6-2b-1b-β(`f79d334`: KRX 소비자 켬 짝 시험·cutover 인수 15행·U10 결론, 시험만, 2026-10-27),
                                S6-2b-2α(`48bb96a`: KRX 세션 허가 소비·typed 송신·REST 사다리, 스위치 꺼짐, 2026-10-28),
                                S6-3a(`24ea81c`: KRX 구독 실제 정리·세션 메모리 purge, 스위치 꺼짐, 2026-10-28),
                                S6-3b-1(`1fff9b8`: 그래프 KRX 원본 귀속·D1 cutoff로 old KRX 접근 차단, 스위치 꺼짐, 2026-10-28),
                                S6-3b-2(`0302b58`: 그래프 KRX 선택 물리 purge·CAPABILITY memory target, 스위치 꺼짐, 2026-10-28),
                                S6-3c(`4be5b85`: 알림 탭 의도의 metadata 보존과 KRX tap 선택 폐기, 스위치 꺼짐, 2026-10-29),
                                S6-3c-fix(`e7a5004`: 비KRX pending tap의 인증 경계 귀속, 스위치 꺼짐, 2026-10-29),
                                S6-4a(`6087b64`: 운영 KRX desired 생산자·정리·receipt 경계, 스위치 꺼짐, 2026-11-01)와
                                그 시험 관측 보수 S6-4a-fix·obs(`0cb5f05`·`35e7d5a`: 시험만, 2026-11-01)를
                                land했다. S6-3은 2026-10-31, S6-4a는 2026-11-02 완료로 판정했다(내부 이정표, 한정은 S6 '진행').
                                다음은 S6-4b·S6-4c 기본 꺼짐 준비 →
                                S6-2b-2β(최종 동일 후보의 측정용 켬·P1(b))다 (P1(a) 조건부 판정과 남은 조건은 S6 '진행' 항목).
                                S0 근거: 구현·hosted CI `b477c22` / run `33496421777` green, current-runner S0-f·S0-g
                                실기기 evidence도 `b477c22`에서 validator green
S1 상태                       : 저장된 정리 의무는 재시작 조정자와 `DeletionSettlementOwner`가 정산한다(P3-i 연결).
                                `UnimplementedScopePurger`는 조정자의 인자로만 남아 있고 호출되지 않는다. 접근 판정의
                                `AccessEffect.PushDelete`는 기록만 하고 실행하지 않으며 그것이 계약이다(동결 후 23번).
                                D27의 파일 단위 allowlist는 2026-12-31에 세 백업 경로 모두에 구현했다(동결 후 22번).
                                명시적 거부 저장 실패의 S1 잔여 S1r-1·S1r-2b·S1r-2a·S1r-2c는 모두 land했다.
                                봉인·재확인 요구·손실 후보 보류의 process death 지속과 14번이 더한 선행 복구 의도
                                저장·미정산 namespace 은퇴는 P2·P3의 저장·복구 모델로 land했고 P3-i에서 운영에
                                연결했다(동결 후 8·9·10·13·14·15·17번 기록). P3-i 전 그래프 runtime의
                                S1 게이트 범위는 18번이 정한다.
                                후속 확인(S4 CUT-C02 B1 관찰, 10-11): sign-out 복구 barrier가 해제됐는데도
                                `recoverSignOut`이 `CLOSED`를 돌려줄 수 있다 — barrier 자신의 해제가 시도를 지운 신호가
                                응답보다 먼저 도착하는 경합(`AuthAccessBinder.awaitBarrier`). `runRecovery`는 같은 ticket의 시도가 아직 열려 있을 때만 결과를
                                복구 상태의 outcome으로 공개한다. barrier 해제로 시도가 지워진 경로에서는 복구 상태도
                                지워져 이 `CLOSED` 결과는 공개되지 않는다. 화면·후속 처리 전반은 확인하지 않았고,
                                이 관측만으로 운영 결함을 확정하지 않는다
S1.5 상태                     : presenter·순서/표시 설정·legacy bank store 삭제는 land. `RateSourceRegistry`는 한 타입이
                                아니라 §7 S1.5의 속성별 대응표로 닫는다. live/snapshot renderMode 등가까지 포함한 전체 DoD
                                충족은 출시 원장이 소유한다
S2 상태                       : D26 무료 알림 in-memory 미리보기는 은행·테더 거래소·비교/김프가 모두 land했다. 마지막 탭은
                                UID별 키로 저장·복원한다(`FreeTabStore`)
Server implementation         : SV-1·SV-2 구현을 production에 배포했다. SV-1의 기본은 dormant이고 단계 전환은 개별 사용자
                                GO다(2026-12-30~31 observe 관찰). enforce/all 전환과 §10 검증 전에는 공개 rollout을 막는다
S0 source / evidence / deploy  : source `b477c22`는 `origin/main` 반영 · current-runner evidence subject `b477c22` · deploy 0
Public release arming          : 정확한 출시 후보마다 사용자가 승인한다(계약은 D24, 기록은 출시 원장 9행)
Android public rollout        : BLOCKED by SV-1 enforce/all·§10 검증
iOS common server gate        : SV-1 / SV-2
Non-blocking architecture     : SV-0 중앙 evaluator 전환(O1) · SV-3 알림 전달 신뢰성 hardening(DEFERRED) · SV-4 cross-device 계정삭제 hardening
작성                          : 2026-08-29
최종 보정                     : 2027-01-01
```

> **`Plan approval`은 구현 착수 승인이 아니다.** 계획을 기준으로 채택했을 뿐이고, 각 슬라이스 착수에는 별도 GO가 필요하다.
>
> **동결이 뜻하는 것.** 범위(§1)·결정(§5.1)·슬라이스 경계(§6·§7)·게이트(§10)는 확정이며 재논의 대상이 아니다.
> 승인 상태와 구현 권한은 분리한다 — `Plan approval`은 구현을 자동으로 열지 않는다.
> S0는 별도 GO로 완료됐고, S1 이후에는 §7 도입부의 슬라이스별 GO 체인이 그대로 집행된다.
>
> **동결 후 변경은 두 종류뿐이다.**
> 1. **사실 오류 정정·비의미 명확화** — 코드 대조로 틀린 것이 확인된 서술(파일:줄 좌표, 코드 동작 묘사, 오탈자)이나
>    기존 의미를 바꾸지 않는 설명 보강. 범위·결정·게이트·DoD를 바꾸지 않는다. 별도 GO 없이 고치되 무엇을 왜 고쳤는지 기록한다.
> 2. **명시적 개정** — 범위·D-결정·게이트·DoD·미결정 상태를 바꾸는 모든 변경. **사용자 GO가 선행**하고, 바꾼 항목과
>    사유를 함께 기록한다. 릴리스·구현 현장에서 묵시적으로 완화하지 않는다(성능 gate는 §S11이 이를 이미 명시).
>
> **계획 변경이 아닌 구현 세부는 제3의 개정 유형이 아니다.** 동결된 범위·D-결정·슬라이스 경계·게이트·DoD를 바꾸지 않는
> 라이브러리 배선, 클래스/파일 배치, 테스트 내부 구조 같은 선택은 §7의 해당 슬라이스 승인 범위에서 구현하고 evidence에 남긴다.
> 그 세부를 이유로 계획 문구를 고쳐야 할 때 의미가 불변인 설명 보강만 1번이며, 완료조건이나 정책 의미가 바뀌면 2번이다.
>
> 어느 쪽인지 애매하면 **2번으로 처리한다**(false positive가 false negative보다 싸다).
> 검증 절차는 리포 표준(`../exchange-rate/CLAUDE.md` "코드/문서 변경 검증 게이트")을 따른다.
>
> **동결 후 명시적 개정 기록(사용자 수정 권한 위임, 2026-08-31).** 현재 Mac+SM-F711N은 수동 계측 전용으로 두고,
> build CI의 재현성·상시 가용성은 GitHub-hosted Linux/JDK 17이 소유하도록 S0 runner와 DoD를 확정했다.
> 함께 후속 문서에서 회수된 15분 후보값의 Android/서버 S5 이름 충돌을 제거하고, 구현 세부와 계획 개정의 경계를 명문화했다.
> 제품 범위·D-결정·슬라이스 경계·release gate는 바꾸지 않았다.
>
> **동결 후 1번 비의미 상태 명확화 기록(2026-09-01).** 별도 GO로 수행한 S0 구현과 GitHub-hosted CI run
> `33496421777`은 `b477c22`에서 green이다. 이후 `b477c22`가 두 실기기 runner의 임시 source/Gradle/staging 경로를
> 바꾼 데 따른 current-runner 재봉인도 S0-f `launcher-smoke-b477c22-r1`과 S0-g
> `release-admission-b477c22-r1`에서 각각 validator green이다. 기존 `8c18667`·`31df3b9` bundle은 역사 evidence로
> 보존한다. 이 상태 갱신은 범위·D-결정·게이트·DoD·활성 미결정 O1을 바꾸지 않았고, S1 착수와 public
> arming·rollout·deploy를 열지 않았다.
>
> **동결 후 2번 명시적 개정 기록(Claude·Codex 이중 합의, 사용자 위임 2026-09-08).** §7 S3의
> "최초 send 시점 기준 절대 45초 delivery deadline"이 두 가지로 읽혔다 — (a) 시도별 앵커,
> (b) 최초 송신부터 재시도 전체를 묶는 상한. §2.2의 "클라이언트 운용정책은 iOS 기준 SHA를
> 출발점으로 삼는다"에 따라 **(a)로 확정**했다. 동결 SHA `a36682f`의 iOS는 송신 직전에 두
> deadline을 새로 앵커하고 재시도에 이전 deadline을 넘기지 않으며
> (`WebSocketService.swift:533-561`), `testNoResponseStopsAfterExactlyThreeAttemptsIncludingTheFirst`가
> 최초 포함 3회를 기대한다. 전체 45초 상한을 도입할 제품 요구나 확인된 iOS 결함은 이번 대조에서
> 찾지 못했다. 원문이 (a)만 뜻했다는 증명은 아니다 — "ACK가 와도 45초를 다시 시작하지 않는다"는
> (b)도 만족하고, 새 `request_id`가 새 시간 앵커를 함의하지도 않으며, "3회 또는 45초 중 먼저"는
> 그 자체로 모순 없는 정책이다. 그래서 위 "애매하면 2번으로 처리한다"에 따라 1번이 아니라 2번으로
> 기록한다. 아래 §7 S3 본문과 DoD를 함께 고쳤고, 3회 시도 예산·슬라이스 경계·release gate는
> 바꾸지 않았다.

>
> **동결 후 3번 비의미 상태 명확화 기록(2026-09-09).** 머리말의 진행 상태가 "S0 COMPLETE · S1 착수 GO 대기"에
> 멈춰 있어 현재 위치를 설명하지 못했다. S1·S1.5·S2의 구현이 land했고 S3는 a~k-1까지 `origin/main`에 있다.
>
> **구현 커밋의 land는 슬라이스 완료가 아니다.** 그래서 머리말은 land와 미충족을 나눠 적는다 — S1은 실제
> purge·`AccessEffect.PushDelete` 실행·D27 파일 단위 allowlist가, S2는 D26 in-memory preview(은행 family는 S7 E5d `227329b`에서 land, 테더·비교는 S8·S9)와 §7 S2 DoD의
> "UID별 마지막 탭 복원"이 미충족이다. S1.5는 주요 구현이 land했으나 전체 DoD 충족은 미확인이다.
> 코드에 적힌 세 유예 사유는 서로 다르므로 각각 적는다 — purge는 대상이 아직 legacy rate/graph store,
> PushDelete는 **서버 D21 순서 계약 미결**(`PremiumAccessCoordinator` 클래스 KDoc — 8번 기록에서 좌표 정정), backup은 기존 사용자 설정의
> restore 동작 변경을 분리한 것이다. 이 기록은 완료 선언이 아니고 미충족 작업의 후속 슬라이스 이관도
> 승인하지 않는다 — 소유권은 §7·§9.1이 정한 그대로다. 범위·D-결정·슬라이스 경계·게이트·DoD·활성
> 미결정 O1은 그대로이고, 어떤 슬라이스 착수나 public arming·rollout·deploy도 열지 않는다.
>
> **동결 후 4번 비의미 상태 명확화 기록(2026-09-10).** S3 REST bootstrap 착수 전 4방향 조사(서버·iOS·Android·
> 본 문서)에서 세 서술이 코드와 어긋난 것이 확인돼 고쳤다. (1) D8의 삭제 지시는 **이미 수행됐고** 그 행의 인용
> 좌표는 삭제 전 것이다 — 지시는 남기되 수행 사실과 '심볼 이름만 보고 재실행하지 말 것'을 덧붙였다.
> (2) `dxy:spot`은 '현재 topic 계층에 없음'이 아니라 **세 슬라이스에 나눠 이미 land**했다(DTO·decoder S3a
> `32f5994` / domain merge S3b `32446fc` / coordinator 수신 S3k-1 `4f50b64`). (3) REST bootstrap의 'typed 오류
> 행렬 적용'은 바로 위 WS 행렬을 가리키는데, **REST는 일부 오류 문자열을 공유할 뿐 envelope·적용 범위·인증/권한
> 표현이 달라 그 행렬을 그대로 적용할 수 없다** — 지시는 그대로 두고 이 endpoint의 실제 응답(503 세 종류 ·
> 인증 전 endpoint 404 `topics_disabled` · retry 입력 부재 · `topic_unavailable`과 `unknown_topic`의 body 차이 ·
> 인증/권한 코드 부재 · 스칼라 `topic`)을 사실로 덧붙였다. 함께 D14 항목에 빈 payload 처리의 iOS 이탈을 §2.2가
> 요구하는 대로 기록했고, 코드 세 곳(`TopicSessionCoordinator.kt`·`TopicSilencePolicy.kt`·`TopicSessionCoordinatorTest.kt`)이
> 인용하던 잘못된 좌표 `:889`를 실제 근거인 **D14**로 고쳤다. 범위·D-결정·슬라이스 경계·게이트·DoD·미결정은
> 바꾸지 않았고, 어떤 슬라이스 착수도 열지 않는다. bootstrap의 UID/`userAccessEpoch` fence는 §7 S3의 확정
> 계약이다. 발화 지점과 seam·fence 검사 배선은 이 커밋에서 구현하지 않는다. 이 기록은 계획서·인용 정정만
> 담으며, `evaluateSilence`의 전제 주석 수정과 bootstrap 시험은 후속 작업이다.
>
> ⚠️ **함께 측정된 것: 코드 주석의 이 문서 줄-인용은 이미 계통적으로 낡았다.** 이 기록을 쓰기 전 상태
> (Android `6895e64`의 문서)로 표본 대조한 결과 `:142`는 빈 줄, `:191`은 히스토리 표, `:813`은 FCM 콜백
> 문단이었다 — 어느 것도 인용한 코드가 주장하는 내용이 아니다. `app/src`에 이런 인용이 30곳 이상 있고, 원인은
> 이 기록이 아니라 동결 후 누적된 삽입이다(이 기록도 문서를 밀어 그 30곳을 한 번 더 어긋나게 한다).
> **줄 번호 대신 D-번호·§ 절 이름 같은 안정 식별자로 인용할 것** — 이 기록에서 숫자를 쓰지 않는 이유이기도
> 하다. 이번에 고친 세 곳은 그렇게 바꿨고, 나머지 일괄 정리는 별도 슬라이스로 둔다.
>
> **동결 후 5번 명시적 개정 기록(Claude·Codex 이중 합의, 사용자 위임 2026-09-08).** §7 S3는 FX·tether·dxy
> REST bootstrap의 **발화 시점을 적지 않았다**(적혀 있던 유일한 bootstrap trigger는 S6의 `krx_visible`
> flip뿐이다). L-3c 구현을 위해 그것을 **"유효 grant 획득당 1회, `desired` 전량"**으로 확정한다.
> 세션이 소켓을 열 수 있게 되는 전이 — `Access`와 `Online` 두 분기 — 에서 한 번 발화하고, 같은 grant를
> 두 번 묻지 않도록 grant 카운터로 잠근다. 재연결·foreground 복귀는 발화가 아니다.
>
> **S1의 cold-start 요청 예산과의 관계를 명시한다.** S1은 "인증·entitlement → 현재 탭 → 나머지 탭 →
> 알림 → 히스토리 순 지연, single-flight, 비활성 탭 lazy"를 요구한다.
> 이 coordinator에는 탭 입력이나 탭별 발급 제어가 없다. 현재 UI는 DXY를 USD 탭에서 사용한다.
> 이번 단계는 `desired` 전량의 논리 호출을 한 번에 시작하며, 이것만으로 S1 충족을 보장하지 않는다.
> S1의 요청 순서·single-flight·비활성 탭 lazy와 실제 요청 예산을 충족할 발급 제어는 L-4의 필수 항목이며,
> 이를 구현·검증하기 전 런타임에 연결하지 않는다. 함께 기록할 두 가지: (1) 논리 호출 수는 `desired` 크기(현재 5)이고
> 401 replay가 하나를 둘로 만들 수 있어 HTTP 송신 수와 같지 않다, (2) **요청 패턴을 자격의 함수로 만들지
> 않는다** — 가진 capability에 따라 묻는 topic 수를 줄이면 트래픽 모양 자체가 그 사용자의 entitlement에
> 대한 진술이 된다. 실제 동시 요청이 nginx 상한에 부딪히는지는 **측정하지 않았다**(production 호출자가
> 아직 없다).
>
> **1번이 아니라 2번으로 기록하는 이유.** 발화 시점은 문서가 침묵한 항목이고, 침묵을 메우는 것이
> 구현 세부인지 미결정 상태의 변경인지 애매하다. 머리말의 "애매하면 2번" 지시를 따른다.
>
> 범위·D-결정·슬라이스 경계·release gate·다른 DoD는 바꾸지 않는다. 이 개정은 어떤 arming·rollout·
> deploy도 열지 않으며, coordinator는 여전히 production에서 생성되지 않는다.
>
> **동결 후 6번 명시적 개정 기록(사용자 GO 2026-09-13, Claude·Codex 검토).** D23 `SignedOut` 행("Firebase UID
> 없음 → epoch를 먼저 rotate·persist한 뒤 purge")과 O5 회수 범위의 "앱 재시작은 … 명시적 거부 없이 보존 namespace를
> purge하지 않는다"가 **UID 없이 시작한 cold start**에서 서로 다르게 읽혔다. 같은 문단이 정리 사유로 드는 "UID 변경"으로
> 디스크의 이전 owner → 시작 시 UID 없음을 읽을 수도 있어 해석이 셋이었다. 또 로그아웃한 적이 없을 수도 있는
> 사용자(Firebase 복원 오류)의 cache namespace를 버리기로 **정하는** 제품 결정이므로 2번으로 기록한다.
>
> **확정한 것.** (1) cold start의 첫 신원 관측이 UID 없음이면, 디스크에 이전 owner가 남아 있어도 시작 신원과의
> 연속성이 확인되지 않은 것으로 보고 D23 `SignedOut` 행을 그 시작에서 적용한다 — 로그아웃이 있었다고 판정하는
> 것이 아니다. (2) owner가 없어도 보호 자료 marker(`mayContain*Data`)가 서 있으면 owner 불명으로 같은 rotate를 한다.
> (3) owner도 marker도 없으면 추가 rotate는 하지 않지만 이미 기록된 pendingPurge는 평소대로 재개한다.
> (4) 저장된 사용자가 같은 UID로 복원된 재시작은 namespace를 보존하되, 그 UID의 로그아웃 의도가 기록돼 있으면
> 그 정산이 먼저다. (5) 사용자 원본 preference(I4 uid scope)는 보존한다.
>
> **감수하는 비용.** Firebase 복원 오류·중단된 로그인 복구에서도 cache를 다시 받고 그동안 오프라인 연속성을
> 잃는다. 누출이 아니라 비용이다. 이 결정은 Firebase Auth가 저장된 사용자를 생성자에서 동기 복원한다는 가정
> (firebase-auth 24.0.1을 `javap`로 확인)에 기대므로 Firebase BoM을 올릴 때 다시 확인한다.
>
> **이 개정이 충족을 뜻하지 않는 것.** rotate와 pendingPurge 기록은 **실제 디스크 삭제가 아니다** — purger는 여전히
> `Deferred`를 돌려 journal을 남기므로 3번 기록의 S1 purge 미충족은 그대로다. 바꾼 곳은 D23 상태 전이 표의
> `SignedOut` 행과 O5 회수 범위 문단 두 곳이다. 범위·다른 D-결정·슬라이스 경계·release gate·다른 DoD는 바꾸지 않았고,
> 어떤 arming·rollout·deploy도 열지 않는다.
>
> **동결 후 7번 명시적 개정 기록(사용자 GO 2026-09-13, Claude·Codex 검토).** iOS 1일 그래프 음영 결함 조사와 확정 수정
> 계획(ios `89e866d`의 `GRAPH_LIVE_BAND_DECISIONS.md`·`GRAPH_LIVE_BAND_IMPLEMENTATION_PLAN.md`)을 Android 계획에 반영한다.
> 기존 §7 S4 1d live-tail 계약은 봉 배정 시각, 타이머와 관측의 분리, 복구 완료 판정을 충분히 명시하지 않아 동결 기준
> iOS 코드(`a36682f`)의 확인된 결함을 복제할 여지가 있었고, §7 S3에는 표시 병합(strictly-newer)이 버리는 재관측·역순
> 입력을 그래프로 넘기는 계약이 없었다. 기준은 수정된 iOS 코드가 아니라 **확정 동작 명세와 합성 입력**이다(iOS 수정
> 구현은 아직 없다). §2.2의 "확인된 결함은 의도적 divergence로 기록"에 따른다.
>
> **확정한 것(2번).** (1) S3: 표시 병합은 유지하고, 기존 권한·세션 검사와 `RateSanity`를 통과한 같은 entry에서 원 시각
> 관측과 연속성 사건을 coordinator 직렬 scope의 상태 전이 순서로 인계한다. 어댑터는 전달 topic이 아니라 source·asset
> 의미로 고른다. KRX는 S6. (2) S4 1d live-tail 재작성: 서버 시각 봉 배정, 타이머의 관측 합성 금지, 서버 범위·앱 관측 분리
> 보관과 반복 seed 합집합, 닫힌 봉 재오염 금지, 봉별 복구 필요 상태·복구 세대, 보존·폐기 규칙(명시적 철회의 저장 실패·
> 미확정은 일시 공백이 아니라 봉인), 기록기 수명·공유 버전·소비자별 접근 검사, 장기 끝점 tip, DXY tip. close는 검증 관측 중
> 관측 시각이 가장 늦은 가격이고 없으면 seed close다 — seed에는 가격 시각이 없으므로 이것이 seed보다 실제로 최신인
> 가격임을 보증하지 않는다는 한계를 받아들인다. (3) S4 disk에는 서버 유래 자료만 두고 관측·복구 상태는 세션 메모리에
> 둔다. last-known 복원 seed는 관측이 아니다. (4) S4·S5·S6 DoD에 합성 입력의 슬라이스별 적용을 넣는다.
>
> **유지한 것.** 600초 정렬, 현재 봉 seed fold 조건, high/low 합집합, 25시간 prune, 350ms publish·off-screen, freshness
> 600/1200 값, rollover 10초 tick, foreground ≥60초·30초 cooldown·첫 연결 제외, D14 배달·watchdog, D15, bootstrap 적용 전 검사,
> topic last-known 계약 본문, graph disk key·KRX cache 분리, catalog 규칙, single-flight.
>
> **1번 정정(의미 불변, 이 개정에 함께 싣되 구분).** S4 "25시간(+1h 여유)"을 "24시간 창 + 1시간 여유(총 25시간)"로 —
> 26시간으로도 읽혔고 iOS 코드(`start - 25*3600`)와 같은 값이다. `_bucket_align`이 계약 문서가 아니라 서버 코드 정의임을
> 명기. S5 성능 경로의 `MainScreen`(호출처 0)을 `RootScreen` 진입의 premium 목적지로 정정 — 측정 여정과 gate는 그대로다.
> S1 `UserScopePurger` 대상 "전체 domain/user data"에 세션 메모리 그래프 관측 기록기·복구 요청을 예시로 명기.
>
> **이 개정이 승인하지 않는 것.** 문서 개정이며 구현·배선 승인이 아니다. 선행조건과 시점: **관측 연결 구현 전** L-4d 권위
> 토큰·거부 결속, L-4c ACK 적용 경계, L-4f bootstrap 발급 제어의 최종 구현 대조(관측 채택이 입력 허용 조건에 닿는다) /
> **해당 어댑터 구현 전** 소스별 시각 의미·legacy/fallback의 fixture 확인(거래소별 원천과 전체 fallback, KRX fallback,
> Tether 경유 FX의 전 경로 동등성은 확인 필요) / **runtime 배선 전** S1 잔여(명시적 철회 저장 실패의 봉인·재승인·정리
> 재개 계약), L-4e grant 전달·재개와 live 접근권한 철회 검증 대조, 실제 purger 설계. 관측·복구·보관·폐기 책임은
> topic last-known 저장소와 실제 purger 설계를 확정하기 전에 이 계약으로 맞춘다. 서버 계약·기록 유무 필드, 음영 모양,
> KRX 관측 소비 시점(S6)은 바꾸지 않는다. 범위·다른 D-결정·release gate를 바꾸지 않고 어떤 arming·rollout·deploy도 열지 않는다.
>
> **동결 후 8번 비의미 상태 명확화 기록(2026-09-13, Claude·Codex 검토).** 7번 기록이 runtime 배선 전 선행조건으로 둔
> "S1 잔여(명시적 철회 저장 실패의 봉인·재승인·정리 재개 계약)"의 진행을 land와 미충족으로 나눠 적는다. **land는 선행조건
> 충족이 아니다.**
> (1) S1r-1 `727dff7`: 쓰기가 실패하거나 취소된 뒤 access epoch 되읽기가 저장되지 않은 레코드를 착지로 받아들이지 않게
> 저장소 어댑터에서 막았다. DataStore 1.1.7은 rename 전에 메모리 사본을 바꾸므로, 그 지점에서 실패하면 되읽기가 디스크에
> 없는 값을 돌려줄 수 있다(실패 지점을 주입한 JVM 시험으로 확인). 기존 신원 복구의 되읽기에도 적용된다.
> (2) S1r-2b: 검증된 명시적 손실의 회전 저장이 실패하거나 미확정이면 예외로 내보내지 않고 손실을 발행·봉인한다. 손실 복구가
> 프로세스 안에서 회전 재시도, 인계 기록이 없는 대상의 journal 복원, `Failed`·예외로 끝난 정리의 재시도를 맡는다. 회전 시도가
> 던진 뒤나 신원 전이가 대상을 은퇴시킨 뒤의 정리도 여기에 포함된다. `Deferred`만 남으면 손실 복구는 정리 재시도를
> 예약하지 않는다. 다른 항목·축의 실패로 회차가 재개되거나 외부 재개 계기가 오면 journal 전체를 다시 시도하므로, 이미
> `Deferred`를 반환한 항목·축도 다시 호출될 수 있다. 봉인 해소 뒤
> 재승인은 해당 binding에 축별 최소 intent를 **예약**할 뿐, 재확인 요구의 지속 소유와 실제 재조회 실행은 보장하지 않는다.
> (3) **미충족으로 남는 것**: S1r-2a(single-flight·예약 교체·취소·stale 폐기에도 재확인 요구를 보존) / S1r-2c(레코드를 읽지
> 못한 손실 응답 — 대기 중 권한을 어떻게 둘지는 정책 선택이라 명시적 개정 대상) / 봉인의 process death 지속(§7 S1 DoD의
> "명시적 거부 시 process-death 첫 protected use 전 journal materialize+purge"를 저장 실패 경로에서는 충족하지 못한다) /
> 레코드 필드가 불완전해 epoch 없이 할당된 경우의 null 대상 봉인 종료 규칙 / 실제 purger.
> (4) 사실 정정: 3번 기록의 `PremiumAccessCoordinator.kt:18-27` 좌표는 코드 이동으로 PushDelete 유예 사유가 아닌 곳을
> 가리키고 있어 "클래스 KDoc"으로 바꿨다.
> 이 기록은 7번의 선행조건을 완화하지 않는다. 범위·D-결정·슬라이스 경계·게이트·DoD는 그대로이고 어떤 arming·rollout·deploy도
> 열지 않는다.
>
> **동결 후 9번 비의미 상태 명확화 기록(2026-09-14, Claude·Codex 검토).** 8번 (3)이 미충족으로 적은 S1r-2a 구현을 이번 변경에 포함한다.
> **이 구현은 선행조건 전체의 충족 선언이 아니다.** 재확인 요구(reducer의 재확인, 보류 답의 재시도, S1r-2b 손실 재승인, floor에 막힌 호출)를
> 조회·타이머의 수명과 분리해 binding별로 보존한다. 요구보다 뒤에 시작한 같은 binding의 같거나 더 센 조회가 요구 축을 충족하는 정착 답으로
> 결정됐을 때 요구를 끝낸다. FP single-flight 반환·stale 폐기·예약 교체·AUTHENTICATION 답·topic 거부 자체로는 요구가 사라지지 않는다(프로세스 안).
> 인증 정지·재개는 마지막 상태 사건 순서보다 늦게 시작해 검증·결정된 답에만 반영한다. AUTHENTICATION 결정 답은 새 자동 재조회를 멈추고,
> AUTHENTICATION 이외의 결정 답은 재개한다. admission·binding·generation 검사를 통과한 CALLER는 실제 fetch 여부와 무관하게
> floor 검사 전에 재개 순서를 기록한다. 정지 시 이미 무장돼 남아 있는 타이머는 한 번 실행될 수 있다.
> 8번 (3)의 null 대상 봉인 종료 규칙 미충족 표기는 정정한다. S1r-2b의 `LossSealLedger.observe`는 조건을 만족하는 신원 은퇴의 착지로,
> `releaseByRotation`은 조건을 만족하며 정상 반환한 회전의 증거로 null 대상 봉인을 해제한다. 단순 epoch 할당은 명시적 null 대상 봉인의
> 해제 근거가 아니다. 현재 레코드의 epoch 누락에 따른 접근 차단은 이 명시적 봉인과 별도로 판정한다.
> 할당만 일어나고 덮는 journal 증거가 없으면 그 null 대상 봉인은 프로세스 안에서 유지된다(재시작 시 메모리와 함께 사라진다).
> **미충족으로 남는 것**: 같은 binding에서 신원 사건 없이 credential만 회복될 때의 자동 재개(재개 신호가 없다) / S1r-2c /
> 봉인과 재확인 요구의 process death 지속 / 실제 purger.
> 이 기록은 7번의 선행조건을 완화하지 않는다. 범위·D-결정·슬라이스 경계·게이트·DoD는 그대로이고 어떤 arming·rollout·deploy도
> 열지 않는다.
>
> **동결 후 10번 명시적 개정 기록(사용자 P4 GO 2026-09-14, Claude·Codex 설계 합의).** §7 S4의 명시적 철회 봉인 계약이 정하지 않은, 결정용 레코드 읽기 실패로 응답의 현재 신원·namespace·세대에 대한 유효성을 확인할 수 없는 경우를 보완한다(S1r-2c).
> 이 경우 권위 상태를 보존하고 해당 범위의 접근만 임시 보류한다(P4). 레코드 없이 확인된 stale은 보류 없이 버리고, identity 확인 불가를 다른 세션으로 간주하지 않는다.
> premium 후보는 USER·CAPABILITY, KRX 후보는 CAPABILITY만 보류한다. 보류 자체로 권위 손실·epoch 회전·purge를 합성하지 않으며 무료 snapshot과 기존 비-grant 상태의 최소 접근을 유지한다.
> 해당 범위의 protected read/render·관측 채택·신규 요청·재시도·지연 완료 적용은 현재 유효 접근으로 차단해야 한다. Root와 push 등록을 포함한 소비처에 적용하며, 이 문구는 아직 없는 topic/KRX/그래프 runtime 배선의 완료를 뜻하지 않는다.
> 보류를 해결하는 레코드 읽기·identity 재검증·권한 재확인과 이미 필요한 정리는 차단하지 않는다. 기존 D를 보존하고 후보 응답의 새 서버 하한도 기록하되, 보류 생성만으로 새 D를 만들지 않는다. 일정은 기존 admission·AUTH·in-flight·floor 규칙에 따라 기다리거나 재무장될 수 있다.
> LossRecovery와 별도인 단일 CandidateRecovery가 후보별 최신 레코드로 재검증한다. 유효한 후보는 기존 손실 발행·봉인·회전·미완료 정리의 인계 후 보류를 해제하며, 인계를 실제 purge 완료로 보고하지 않는다. stale이면 해당 후보의 보류만 해제한다. binding 종료와 취소에도 옛 grant의 중간 발행이나 후보 정리 누락이 없어야 한다.
> 보류의 process death 지속은 미충족이다. 이 개정은 위 미정의 경우를 보완하며 다른 D-결정·슬라이스 경계·게이트를 바꾸지 않는다. 어떤 arming·rollout·deploy도 열지 않는다.
> 이번 변경에 이 계약의 구현을 포함한다. 손실 후보가 아닌 답의 결정용 읽기 실패, 조회 전 읽기 실패, `topicGrant()` 읽기 실패는 이 계약 밖이며 예외 전파를 그대로 둔다.
>
> **동결 후 11번 명시적 개정 기록(사용자 GO 2026-09-14, Claude·Codex 설계 합의).** §7 S1 cold-start 요청 예산의 "비활성 탭 lazy"를 REST topic bootstrap에 적용하는 범위와, 탭 미확정 시 대기·복원 실패 시 기본 탭 정책을 확정한다(L-4f). 동결 후 5번의 grant당 자동 계획 1회·desired 전량은 유지한다.
> topic bootstrap은 **전량 지연 발급**한다. 현재 탭에 필요한 topic을 먼저 발급하고, 나머지 desired 시세 topic은 간격을 두고 미리 발급한다. 현재 탭에 필요한 topic은 그 탭의 시세 행과 그래프 live 입력을 포함하며, `dxy:spot`은 달러·테더 탭 양쪽에 속한다. lazy는 S1 cold-start에서 비활성 탭의 Graph 조회에 적용하며, 해당 조회는 그 탭에서 필요해질 때 시작한다. 다른 REST family의 발급 정책과 S4의 세션 관측·기록기 수명은 변경하지 않는다. "전량"은 desired 시세 topic이며 모든 탭의 그래프가 아니다.
> 현재 탭이 확정되기 전에는 bootstrap을 발급하지 않는다. 최초 확정은 기기에 저장된 마지막 탭의 복원이며, 저장값이 없거나 알 수 없는 값이거나 읽기에 실패하면 달러로 확정한다. 이후에는 유효한 현재 사용자의 탭 선택을 반영한다. 뉴스 선택은 확정 상태이고 미확정과 구분한다. 계정이 바뀐 뒤 도착한 이전 계정의 복원 결과는 적용하지 않는다.
> 발급 간격은 논리 호출 시작을 조절할 뿐이며 토큰 대기·401 replay·이전 grant의 진행 중 요청 때문에 실제 HTTP 소비율이나 동시성 상한을 보장하지 않는다. S1 합산 요청 예산의 검증은 별도이며 동결 후 5번의 "구현·검증 전 런타임 연결 금지"를 유지한다. 이 방식은 논리 호출의 시작 집중을 조절하지만 총 요청 수를 줄이지 않으며, 응답 실패·지연 때문에 탭 이동 시 데이터 존재를 보장하지 않는다. 이 기록은 실제 focus 제공자 구현·배선이나 S1 합산 예산 검증의 완료 선언이 아니다.
> 이 개정은 위 적용 범위를 확정하며 다른 D-결정·슬라이스 경계·게이트·DoD를 바꾸지 않는다. 어떤 arming·rollout·deploy도 열지 않는다.
> 이번 변경에 이 계약의 coordinator 쪽 구현(탭 입력의 신원 대조, grant당 발급 계획, 순서·간격·floor 읽기, 같은 grant 안의 요청 합류)을 포함한다. 탭을 복원해 넘기는 제공자와 런타임 배선은 포함하지 않는다.
>
> **동결 후 12번 명시적 개정 기록(사용자 GO 2026-09-14, Claude·Codex 설계 합의).** runtime 배선 전 선행조건인 L-4e(topic grant 전달·재개와 live 접근권한 철회 검증)에서 기존 계약이 정하지 않았거나 해석이 갈리는 네 가지를 확정한다.
> (1) **차단의 적용 시점**: 10번(239)의 "현재 유효 접근으로 차단"은 사용 직전 검사 시점에 판정한다. 검사와 사용이 suspension·enqueue·지연 callback 없이 이어지는 한 구간 안에서 무효화 전에 통과한 검사는 그 사용 하나를 허용한다. 구간을 넘는 사용(송신 뒤 답 적용, 지연 continuation, protected read/render)은 각자 다시 검사한다. 무효화 뒤 새로 시작한 검사는 보호된 사용 0이다.
> (2) **인증 실패로 끝난 topic 명령의 재개**: 현재 binding·grant에서 인증 때문에 종료한 topic 명령은, S1 인증 계층이 검증한 credential 회복 전이 1건당 새 명령 예산을 한 번 연다. 같은 회복의 중복 통지는 소비하지 않고, premium 거부·신원 은퇴 잠금과 다른 terminal 거부를 해제하지 않으며, 연결·control lane·in-flight·floor 규칙과 D3 재연결 예산을 따른다. 회복 전이 신호는 9번의 미충족 항목(credential만 회복될 때의 자동 재개)으로 S1이 소유하며, 그 신호가 없으면 이 재개도 일어나지 않는다. iOS v2.0.0은 이 계기로 명령을 재개하지 않으며, 이 차이는 의도적 개선이다.
> (3) **임시 보류 해제 뒤 bootstrap**: context가 유지된 임시 보류(10번의 판정 불가 보류 등)가 풀리면 11번의 grant당 계획을 이어 미발급분만 발급한다. 보류 때문에 적용하지 못한 기발급 요청은 자동 재요청하지 않으며, 간격·floor·소비 기록을 유지한다. context가 바뀐 복구는 새 grant 경로를 따른다.
> (4) **반복 재승인의 예산**: 서버 거부 뒤 fresh ACTIVE에 따른 topic grant 재발급(D23의 거부 latch 해제 구현)으로 새 fence가 생긴 경우, 같은 binding의 재승인 회복과 자동 재연결은 D3 예산(5회, 2s×n ±20%)을 공유한다. token 교체·ACTIVE 답·단순 보류 해제는 예산을 초기화하지 않고, 초기화는 조건을 충족한 foreground·online 복귀와 같은 열린 연결의 30초 안정만 따른다. 이 제한은 WS 연결과 그 회복에 따른 자동 bootstrap에 함께 적용하며, 재승인 뒤 첫 bootstrap은 직전 발급 간격과 서버 floor를 따른다. 일반 context 변경의 새 grant는 기존 첫 묶음 규칙을 유지한다. 보류 해소·거부 전달·floor 기록 같은 제어 흐름은 막지 않는다.
> 이 기록은 L-4e 설계 합의이며 구현·배선 완료나 S1 합산 요청 예산 검증의 완료가 아니다. 7번의 runtime 배선 전 선행조건과 5번의 "구현·검증 전 런타임 연결 금지"를 유지한다. 다른 D-결정·슬라이스 경계·게이트·DoD를 바꾸지 않으며 어떤 arming·rollout·deploy도 열지 않는다.
>
> **동결 후 13번 — (A) 비의미 상태 명확화 기록(2026-09-16, Claude·Codex 검토)과 (B) 관측 계기 결정(사용자 GO 2026-09-16).** 성격이 다르므로 나눠 적는다.
> **(A) 사실 갱신 [1형].** 12번이 확정한 L-4e의 구현 조각이 모두 land했다 — E1 `3e0b387` / E2a-1 `8a15abf` / E2a-2 `32e4f4c` / E2b `4c78b13` / E3 `c0b12c3` / E4a `6d34f26` / E4b `c4035d7` / E5 `dfe6556` / E6a `0e4c90a` / E6b `f2d0817`, 그리고 12번 (2)가 전제한 회복 신호는 S1 쪽 `fdecc53`이다.
> 대응은 (1)=E1·E2a, (2)=`fdecc53`·E6a·E6b, (3)=E2b·E3, (4)=E4a·E4b·E5이다. 각 조각은 시험·변이 배터리·CI·commit/push 이중 합의를 거쳤고 증거는 `/Users/jay/logs/fxi-android-evidence/`에 있다.
> 9번이 미충족으로 적은 "같은 binding에서 신원 사건 없이 credential만 회복될 때의 자동 재개(재개 신호가 없다)"는 사실이 달라졌으므로 정정한다. 신호는 `fdecc53`로 존재하고, 발급자 쪽 재개는 운영에 배선돼 있다(`FXiApplication`이 `AuthAccessBinder.start()`를 부르고, binder가 회복 스트림을 구독해 발급자에 넘긴다). topic 명령 재개는 E6a·E6b로 구현했으나 세션을 만드는 production 코드가 없어 배선 전이다.
> 발견 계기는 S1 설계 §2.3의 (가) 수동 관측이므로, 앱의 다른 인증 요청이 모두 멈추면 회복을 발견하지 못할 수 있다. 조각 land를 "모든 상황의 자동 회복"으로 읽지 않는다.
> **이번 갱신과 관련해 미충족으로 남는 것**: 실제 purger / 봉인·재확인 요구·손실 후보 보류의 process death 지속 / S1 합산 요청 예산 검증 / topic runtime 통합(발급자 어댑터·전달자·세션의 생성·수명·연결, 세션의 회복 구독, 마지막 탭 복원·현재 탭 focus 제공자의 구현·연결). 이미 배선된 S1 발급자 회복 경로와 구분한다. 이 네 범주는 계획 전체의 잔여 목록이 아니며, 7번의 선행조건과 5번의 "구현·검증 전 런타임 연결 금지"는 그대로다.
> (A)는 사실 정정·상태 명확화이며 범위·D-결정·게이트·DoD를 바꾸지 않는다. REST bootstrap은 L-4f coordinator 조각의 land와 미배선 상태를 확인했으며 전체 완료를 뜻하지 않는다. 머리말의 그 밖의 기존 상태·잔여 항목(S3의 k-2 lease·k-3 D14 침묵·topic last-known disk·FX cutover 포함)과 각 슬라이스의 전체 DoD는 이번에 재확인하지 않았다. 최종 보정 날짜는 문서 수정일이며 전체 구현 상태의 재검증일이 아니다.
> **(B) 관측 계기 결정 [2형, 사용자 GO 2026-09-16].** S1 설계 §2.3의 관측 계기는 (가) 수동 관측만 채택하고, (나) Firebase 토큰 리스너 기반 자동 획득은 넣지 않는다. 회복 관측만을 위한 추가 credential 획득은 0으로 유지한다.
> 이 결정은 위 (A)의 발견 한계를 없애지 않으며, 미결정으로 남아 있던 항목을 닫을 뿐이다. 실제 앱 검증에서 멈춘 상태를 어떻게 벗어나는지 관찰한 뒤 필요하면 다시 판단한다. 이 결정도 운영 배선·arming·rollout·deploy를 열지 않는다.
>
> **동결 후 14번 명시적 개정 기록(2026-09-16, 사용자 결정 위임에 따른 Claude·Codex 설계 합의).** §7 S1의 clean cold start와 동결 후 8·9·10번의 제어 상태 복구 계약을 다음과 같이 보완한다.
> 손실 응답을 받을 수 있는 요청·관측 수명과 protected 사용은 대상 owner·epoch·축·session id의 선행 복구 의도가 저장됐음을 확인한 뒤 연다. 새 owner 또는 새 epoch의 수명은 그 대상을 덮는 의도를 별도로 확보한다.
> 검증된 손실과 P4 후보는 저장 시도 전에 해당 접근을 메모리에서 닫는다. 저장 실패·취소·미확정으로 차단을 해제하지 않는다. 관련 in-flight 종료·접근 닫힘·제어 의무 정산의 저장을 확인한 뒤에만 선행 의도를 해제한다.
> 다음 프로세스에서 미정산 선행 의도가 발견되면 그 대상의 clean continuity를 인정하지 않는다. 대상이 현재 owner·해당 epoch와 일치할 때 필요한 축을 새 UUID와 purge journal로 원자적으로 은퇴시킨다. 이미 은퇴했다면 필요한 journal의 인계·완료를 확인하며 현재의 다른 namespace를 다시 회전시키지 않는다. null-target 봉인은 기존 정산 증거 규칙을 유지한다.
> 해당 protected 입장은 필요한 실제 purge 완료와 새 서버 승인 뒤에만 연다. 복구용 레코드 읽기·신원 재검증·권한 재확인은 기존 admission·AUTH·floor 규칙으로 허용한다. DeletionPending의 우선 차단과 무료 경로의 기존 신원 조건은 유지한다.
> 이 은퇴는 미정산 재시작의 정리 정책이다. 서버의 명시적 거부를 합성하지 않고, 같은 프로세스의 P4 보류만으로 회전·purge하지 않는 10번 계약도 유지한다. 옛 runtime grant와 후보 응답을 새 세션의 권위로 복원하지 않는다.
> 실행 중이던 예약 task와 process-local binding은 복원하지 않는다. 저장된 재확인 의무와 floor는 새 binding의 제어 조회에 인계한다. 저장되지 못한 응답 세부·새 floor의 복원은 보장하지 않는다.
> 미정산 종료에서는 same-UID여도 protected cache 연속성을 잃을 수 있다는 비용을 선택한다. 원본 선호 보존, §9.1의 cutover 소유, 13번의 수동 회복 관측 결정은 유지한다.
> 이 기록은 설계 결정이며 구현·배선·실제 purger 또는 process-death DoD의 충족 선언이 아니다. 기존 runtime 연결·arming·rollout·deploy 게이트를 유지한다.
>
> **동결 후 15번 비의미 정합 보정 기록(2026-09-17, Claude·Codex 검토).** 14번이 바꾼 규범을 같은 규칙이 적힌 다른 자리에 연결하고, 14번 기록이 빠뜨린 대상·근거를 여기서 정정한다. 9번을 13번이 정정한 방식과 같게 14번 기록 본문은 고치지 않는다.
> (A) 14번의 개정 대상 선언은 "§7 S1의 clean cold start와 동결 후 8·9·10번"만 들었지만 같은 결정이 **O5 회수 범위 문단**과 §3 불변식 I4·D23의 cold start 서술에도 미친다. 특히 O5는 "명시적 거부 없이 보존 namespace를 purge하지 않는다"를 보장으로 두고 예외를 로그아웃 의도 하나로만 열어 두었으므로, 미정산 선행 복구 의도가 있는 재시작에서 14번과 지시가 갈렸다. I4·D23은 이미 `clean cold start`로 한정돼 있어 충돌이 아니라 예외 연결 누락이다. 세 자리에 그 예외를 적는다. 바뀐 규범 자체는 14번의 것이고 여기서 새로 정하지 않는다.
> (B) 14번의 승인 근거는 2026-09-16 사용자 위임(결정할 일은 Codex와 상의해 정하고 계속 진행)이다. 다른 개정 기록처럼 위임 시점을 남긴다.
> (C) 현재 `UnimplementedScopePurger`는 `Deferred`를 돌려주고 실제 purge를 하지 않으므로, 필요한 purge가 남은 미정산 재시작의 protected 입장은 이 stub 아래에서 열리지 않는다. 8번이 적은 대로 다른 항목·축의 실패나 외부 재개 계기로 다시 호출될 수는 있으나, 재호출이 실제 purge 완료를 대신하지는 않는다. 활성화 순서는 동결 후 17번을 따른다 — P1·P2는 production 비활성으로 구현·검증하고, R4 준비와 S3·S4·S7 소비자 cutover·대상별 migration 증거, S10의 news 확인·삭제 phase/허가 생산자 준비, 적용 가능한 모든 USER 의무와 인계 정산 경로 및 기존 사용자 업그레이드·중단·재시작·fresh 승인 시험을 P3-i 선행조건으로 닫는다. 그 뒤 실제 adapter를 쓰는 첫 protected use 차단을 검증하고 저장·복원·purger를 함께 활성화한다. 미전환 대상과 상위 선행조건은 완료로 보고하지 않으며 §9.1의 cutover 소유를 유지한다.
> (D) 저장된 재확인 의무·floor의 인계는 목표 계약이고 process death 지속은 여전히 미충족이다. 저장 항목·키 형식·재시작의 floor 해석은 같은 설계 §7·§7.1을 따르며, 그 저장·복구 모델의 구현·시험은 §9의 P2다. 여기서 새 저장 형식을 정하지 않는다.
> **유형 판정**: 1형으로 기록한다 — 규범을 바꾼 것은 14번이고 여기서는 그 결정이 이미 미치는 자리에 문장을 맞출 뿐이며, 범위·D-결정·슬라이스 경계·release gate·DoD를 바꾸지 않는다. 다만 머리말의 "애매하면 2번" 규칙을 의식해 밝혀 둔다 — 이 보정을 2형으로 읽더라도 14번을 연 같은 위임이 그대로 적용되고 새로 더해지는 제약은 없다. 이 기록도 구현·배선·arming·rollout·deploy를 열지 않는다.
>
> **동결 후 16번 명시적 개정 기록(2026-09-30, 사용자 결정 위임에 따른 Claude·Codex 설계 합의).** 제어 레코드의 일곱 키가 모두 없는 상태로 시작한 경우의 이행을 정한다.
> 일곱 제어 키가 모두 없는 snapshot은 첫 설치·v1 legacy·파일 소실·손상 대체를 구분할 수 없다. 이 상태를 clean 정산 증거로 쓰지 않고, schema 2 의 빈 상태로 자동 승격하지 않는다. 키 부재·빈 guard·기존 owner/epoch/journal 은 어느 것도 clean continuity 의 증거가 아니다.
> 이 상태는 protected 입장을 닫은 채 명시적 복구 이행으로만 초기화한다. marker 값과 관계없이 USER·CAPABILITY 두 축의 현재 namespace를 대상으로 삼고, 두 epoch에 새 UUID를 발급한다. 옛 owner·epoch가 없으면 없는 값을 새 UID나 새 epoch로 메우지 않고 불명 대상으로 journal에 남긴다. KRX 자료만 표시된 경우에도 이 모호한 시작의 은퇴는 두 축에 적용하며, 일반 KRX-only 철회 규칙을 바꾸지 않는다.
> 복구 이행은 새 UUID, 필요한 두 축의 purge journal 의무, schema 2와 여섯 빈 제어 배열을 **같은 원자적 레코드 편집**에서 저장한다. 기존 journal 문자열·항목 순서는 그대로 보존하고, 해석 가능한 기존 의무가 동일한 옛 namespace·축을 이미 덮으면 그 의무를 중복 추가하지 않는다. 저장 성공·read-back이 확인되지 않으면 protected 입장은 닫힌 채로 둔다. 기존 journal 키가 잘못된 타입이거나 안전하게 인계할 수 없으면 자동 이행하지 않는다.
> 복구 사유만으로 기존 owner를 바꾸지 않는다. 다만 첫 신원 관측이 UID 없음인 경우의 D23 SignedOut, UID 변경, 기록된 로그아웃 의도와 DeletionPending의 기존 우선순위를 적용한다. 신원 teardown과 복구 은퇴가 같은 옛 namespace에 겹치면 한 번만 회전·journal하고, 다른 owner의 옛 자료를 새 UID에 귀속시키지 않는다. schema 없이 제어 payload가 하나라도 있거나 제어 키의 타입·schema가 잘못된 레코드는 손상으로 두고 이 이행을 적용하지 않는다.
> 은퇴 범위는 권한 파생 자료(I4 의 epoch namespace)뿐이다. UID 원본 선호는 은퇴·삭제 대상이 아니며, 계정삭제 원인이 아닌 이 은퇴가 UID 원본 선호 삭제를 허용하지 않는다. 첫 설치도 예외로 '깨끗함'을 추정하지 않는다 — 은퇴할 파생 자료가 없을 뿐 같은 계약을 따른다.
> 해당 protected 입장은 필요한 실제 purge와 journal 정산 완료, 새 서버 승인 뒤에만 연다(14번과 같다). UID 없는 시작은 D23 SignedOut의 Login only, DeletionPending은 기존 우선 차단을 따른다. 복구 레코드 읽기·신원 재검증·권한 재확인은 기존 admission·AUTH·floor 규칙으로 허용한다.
> **O5 회수 범위와의 관계.** O5 문단의 "명시적 거부 없이 보존 namespace를 purge하지 않는다"에 대한 좁은 예외는 일곱 제어 키가 모두 없는 모호한 시작의 복구 은퇴뿐이다. 서버 거부·로그아웃·계정삭제를 합성하지 않고, 원인을 증명할 수 없는 파생 자료 의무는 §3.1의 UNKNOWN으로 다룬다. 정상 제어 레코드와 정산된 의무를 가진 same-UID clean cold start의 보존 계약, UID 원본 선호 보존, §9.1의 cutover 소유는 유지한다.
> 이 기록은 설계 결정이며 구현·배선·실제 purger·process-death DoD 의 충족 선언이 아니다. 시험용 전이는 P2, 실제 writer·purger·admission 연결은 P3 이다. 기존 runtime 연결·arming·rollout·deploy 게이트를 유지한다.
> **유형 판정:** 2형 명시적 개정이다. O5에 새 복구 은퇴 예외를 추가하지만 슬라이스 경계·release gate·DoD를 완화하지 않는다.
>
> **동결 후 17번 명시적 개정 기록(2026-09-30, 사용자 결정 위임에 따른 Claude·Codex 설계 합의).** 16번의 일곱 제어 키 부재 복구 은퇴를 기존 사용자에게 적용할 때의 P3-i 활성화 순서와 완료 판정을 개정한다.
> 16번은 모호한 시작에서 USER·CAPABILITY 두 축을 은퇴시키고 실제 purge와 journal 정산 뒤에만 protected 입장을 열도록 한다. 그러나 현재 USER 대상 판정은 `CUTOVER_OWNED`·`UNDER_REVIEW`·`HANDED_OVER`를 무조건 `OUTSTANDING`으로 남긴다. 소비자 cutover만으로 이 의무가 정산되지는 않는다. 이 상태에서 P3-i의 입장 차단을 활성화하면 일곱 키가 없는 기존 구독자의 protected 입장이 필요한 정산 경로 없이 닫힌 채 남을 수 있다. 키 부재를 clean continuity로 승격하거나 미완료 의무를 완료로 간주해 해결하지 않는다.
> **활성화 순서:** R4의 미배선 last-known·grant/runtime 경계와 기존 사용자 업그레이드 fixture를 준비한다 → S3·S4·S7이 각자 소유한 소비자를 전환하고 §9.1 대상별 migration 증거를 확보한다 → S10의 `news_cache.json` 호환 확인과 삭제 phase·허가 생산자를 준비한다 → manifest에서 해당 원인과 축에 적용되는 모든 USER 의무 및 인계 대상의 정산 경로를 검증한다 → P3-i에서 저장 writer·재시작 복원·실제 purger·protected admission을 함께 활성화한다 → 실제 purger를 포함해 R4·S4·S7·S10의 DoD를 최종 재검증한다. 소유 슬라이스의 삭제·호환 확인과 인계 경로의 완료 증거를 `PurgeDecision`의 대상 판정 및 purge journal 정산에 연결한다. migration journal의 `committed`, 인계 통지 또는 adapter 등록만으로 purge 완료를 기록하지 않는다. `Deferred`·실패·미해석 의무·완료 저장 불확실성은 의무와 입장 차단을 유지한다.
> P3-i 전까지 운영 purger는 placeholder로 유지한다. R4와 S10의 앞 단계는 각각 준비·소비자 전환과 phase·허가 생산자 준비이며, 실제 purge를 요구하는 최종 DoD 완료가 아니다. S3·S4·S7의 각 cutover는 소비자와 로컬 상태를 바꾸므로 그 단계마다 현재 동작 변화·회귀 0을 별도로 검증한다. 앞 단계의 회귀 검증은 실제 purger를 포함한 최종 DoD 검증을 대신하지 않는다.
> **P3-i 활성화 필수 시험:** 실제 구버전 저장소에서 시작해 첫 실행·중단·재시작·fresh 서버 승인까지 검증한다. 일곱 키 부재와 기존 4필드 journal의 원문·순서 보존, 두 축 은퇴의 중복 방지, 대상별 삭제·호환 확인과 인계 정산, UID 원본 선호 보존, 미완료 의무에서 protected 사용 0, 정산 확인 뒤 시작한 fresh 승인에서만 재개방을 입증한다. 첫 설치·UID 없음·UID 변경, 미해석 또는 손상된 제어 상태와 저장 실패도 기존 차단·복구 계약대로 시험한다. 이 시험이나 적용 가능한 USER 의무의 정산 경로가 미충족이면 P3-i를 활성화하지 않는다.
> **유형 판정:** 2형 명시적 개정이다. P3-i의 선행 순서와 R4·S10의 준비/최종 완료 판정을 바꾸기 때문이다. 새 D-결정은 만들지 않고 §9.1의 삭제 소유권, 기존 슬라이스 DoD와 release gate를 완화하지 않는다. 이 기록 자체는 구현·배선·arming·rollout·deploy를 열지 않는다.
>
> **동결 후 18번 명시적 개정 기록(2026-10-07, 사용자 결정 위임에 따른 Claude·Codex 설계 합의).** 그래프 runtime 배선 앞의 S1 잔여 게이트를 17번의 활성화 순서와 맞춘다.
> 8번은 S1 잔여에 봉인의 process death 지속과 실제 purger를 넣고 7번의 선행조건을 완화하지 않는다고 적었다. 9·10·13번은 재확인 요구·손실 후보 보류의 process death 지속도 미충족으로 남겼으며, S4 문단은 그 계약의 확정·검증을 그래프 runtime 배선의 선행조건으로 둔다. 그런데 17번은 지속 writer·재시작 복원·실제 purger·protected admission을 P3-i에서 함께 활성화하고 S4 소비자 cutover를 그보다 앞에 두며, G의 migration은 F2 runtime과 같은 변경 세트다. 두 문언을 그대로 지키면 F2 runtime도 P3-i도 시작할 수 없다.
> **개정:** P3-i 전 그래프 runtime에 한해 다음 한시적 순서 예외를 둔다. 그래프 runtime 배선의 선행조건은 (1) 프로세스 안 봉인·재확인 요구·P4 보류·`CONTEXT_UNCERTAIN` 계약을 실제 issuer로 구동해 그래프의 protected read/render·가격 채택·실제 송신·옛 완료 적용이 0임을 확인한 통합 계약 — USER 종료·명시적 손실은 폐기된 자료·pending·옛 완료가 부활하지 않고, 종료 없는 P4 보류는 자료와 복구 요구를 보존하되 사용 0이며 해제 뒤 fresh lifetime의 정당한 사용은 허용하고, CAPABILITY만 차단되면 KRX 사용만 막는다(보류 해소를 위한 제어 조회·재검증은 금지하지 않는다), (2) 실제 purger 설계(purger 설계 v3 final, AGREE_DESIGN), (3) 7번 대조 기록이다. process death 지속 저장·선행 의도·미정산 namespace 은퇴·실제 purger의 운영 활성화는 17번대로 P3-i가 맡는다. 이 예외는 8·14·16번의 지속성 계약이나 S1·S4 최종 DoD를 충족했다고 선언하지 않는다. S4 상위 설계 r1의 "F2 연결은 P3-i 뒤" 순서는 이 개정으로 대체된다.
> **수용하는 잔여 위험(P3-i 전):** 봉인·손실 후보 보류·재확인 요구는 프로세스 메모리에 있다. 명시적 손실의 회전 저장이 실패한 뒤나 미해결 P4 보류 중에 process death가 나면 재시작에서 그 차단 근거를 잃을 수 있고, 옛 epoch가 유지된 채 fresh 승인이 다시 허용되면 그 namespace의 디스크 자료가 재사용될 수 있다. S3 last-known 복원도 C4에서 같은 계열의 조건으로 운영 주입됐지만, 그것만으로 그래프의 재개방 조건이 같다고 입증되지는 않는다. 공개 arming은 D24대로 계속 차단하며 P3-i 전에는 열지 않는다.
> **유형 판정:** 2형 명시적 개정이다. 그래프 runtime 선행 게이트의 범위를 좁히고 17번과의 모순을 정리하기 때문이다. 새 D-결정은 만들지 않고 §9.1의 삭제 소유권, 슬라이스 DoD와 release gate를 완화하지 않는다. 이 기록 자체는 구현·배선·arming·rollout·deploy를 열지 않는다.
>
> **동결 후 19번 명시적 개정 기록(2026-12-04, 사용자 결정 위임에 따른 Claude·Codex 설계 합의).** §9.1의 네 USER target에 대해, 계정삭제 서버 성공을 저장·재확인한 같은 설치의 `DeletionPending`에서 삭제 정산과 소비자 전환의 순서를 한정해 개정한다.
>
> **개정.** 일반 입장과 해당 writer의 수락이 닫히고 기존 작업의 배수가 확인된 동안, S3의 rates, S7의 last-bank, S4의 graph cache 파일과 graph preferences는 각 소유 migration이 자기 mutex 안에서 해당 범위를 sweep하고 다시 읽어 부재를 확인할 수 있다. 삭제 operation 자신의 USER 의무와, 그 operation의 예약 또는 원문 확인을 막아 먼저 정산해야 하는 기존 USER 의무에 적용한다. 각 행은 자기 원인과 축을 유지한다. 이 경로는 migration stage를 전이시키지 않으며, `null`·`DETECTED`에서도 소비자 ready를 요구하지 않는다. `REQUESTING_SERVER`, 미확인 record, 다른 operation, 판독할 수 없는 stage에는 적용하지 않는다.
>
> **후속 기동.** confirmed `Empty` 뒤의 정상 기동은 남아 있는 stage에서 기존 검출·소비자 전환·삭제 절차를 수행한다. 선행 sweep 결과로 소비자 전환이나 다른 target의 완료를 기록하지 않는다. UID 원본 선호의 삭제 허가, 17번의 실제 정산·fresh 승인·최종 DoD와 공개 gate는 유지한다.
>
> **유형 판정.** 2형 명시적 개정이다. 계획 2209–2212, 2221–2222행(§9.1 legacy 삭제 표의 네 행과 그 아래 migration journal 규칙)의 물리 삭제 선행조건을 바꾼다. 계획 1511행(S4의 `clearAllCache()` 문장)은 v1 graph 파일에 대한 기존 동작을 뒷받침하며 나머지 세 target의 권한 근거는 이 개정이다. 이 기록만으로 구현·arming·rollout을 열지 않는다.
>
> **동결 후 20번 명시적 개정 기록(2026-12-05, 사용자 결정 위임에 따른 Claude·Codex 설계 합의).** R4 최종 DoD와 S10-9 L2의 same-UID clean cold start seed 복원 장면을 14번과 맞춘다. 14번은 protected 사용을 대상 축의 선행 복구 의도 아래서만 열고, 관련 in-flight 종료·접근 닫힘·제어 의무 정산의 저장을 확인한 뒤에만 선행 의도를 해제한다. 운영 중 RECOVERY_INTENT 행을 정산해 제거하는 경로는 `RecoverIntentPlan`이다. 이전 PID가 남긴 행과 같은 PID에서 더 이상 활성 대상이 아닌 로컬 행 모두 복구할 수 있다. 출처 owner가 현재 owner와 같고 대상 epoch가 null이거나 현재 epoch와 같으면 그 축을 회전시킨다. 현재 seed의 epoch를 보존한 채 의도만 정산하고 끝나는 운영 경로는 찾지 못했다(2026-12-05 Claude·Codex 판독). 현재 epoch를 가리키는 두 intent를 남긴 채 같은 UID로 재시작하면 두 축을 은퇴시키고 옛 topic last-known·GENERAL graph seed를 purge한다. R4 최종 DoD의 "same-UID clean cold start … 승인 뒤 정화된 last-known을 복원해 `refreshingCached`로 표시"는 현재 writer가 쓴 seed로 도달할 수 없다. r8은 원인 관측, r9는 재범위 여정의 통과 기록이다(`R4c/S10/s10_9/l2_device_r8_session`, `R4c/S10/s10_9/l2_device_r9_session`). r9는 정산 완료 기록과 fresh 승인의 순서를 관측했고, 옛 seed·intent의 부재와 빈 journal은 live 해제 뒤 확인했다.
> **개정.** protected 사용 뒤 재시작의 seed 연속성(재시작 뒤 seed 복원과 `refreshingCached` 표시)을 v2.0 출시 DoD에서 이연한다. S10-9 L2는 기기에서 (1) 미정산 재시작의 같은 owner 두 축 회전, 옛 namespace의 topic seed·GENERAL graph 파일 purge, 옛 의도 정산, 빈 journal과 fresh 승인 전 표시용 read·render 0, (2) 승인 뒤 새 USER epoch 아래의 read만 있고 live를 보류한 동안 seed 가격·차트·저장값 배너 0, live 해제 뒤 가격·차트 채택, (3) 승인된 같은 PID의 오프라인 가격 유지와 오프라인 새 PID의 fresh 전 표시 0·연결 복귀 뒤 자동 진입을 검증한다. seed 표시의 의미(fresh 승인 뒤에만 복원, seed 표식, delivery·freshness 증거 아님, 저장값 배너, 빈 graph slot의 미확인 seed)는 기존 JVM 계약 시험이 맡는다 — `TopicLastKnownRestoreGateContractTest` A1~A3, `TopicSessionCoordinatorTest` R4-B1~B10·C2-01·C2-03·F2-01, `PremiumTopicPresenterTest` C3b-06, `GraphV2RequestCoordinatorCacheTest` C01·C13·C16·E08, 같은 범위 거부 뒤 재승인은 `PremiumGraphCutoverAcceptanceTest` S6B C02. 이 기록은 그 시험들의 기기 재현을 요구하지 않는다.
> **유지와 영향.** 14번의 은퇴 보장, I4의 fresh 승인 전 protected read/render 0, S4 DoD의 "same-UID fresh ACTIVE 뒤에만 seed 개방·fresh로 오인하지 않음", 같은 프로세스 재승인의 seed 복원 경로는 바뀌지 않는다. iOS v2.0.3은 초기화 때 topic last-known을 읽고 `start()`에서 `hasTopicLastKnown`이면 `.refreshingCached`, 아니면 `.loading`을 선택한다(`FXi/ViewModels/ExchangeRateViewModel.swift` 491–513행). Android의 미정산 재시작에서는 fresh 승인 뒤에도 첫 live 가격과 차트가 각각 도착할 때까지 해당 값이 비어 있다. 느린 망에서는 눈에 띌 수 있으며 정상 망의 공백 길이는 측정하지 않았다. 출시 뒤 개선 후보는 접근 닫힘과 제어 의무 정산을 증명한 상태에서 seed의 epoch를 보존하며 의도를 해제하는 지점이다. 14번의 안전성 논거를 다시 세워야 하며 이 기록은 그 설계를 정하지 않는다. 같은 변경에서 19번의 줄 인용을 이 기록이 더한 다섯 줄만큼 옮긴다(1형 좌표 정정).
> **유형 판정.** 2형 명시적 개정이다. R4 최종 DoD의 한 조항과 S10-9 L2의 장면을 바꾸기 때문이다. 근거는 2026-12-02 사용자 상시 위임(결정할 일은 Codex와 끝장 토론으로 정하고 계속 진행)과 2026-12-05 Claude·Codex 합의(`R4c/S10/s10_9/l2_restart_retirement.astra.r1.from_log.md` `DECIDED_A_RESCOPE`와 `R4c/S10/s10_9/l2_retirement_followup.astra.r2.from_log.md`)다. 이연한 R4 조항 외의 출시 조건과 기존 D-결정은 유지한다. 이 기록 자체는 구현·배선·arming·rollout·deploy를 열지 않는다.

> **동결 후 21번 명시적 개정 기록(2026-12-30, 사용자 결정).** S5·S11의 그래프 성능 기준을 v2.0.0 첫 출시에 맞춰 바꾼다. 측정 결과를 본 뒤의 완화다 — 2026-10-15 정식 측정(source `23bbe3f`)은 세 여정 모두 절대 목표에 못 미쳤고 늦은 프레임이 95~100%였다. 새 후보의 값은 아직 모른다.
>
> **개정.** (1) v2.0.0은 절대 목표의 통과 대신, 출시 후보의 첫 유효 정식 측정과 그 수치에 대한 사용자의 수용을 공개 조건으로 삼는다. (2) v2.0.0에는 S11의 별도 재측정과 회귀 비교를 적용하지 않는다. (3) 다음 업데이트부터 느려지면 출시를 막는다. 그 여유값과 판정 규칙은 그 업데이트의 정식 측정 전에 승인하며, 승인된 규칙이 없으면 출시를 막는다. 바꾼 자리는 D31, S5의 DoD와 '진행', S11의 Graph 성능 항목과 DoD다.
>
> **유지.** 측정 계약(고정 실기기, 120Hz, 세 여정, 5회 반복, 유효 run 3개, thermal, 선택자·행동 기록, 최대 5회 시도)과 절대 목표의 수치, S11의 public AAB 검증 전부를 그대로 둔다. 목표에 못 미친 결과를 "성능 통과"라고 쓰지 않는다. checked-in 판정기도 지금은 바꾸지 않는다. 현행 판정기는 verdict가 pass가 아닌 manifest를 회귀 기준으로 받지 않는다. 다음 업데이트의 회귀 규칙이 승인되어 판정기에 반영되기 전에는 현행 판정 결과와 관계없이 그 업데이트의 출시를 막는다.
>
> **유형 판정.** 2형 명시적 개정이다. release gate와 S5·S11 DoD를 바꾸기 때문이다. 근거는 비교안과 공동 권고(`R4c/S5/s5_4e/s10_next/C/B_proposal/b_proposal.r4.md`, `…/C/B_final_r1/joint.r1.md`), 그리고 2026-12-30 사용자 승인이다. 같은 변경에서 19번의 줄 인용을 이 개정이 더한 줄만큼 옮기고, D31과 S5 DoD가 가리키는 기기 계약의 줄 번호를 바로잡는다(1형 좌표 정정). 이 기록은 새 측정 결과의 수용, S0-f 재봉인·정식 측정의 실행, 구현·arming·업로드·rollout의 승인이 아니다.

> **동결 후 22번 명시적 개정 기록(2026-12-31, 사용자 결정 위임에 따른 Claude·Codex 합의).** D27이 요구한 파일 단위 허용 목록을 세 백업 경로에 구현하고, §9.1의 단일 전용 DataStore 계약을 UID 소유 표시가 있는 복수의 순수 설정 DataStore 계약으로 개정한다. 그 전 구현은 일부 DataStore만 빼는 제외 목록이었다. 계기는 백업·복원 시험이다 — 제외 목록 방식에서는 Firebase 설치 번호 파일(`PersistedInstallation*.json`)이 클라우드와 기기 간 이전 모두에서 새 설치로 옮겨 갔다(API 35 가상 폰). Firebase는 두 설치가 같은 번호를 쓰면 한쪽의 FCM 등록이 다른 쪽 토큰을 지울 수 있다며 이 파일을 백업에서 빼라고 권고한다(https://firebase.google.com/docs/cloud-messaging/troubleshooting). 옛 기기의 알림이 끊길 수 있는 결함이며, 실제 토큰 소멸을 재현한 것은 아니다.
>
> **개정.** (1) `full-backup-content`·`cloud-backup`·`device-transfer` 세 경로에 같은 허용 목록을 적용한다. v2.0.0의 허용 파일은 `fxi_user_intent`·`fxi_free_graph`·`fxi_free_tab` 셋이다. (2) §9.1의 "단일 별도 DataStore 파일"을 "UID 소유 표시가 있는 순수 설정 DataStore 파일"로 바꾼다. 세 파일은 이미 token·capability·cache와 분리돼 있고 값마다 소유 UID를 확인하므로 한 파일로 합치지 않는다. (3) 구독자 그래프 선택을 담은 `fxi_backupable_user_intent`는 지금처럼 백업하지 않는다. (4) Firebase 로그인 정보를 담는 파일은 허용 목록에서 제외한다. 이 백업으로 로그인 세션을 이어받지 않는 것이 기대 동작이며, 복원 직후 신원이 없으면 D23의 SignedOut에서 시작한다.
>
> **유지.** 백업 제외 상태와 순수 설정의 물리적 분리, API 30 full backup과 API 36 cloud·D2D의 payload·복원 검증 의무, 복원 뒤의 권한·정산 계약과 S11의 4상태 검증 의무는 그대로다. `BackupRulesLedgerTest`가 세 경로의 허용 목록과 원장의 일치를 검사한다. 같은 날 로그아웃 상태의 가상 폰 API 30(full backup)·35·36(각각 cloud와 D2D)에서 LocalTransport로 새 앱과 S10-49 앱의 백업을 새 앱에 복원했다. 새 앱의 백업 묶음에는 허용한 앱 데이터 파일 셋만 들어 있었고, 두 앱의 백업 모두 복원 직후 허용 셋만 남았다. 첫 실행에서 로그인 화면이 나타났으며 심어 둔 설정값이 보존됐다. Firebase 설치 번호 파일은 복원 직후 없었고 첫 실행 뒤 원본과 해시가 다른 파일이 생성됐다. 실제 Google 서버를 거친 복원, 로그인된 원본의 세션 비승계와 복원 뒤 최초 로그인·권한·정산 검증은 S11에 남는다.
>
> **유형 판정.** 2형 명시적 개정이다. §9.1의 저장 파일 구성을 바꾸기 때문이다. 근거는 2026-12-29 사용자 상시 위임과 S10-50 최종 설계 합의 기록(`R4c/release_h/krx_on/b14_s1050_r1`)이다. 같은 변경에서 19번·D31·S5가 가리키는 줄 번호를 이 개정이 더한 줄만큼 옮긴다(1형 좌표 정정). 이 기록은 서명 빌드·업로드·rollout의 승인이 아니다.

> **동결 후 23번 명시적 개정 기록(2026-12-31, 사용자 승인).** 푸시에 관한 S1 계약 둘을 v2.0.0의 실제 동작에 맞춘다. 계기는 출시 전 S1 DoD 대조다.
>
> **개정.** (1) 같은 UID가 구독을 잃은 것(fresh stable `premium_active=false`, typed `premium_required`)만으로는 앱이 서버의 기기 등록을 지우지 않는다. 새 등록 POST는 지금처럼 서버가 확정한 premium에서만 하고, 무료 전환·서버 premium 거부에서는 로컬 등록 intent를 false로 다시 구성한다. logout·UID 변경·계정 삭제·token rotation의 DELETE와 미완료 정리의 재개는 그대로다. 무료 전환·서버 premium 거부에서 app-owned pending tap/event와 premium cache·topic·graph를 지우는 의무도 그대로다. 무료 상태에서 token이 바뀌면 옛 token의 행은 `MAY_EXIST`(서버에 남아 있을 수 있음)로 장부에 남고, 곧바로 `OWED`가 되지 않는다. 그 정리는 다음에 자격이 있는 등록이나 logout에서 한다. 바꾼 자리는 D23 상태 표의 `FreeConfirmed`·`Rejected`, reducer 표의 두 행, S1의 `PremiumAccessCoordinator`·push coordinator 항목이다. (2) v1→v2 update에서 남은 알림의 정리는 안드로이드의 패키지 교체 처리에 맡기고 앱이 `cancelAll()`을 부르지 않는다. 바꾼 자리는 S1 push coordinator 항목과 §9.1이다.
>
> **근거.** (1) 구독이 끝난 사람에게 알림을 보내지 않는 정본 방어선은 서버의 발송 직전 검사(SV-1)다. 앱의 DELETE는 앱이 실행 중일 때만 나가므로 그 방어를 대신하지 못했다. 반대로 등록을 지우면 구독을 되찾은 사람이 앱을 다시 열 때까지 알림이 오지 않는다. iOS v2.0.3도 등록 해제는 logout과 token 교체에서만 한다(`PushNotificationService.swift:271-290,613`, `AuthService.swift:366`). (2) AOSP 14·16의 `NotificationManagerService`는 패키지 교체에서 그 앱의 알림을 모두 취소한다(사유 `REASON_PACKAGE_CHANGED`). 앱이 부르던 정리도 best-effort였으므로 같은 수준의 위임이다. 이것은 AOSP 소스의 근거이고 제조사별 동작의 보증이 아니다. Samsung 실기기에서는 확인하지 않았다.
>
> **유지와 조건.** (1)은 SV-1의 enforce/all이 production에서 동작하는 것을 전제로 한다. observe는 이 조건을 채우지 않으며 공개 차단 조건은 그대로다(§10). logout·무료 전환·KRX 철회에서 앱이 부르는 `cancelAll()`, foreground 배너의 현재 신원·premium·KRX 확인, broker queue를 회수하지 않는다는 한정도 그대로다.
>
> **유형 판정.** 2형 명시적 개정이다. D23 reducer 계약과 S1의 완료 조건을 바꾸기 때문이다. 근거는 S10-51 분류 합의(`R4c/release_h/krx_on/b14_s1051_code_r1`)와 2026-12-31 사용자 승인이다. 같은 변경에서 19번·D31·S5가 가리키는 줄 번호를 옮기고, 머리말의 S1 미충족 항목과 §5의 process death 지속 문구를 현재 상태로 고친다(1형). 이 기록은 서명 빌드·업로드·rollout의 승인이 아니다.

> **동결 후 24번 명시적 개정 기록(2027-01-01, 사용자 승인).** 냉시작에서 구독자에게 무료 화면이 스쳐 보이지 않도록, 서버 답을 기다리는 짧은 동안 중립 Splash를 허용한다. 계기는 사용자의 실기기 관찰이다 — 구독자가 앱을 새로 열면 무료 화면이 먼저 보인 뒤 유료 화면으로 바뀌었다.
>
> **개정.** D23의 `Resolving`과 S2의 `SignedIn non-ACTIVE → 실제 FreeSnapshot`에 최초 표시 예외를 둔다. (1) 프로세스의 첫 신원 복원 중 유효 접근이 `NoGrant`이고, RevenueCat의 초기 로딩 표시가 켜져 있거나 로컬 구독이 활성일 때만 적용한다. 로딩 표시는 조회가 실제로 나갔다는 보장이 아니다. 첫 화면 전에 이미 유료로 확인된 적이 있는 프로세스에서는 시작하지 않는다. (2) 첫 `ArmedRootScreen` 구성부터 최대 3,000ms이며, Firebase가 신원을 알려 주기 전의 시간도 여기에 든다. (3) 유효 접근이 `NoGrant`를 벗어나는 첫 판정(보류·판정 불가 포함), 신원 또는 인증 세대 변경, 삭제 차단이나 삭제 revision 교체, 마감, 첫 일반 화면 표시 가운데 하나로 끝나고 같은 프로세스에서 다시 시작하지 않는다. 캐시된 ACTIVE나 승인됐지만 접근이 아직 봉인된 상태만으로는 끝내지 않는다. 바꾼 자리는 D23 상태 표의 `Resolving` 행과 S2의 첫 항목이다.
>
> **유지와 한계.** 접근 규칙은 그대로다. 유료 화면과 보호 자료는 서버의 fresh ACTIVE 뒤에만 열고(I7·D23), 로컬 RevenueCat 값은 이 예외에서 기다릴지를 정하는 데만 쓴다. `Pending`, `DeletionPending`의 우선순위, 신원 복구 안내, 재조회와 등록 조건도 바꾸지 않는다. 로컬 값이 무료로 보이는 구독자, 마감을 넘긴 서버 지연, 로그인 직후에는 무료 화면이 먼저 보일 수 있다. RevenueCat의 초기 로딩이 늦으면 무료 사용자도 마감까지 Splash를 볼 수 있다. 3,000ms는 무료 화면을 대신하는 시간의 상한이며, 삭제 상태를 읽거나 Firebase 신원이 정해지지 않은 동안의 기존 시작 화면까지 제한하지는 않는다.
>
> **유형 판정.** 2형 명시적 개정이다. D23 상태 표의 화면과 S2의 목적지 표시를 바꾸기 때문이다. 근거는 첫 화면 설계 합의와 2027-01-01 사용자 승인 기록(`R4c/release_h/krx_on/b14_user_decision_r17`)이다. 같은 변경에서 19번·D31·S5가 가리키는 줄 번호를 이 개정이 더한 줄만큼 옮긴다(1형 좌표 정정). 이 기록은 폰 설치·서명 빌드·업로드·rollout의 승인이 아니다.

---

## 1. 목적 · 범위 · 비범위

### 1.1 목적
iOS v2.0.0(topic-only, 5탭, 무료 hourly 스냅샷, KRX 조건부 노출)과 **동등한 접근 모델**을 Android에 구현한다.
이 작업은 기존 v1 화면에 기능을 더하는 것이 아니라 **데이터 런타임 교체 마이그레이션**이다.

### 1.2 범위 (in scope)
- legacy(`/api/rates`, `/api/graph/{currency}`, WS `rates` 배열) 소비 **완전 제거**
- topic-only 실시간(WS `subscribe`/lease/snapshot + REST bootstrap)
- 로그인한 비구독자용 **인증된 hourly 무료 스냅샷** 경로
- 5탭 구조(뉴스 · 테더 · 달러 · 엔화 · 유로)
- Graph API v2(catalog 기반 동적 series, 1d intraday + live-tail)
- 알림 3 family(은행 / source[거래소·KRX] / 비교·김프) + repeat + 히스토리 + FCM 4 type
- KRX 조건부 노출 및 **미승인 시 app-owned 전 표면 비노출 + 서버 철회 관측 뒤 신규 발송 0**
- 계정삭제 로컬 phase 상태기계 · 설정 IA(알림 권한 섹션) — 서버측 tombstone은 SV-4
- v1 → v2 로컬 상태 마이그레이션, 백업 제외, 릴리스 게이트

### 1.3 비범위 (out of scope)
- 전체 앱 다국어화(신규·수정 문구만 resource화)
- multi-module 재구성
- 비교 **그래프**(제품 로드맵, iOS 미구현)
- 위젯 / Wear / deep-link scheme(양 플랫폼 모두 없음 — 재조사 불필요)
- iOS 결함 수정(§10.3 후속 트랙)
- 알림 전달 신뢰성 재설계(조건-event ledger, client ACK, age tier, TTL/queue drain, missed-delivery 재평가,
  data-only local renderer). v2.0은 iOS와 현재 서버의 동작을 복제하고, 이 항목은
  `ANDROID_NOTIFICATION_RELIABILITY_FOLLOWUP.md`에서 사건 기반 후속으로 추적한다

---

## 2. 기준 커밋 · 정본 우선순위

### 2.1 기준 커밋 (2026-08-29 실측)
| 리포 | 커밋 |
| --- | --- |
| `exchange-rate` | `2cb6624` |
| `ios` | `a36682f` |
| `android` | `676f320` |

세 HEAD의 **source baseline은 문서 생성 전에 clean**이었다. docs 동결 커밋 직전 Android에는
본 계획서 `ANDROID_V2_PLAN.md`와 후속 기록 `ANDROID_NOTIFICATION_RELIABILITY_FOLLOWUP.md`, 총 2개만
untracked였고, 두 문서는 `6cea639`에서 tracked로 전환됐다. 이 문서 추가는 기준 코드 SHA `676f320`을 바꾸지 않았다.

경로 표기 규칙: `exchange-rate/...`는 서버 리포(`../exchange-rate`), `ios/...`는 iOS 리포(`../ios`),
`android/...`는 현재 Android 리포를 뜻한다. 리포 prefix가 없는 `app/...` 서버 경로는 `exchange-rate/app/...`의 축약이다.

### 2.2 정본의 두 축
- **목표 wire 계약**: 서버 기준 SHA의 route / builder / schema / contract test가 정본이다.
- **현재 배포 현실**: production read-only smoke와 배포 SHA/config가 정본이다.
- **클라이언트 운용정책**: iOS 기준 SHA를 출발점으로 삼되 확인된 결함은 의도적 divergence로 기록한다.
- 문서(`REALTIME_V2_CLIENT_GUIDE.md`, `GRAPH_API_V2_CONTRACT.md` 등)는 위 세 축을 설명하는 자료다.

서버 HEAD와 production이 다르면 어느 한쪽을 묵시적으로 우선하지 않는다. **drift로 기록하고 공개 rollout을 차단**한다.

> 문서를 정본에 두면 안 되는 이유: 본 조사에서 `REALTIME_V2_CLIENT_GUIDE.md` drift **4건**이 확인됐다.
> ① §2.5 "graph v2는 무인증" → 실제는 Firebase 인증 + premium 강제(`app/main.py:2849-2884`)
> ② "legacy KRX 410 + `use_topic`" → 실제는 generic 404(`app/legacy_policy.py` — 존재 비노출)
> ③ §6 "수신 프레임마다 reconnect 카운터 초기화 → 무한 재연결" → iOS는 30초 안정 창 뒤에만 초기화(stale 관측)
> ④ §"retry_after 부재 시 클라 기본값" → iOS는 기본값을 두지 않음(부재 = 재시도 안 함)

---

## 3. 제품 · 접근권한 불변식

**출시 시점의 최종 불변식**이며 적용 시작점은 서로 다르다. I2·I4·I5·I7=S1, I3=S2,
I1의 legacy rates=S3·legacy graph=S4, I8=S7~S9, I6=S11부터 회귀 금지다. 아직 도입되지 않은 불변식을 앞선 슬라이스의
완료조건으로 소급하지 않으며, 중간 artifact는 public distributable이 아니다.

| ID | 불변식 |
| --- | --- |
| **I1** | legacy 소비 0 — `/api/rates*`, `/api/graph/{currency}`, WS `rates` 프레임을 **읽지 않는다**. 서버는 접속 즉시 legacy `rates` 프레임을 1회 보내므로(`app/main.py:1103-1125`) **명시적으로 무시**하고, 이 프레임 수신으로 reconnect 실패 카운터를 초기화하지 않는다. |
| **I2** | KRX **deny-by-default**. 단일 신호 `GET /api/entitlements`의 `krx_visible`만 사용하고 클라가 G1/G2/G3를 조합하지 않는다(**G3**=`KRX_FUTURES_ENABLED` 수집 / **G2**=`KRX_CLIENT_DISTRIBUTION_ENABLED` 배포 / **G1**=`user_entitlements` row 운영자 수동 부여, `krx_visible = G3 ∧ G2 ∧ G1 ∧ premium` — ADR-038 Decision 1, `exchange-rate/app/entitlements.py:7-9,68`). `false`면 시세·그래프 series·알림 picker·**설정 목록·히스토리**·접근성 label·analytics에서 전부 제거하고, sender의 발송 직전 재판정에 철회가 반영된 뒤 시작하는 신규 KRX FCM은 0이다. 서버 row는 삭제하지 않는다(재승인 복구). 권한 확인과 RPC 시작 사이의 race, 이미 시작됐거나 FCM/APNs가 수락한 visible message의 사후 회수는 현 iOS와 현재 서버 topology가 보장하지 못하며 v2.0 known limitation으로 명시한다. |
| **I3** | 무료(로그인·비구독) 경로는 **인증된 hourly REST 전용**. WS 연결 0, FCM 기기 등록 0, 알림 mutation 0, app-owned KRX 데이터·UI 흔적 0. 철회 전에 broker가 수락한 visible message는 I2의 공통 한계를 따른다. |
| **I4** | 사용자 원본 preference는 `uid` scope다. 일반 권한 파생 cache/live/in-flight는 `(uid,userAccessEpoch)`, KRX 파생 데이터는 `(uid,userAccessEpoch,krxCapabilityEpoch)` scope다. 두 epoch는 backup 제외 로컬 저장소의 opaque UUID이며 **권한 teardown에서 새 UUID와 이전 namespace purge journal을 먼저 원자적으로 persist**하고 절대 재사용/0 reset하지 않는다. KRX revoke는 `krxCapabilityEpoch`만 바꿔 비-KRX 사용자 데이터를 무효화하지 않는다. same-UID clean cold start는 namespace epoch만 이어받을 수 있지만 fresh 서버 승인 전에는 protected cache를 읽거나 그리지 않는다. 미정산 선행 복구 의도가 있는 재시작은 동결 후 14번의 은퇴·정리 정책을 따른다. 일곱 제어 키가 모두 없는 시작은 clean cold start로 추정하지 않고 동결 후 16번의 두 축 복구 이행을 따른다. KRX effective projection은 파생 상태이며 원본 preference를 덮지 않는다(D17의 Graph hana↔KRX 쌍 예외 제외). 이전 UID/epoch에서 출발한 응답은 새 세션에 반영하지 않는다. |
| **I5** | **strict wire decode ⊥ domain 검증.** wire는 계약 위반 시 실패하고, 값 sanity(finite / >0 / 상한)는 domain 변환에서 검증한다. |
| **I6** | **Android 공개 rollout**은 SV-1·SV-2의 production 배포·검증 전에는 시작하지 않는다(§10.1). SV-1은 subprocess를 포함한 모든 visible-alert 발송 경로의 send-time premium/KRX 권한 확인, SV-2는 KRX settings/history의 filter-before-limit를 뜻한다. |
| **I7** | **premium 정본은 서버 `premium_active`**다. 로컬 RevenueCat은 구매·복원 신호일 뿐 runtime 접근 권위가 아니다. 서버 거부 후 로컬 `true`만으로 premium을 다시 열지 않는다(D23). |
| **I8** | v2.0 알림은 **iOS·현 서버 parity**를 따른다. `rate_alert`·`source_rate_alert`·`comparison_alert`는 `notification+data` visible push, `sync_alerts`는 data-only silent push다. 서버는 FCM 성공(`success_count>0`)을 발송 성공으로 보고 현 비원자적 commit 순서로 once/repeat setting 전이와 성공 history 기록을 시도한다. history 의미는 ‘조건 사건’이나 단말 수신이 아니라 **발송 히스토리**다. client delivery ACK·연령별 표시·자동 재평가를 v2.0에 추가하지 않는다. KRX 비노출은 client delivery state가 아니라 SV-1 send-time gate와 SV-2 read filter로 보장한다. |

---

## 4. 기능 추적표 (iOS ↔ 서버 ↔ Android)

| 기능 | 서버 계약 | iOS v2.0.0 | Android 현재(`676f320`) | Android 슬라이스 |
| --- | --- | --- | --- | --- |
| 실시간 시세 | WS topic + `/api/v2/topics/snapshot` | 구현 | legacy `rates` 배열만 | S3 |
| DXY | `dxy:spot` topic | 구현 | topic 계층에 DTO **없음** | S3 |
| 그래프 | `/api/v2/graph/{catalog,tab}` | 구현 | v1 `/api/graph` | S1.5·S4·S5 |
| 무료 스냅샷 | `/api/v2/free/snapshot` | 구현 | 없음(가짜 예시 데이터) | S2 |
| 테더 탭 | `usdt:krw` | 구현 | 없음 | S5 |
| KRX | `krx:usd-krw-futures` + `krx_visible` | 구현(비교알림 누락 §10.3) | 없음 | S1(deny)·S6(grant) |
| 은행 알림 | `/api/notification-settings` | repeat + history | repeat·history **없음** | S7 |
| source 알림 | `/api/source-notification-settings` | 구현 | 없음 | S8 |
| 비교·김프 | `/api/comparison-alerts` | 구현 | 없음 | S9 |
| 히스토리 3종 | `*-logs` | 구현 | 없음 | S7·S8·S9 |
| FCM type | 4종 | 4종 | `rate_alert`·`sync_alerts`만 | S7~S9 |
| topic 모델 계층 | — | — | **존재·미배선**(24 tests) | S3에서 배선 |
| `X-Client-*` | 관측 전용 | 구현 | **구현·테스트 잠금** | 유지 |

---

## 5. 결정 로그

### 5.1 확정 결정

근거 열은 **코드로 확인한 실측**과 **설계 판단**이 섞여 있다. file:line 이 있는 행은 실측이고,
근거가 `—` 이거나 서술형인 행(D2·D3·D21·D22·D24 등)은 판단이다.

| ID | 결정 | 근거 |
| --- | --- | --- |
| D1 | 탭 순서 **[뉴스, 테더, 달러, 엔화, 유로]**, 최초 선택 **달러**, 마지막 탭 영속 | `ios/FXi/ContentView.swift:21-22,52`, `Models/FreeSnapshotRouting.swift:16` |
| D2 | 릴리스 게이트는 **BuildConfig 컴파일 게이트**(default OFF). 전용 Remote Config 의존성 미추가 | iOS `TOPIC_V2_RELEASE_ON` 대응 |
| D3 | 재연결 정책은 iOS 복제: linear 2s×n ±20%, 최대 5회, **30초 안정 후에만** 초기화 | iOS 실전 검증(post-ACK close 루프 대응) |
| D4 | visible 알림은 iOS와 같은 서버 `notification+data` payload를 사용하고 Android는 기존 단일 `rate_alerts` 채널을 유지한다. foreground에서는 app renderer가 표시하고, background에서는 OS renderer가 표시한다. `sync_alerts`만 data-only silent다. 계열별 채널·data-only 전환은 v2.0 범위가 아니다 | `app/notifications/fcm.py:257-285,428-454,551-577,637-693`; iOS `PushNotificationService.swift:639-666`; Android `AndroidManifest.xml:21-22`, `FXiMessagingService.kt:91` |
| D5 | targetSdk **36**, versionName **2.0.0을 S0부터** (`X-Client-Version`이 versionName을 사용) | `android/data/remote/ClientMetadata.kt` |
| D6 | 알림 상한 = **클라이언트 soft cap, family별 30** (은행 30 / source 30 / 비교+김프 합산 30). 서버 제한 **없음**. 초과 기존 row는 숨기지 않고 조회·편집·삭제 허용 | `ios/Utils/Constants.swift:294` + 3 VM 각각 적용 / 서버 grep 0건 |
| D7 | **Citi**: 신규 생성 picker 제외. 기존 row는 현재 선택 은행을 라벨로 표시하고 조회·토글·threshold·repeat 편집·**picker에 있는 은행으로의 변경**·삭제를 허용한다. 편집 picker에도 Citi가 없으므로 저장 전 취소만 원상복구할 수 있고, 다른 은행으로 저장한 뒤에는 Citi로 되돌릴 수 없다. 현재가가 없어도 편집 가능하며, iOS에 없는 추가 경고 UI는 넣지 않는다 | `ios/Constants.swift:175 displayCases`, `AlertAddSheet.swift:124-136,302,412-418,744,751-758` |
| D8 | `usd_krw_futures`는 **Android tether domain에 노출하지 않는다**. ⚠️ **`ignoreUnknownKeys`가 알아서 무시해 주지 않는다** — 현재 Android DTO가 이 키를 **이미 선언·병합**하고 있으므로 **코드 삭제가 필요**하다: `TetherTopicData.usdKrwFutures` 필드 제거 + `allEntries`의 `usdKrwFutures?.let(::add)` 삭제(+ `TopicMessageTest` 갱신), 그 뒤 남는 wire 키를 `ignoreUnknownKeys`가 흡수. '의도적 강화'의 대상은 iOS만이 아니라 **현재 Android 코드**이기도 하다. ✅ **이 삭제는 이미 수행됐다**(2026-09-10 코드 대조): `TopicMessage.kt`의 `TetherTopicData`는 `usdt_krw`/`usd_krw_banks`/`usd_krw_reference` 셋뿐이고 `allEntries`도 그 셋만 더한다. 아래 좌표 `:165-166,173`은 삭제 전 것이라 더는 유효하지 않다. 살아 있는 `usdKrwFutures`는 같은 파일 `KrxTopicData`의 정당한 필드이므로 **심볼 이름만 찾아 이 지시를 재실행하지 말 것** | `android/.../dto/TopicMessage.kt:165-166,173`(선언·병합 중) / `android/di/NetworkModule.kt:31` / iOS 동형: `TopicMessage.swift:71` |
| D9 | `type:"update"`는 **지원 대상에서 제거**하고 무시(서버는 snapshot-only) | `android/TopicMessage.kt:12`, `TopicFrameDecoder.kt:34-35` |
| D10 | keep-alive: 클라가 raw text `"ping"` 송신 → 서버는 **JSON** `{"type":"pong"}`. raw pong fast-path는 없다 | `app/topic_dispatcher.py:496-497` |
| D11 | malformed frame은 **decoder가 실패**하고 **transport가 프레임 단위 격리**(store 미변경·로그·다음 프레임 계속). decoder 무시로 바꾸지 않는다 | `TopicFrameDecoderTest.kt:63` 회귀 계약 |
| D12 | **429에는 Retry-After가 없다.** 헤더가 있으면 하한으로 존중, 없으면 jitter backoff. 헤더 부재를 terminal로 취급 금지 | `nginx/conf.d/default.conf`에 `add_header Retry-After` 0건, 앱 429 0건 |
| D13 | 비구독 응답 규약: 알림 settings/history GET = **200 빈 목록**, 알림 mutation = 403, topic bootstrap·Graph V2 = 403, 무료 스냅샷 = 인증만 | `app/main.py` require_premium(allow_empty) 분기 |
| D14 | staleness: **테더만 45초** 무수신 → 침묵 에피소드당 **조용한 재검증 1회**(값 숨기지 않음), 재침묵 시 degraded. silence monitor는 **첫 유효 `usdt:krw` snapshot을 받은 뒤에만** arm한다. 최초 delivery 전에는 S3의 20s/45s watchdog만 owner이고 KRX-only 수신은 `tetherReceived`·테더 신선도·deadline을 만들거나 연장하지 않는다. FX/KRX는 시간 만료 없음 | iOS `ExchangeRateViewModel.swift:223-340,877-903` |
| D15 | Graph 갱신 2기전 **분리**: (a) `catalog.cache_ttl_seconds`(누락 시 3600s) `∧ 같은 KST 일자` = **전 기간 공통**, (b) 00:02 선제 타이머 + backoff 20/40/80 = **fixed_start(1w/3m/1y) 전용**, 1d는 rollover·foreground/reconnect resync | `ios/GraphV2ViewModel.swift:133-134` |
| D16 | series 개수를 계약으로 고정하지 않는다. `catalog.tabs[].periods`가 정본이고 **top-level `supported_periods`는 사용 금지**(1d 누락) | `app/graph_v2.py:32 MVP_PERIODS` |
| D17 | 저장 선택 정책은 **화면별로 다르다**: source 목록 preference는 원본 보존(`hasPersisted` 가드) + effective 투영 / **Graph는 hana↔krx 쌍만 재설정·영속**(다른 series 선택 불변) | `SourcePreferenceManager.swift:47-50` vs `GraphV2ViewModel.swift:281-286` |
| D18 | `eligible = rawVisible(사용자 순서) ∩ accessible`로 계산한다. 비면 entitlement-aware `defaultVisible` 후보 중 첫 accessible 항목 **1개만** 임시 투영한다(후보도 없으면 명시적 unavailable). 원본은 바꾸지 않고 설정 화면도 같은 effective 결과를 보여준다. Graph에는 적용하지 않는다(all-off 허용) | `SourcePreferenceManager.swift:142,193-202`의 빈 결과 결함을 보완하는 의도적 강화 |
| D19 | 시세 막대: **선형 폭**(ScalePolicy displayRange 도메인) · 0.5초 linear · **pulse 제거** · 첫 렌더·Reduce Motion snap · ▲▼ cue 임계 0.01 | `ios/RateBarAnimation.swift:9`, iOS `d29df48`(펄스 제거) / Android는 `tween(1000)`+`pulseScale` 잔존 |
| D20 | ▲▼ cue의 **latest-wins 타이머**와 **Reduce Motion 중 기준값 갱신**은 iOS parity가 아니라 **의도적 개선**(iOS는 무조건 예약 + reduceMotion에서 `previousRate` 미갱신) | `SourceRateBarView.swift:169,185-191` |
| D21 | push 등록 coordinator는 **S1에 실설치**한다(등록 로직을 S7까지 미루는 대안은 폐기). 별도 backup 가능한 `push intent`를 권위로 두지 않고, 현재 UID 세션에서 `release gate ON ∧ auth ∧ 서버 확정 premium runtime ∧ OS 알림 capability(runtime permission + app notification + channel)`를 매번 재구성한다. auth 복원·foreground·권한/channel·FCM token·premium 상태 변화에 재평가하며 DELETE는 premium과 무관하게 항상 허용 | 현재 Android도 권한 복구/설정 load에서 intent를 재구성(`AlertViewModel.kt:121-132,229-241`) |
| D22 | v2 앱 rollback은 legacy fallback이 아니라 Play rollout 중단 + forward-fix다. 이미 설치된 v2 cohort는 회수되지 않으며 topic 서버를 꺼서 legacy로 되돌릴 수 없다. 서버의 구버전용 legacy **data endpoint** 유지와 alert sender mode는 별개이고, sender는 어떤 mode에서도 SV-1 gate 바깥으로 나갈 수 없다 | ADR-039 Stage B |
| D23 | **premium 접근 상태기계**: runtime 허용은 동일 UID·`userAccessEpoch`에서 서버가 확정한 `premium_active=true`만 만든다. **최초 grant는 `fresh_premium=true` 요청이 raw typed `Determined(ACTIVE)`로 끝난 응답만** 만들 수 있다. 일반/`.forceEntitlements`의 cached ACTIVE는 이미 열린 동일 프로세스 상태만 유지할 수 있고 cold-start grant를 만들지 않는다. 로컬 RevenueCat은 구매·복원·변경을 알리고 fresh 조회를 촉발할 뿐 허용/거부를 직접 결정하지 않는다. 서버 거부는 로그아웃이 아니라 무료 전환이며 fresh ACTIVE만 거부 latch를 해제한다. **transport/HTTP/decoding 판정 불가가 기존 premium runtime grant를 종료하지 않으며 클라이언트 시간 상한을 두지 않는다**(O5 회수). KRX는 typed pending envelope의 fail-closed 값을 포함해 아래 reducer가 별도로 결정한다 | 서버 `GET /api/entitlements`; legacy availability cache의 1h positive stale 세탁 방지 |
| D24 | **arming 계약**: `BuildConfig.TOPIC_V2_RELEASE_ON` default OFF. **S0이 Activity/Root와 FCM token/message callback·notification intent 등 background admission에 이 게이트를 실제 설치**한다. OFF는 app-owned unavailable 화면만 내고 legacy·v2 data network/로컬 push 처리를 열지 않는 **출시 불가 artifact**다. 단 이미 서버에 등록된 token으로 OS가 background notification을 직접 그리는 것은 OFF 앱이 가로챌 수 없으므로, public OFF 배포 금지와 SV-1 sender gate가 방어선이다. CI minified/internal/public 후보는 ON으로 별도 생성한다. public release task는 OFF면 실패하고, 업로드 전 AAB에서 실제 값·SHA·versionCode·applicationId·서명 인증서를 검증한다. arming/build/upload/rollout 확대는 각각 별도 GO다 | iOS 런북 + Android compile-time gate 제약 |
| D25 | v2.0은 새 `alert_event_id`·`delivery_id`·client delivery ACK를 도입하지 않는다. 서버의 FCM 성공 결과를 발송 성공으로 쓰고 현 비원자적 setting/history 전이 순서를 유지한다. 전달 여부를 조건 소진과 분리하는 설계는 후속 문서로 이관한다 | iOS push handler와 현 history 모델에 delivery receipt가 없음 |
| D26 | 무료 알림은 실제 free snapshot을 고정한 **in-memory 체험**이다. Save toolbar 자체를 제거하고 별도 하단 `SubscribeCTA`만 표시한다. CTA는 preview를 먼저 닫고 paywall을 열며 draft는 폐기한다(구매 후 자동 저장·이관 없음). dismiss/process death에도 폐기하고 history 예시·가짜 발화·KRX를 두지 않는다 | iOS `AlertAddSheet.swift:191-238`, `SubscribeCTA.swift:3-35`, `FreeAlertPreviewSection.swift:40-54` |
| D27 | Android backup은 key 단위가 아니라 **파일 단위 allowlist**다. 순수 사용자 설정 DataStore를 token·capability·epoch·cache·journal과 물리적으로 분리하고, 같은 allowlist를 API 31+ `cloud-backup`·`device-transfer`와 API ≤30 `full-backup-content` 세 경로에 적용한다. `domain="sharedpref"`는 `push_prefs`(FCM token·shouldRegister)·`alert_prefs`(권한 요청 여부)와 Firebase 로그인 정보를 포함해 전부 **의도적으로 제외**한다(후속 리뷰의 회귀 복원을 막으려고 적는다) | **2026-12-31 구현(동결 후 22번)**: `domain="file"`의 `datastore/fxi_user_intent.preferences_pb`·`datastore/fxi_free_graph.preferences_pb`·`datastore/fxi_free_tab.preferences_pb`만 허용한다. 그 밖의 파일은 목록에 없어 옮겨 가지 않는다 |
| D28 | foreground app-owned 처리와 tap callback은 현재 authenticated premium/KRX 상태를 재확인하고 실패하면 local state update/refetch를 하지 않는다. tap은 앱을 여는 현재 동작과 family state 동기화까지만 하며 section deep-link/focus는 iOS TODO와 맞춰 v2.0에 추가하지 않는다. background OS-rendered visible push는 client가 선필터할 수 없으므로 **SV-1의 send-time 권한 gate가 정본 방어선**이다. payload binding·암호화 quarantine은 v2.0에 추가하지 않는다 | Android notification message의 background 표시 특성; iOS `PushNotificationService.swift:669-769` |
| D29 | legacy queue 28일 drain·강제 data-only cutover는 **v2.0 release gate에서 제외**한다. 이미 broker에 수락된 메시지를 client가 완전히 회수하지 못하는 한계는 iOS와 동일한 known risk로 기록하고, 실제 stale-delivery/계정교차 사건이 확인될 때 후속 설계를 연다 | `ANDROID_NOTIFICATION_RELIABILITY_FOLLOWUP.md` |
| D30 | SV-1의 subprocess premium 판정은 **single-owner loopback IPC(B-IPC)**로 통일한다. FastAPI main의 `AlertPremiumCoordinator`가 기존 5분 fresh/총 age 1시간 availability cache·UID single-flight·webhook generation을 소유하고, async sender는 direct await, main sync worker는 bounded main-loop bridge, crawler child만 인증된 localhost batch endpoint를 사용한다. Redis/DB 공유 observation은 도입하지 않는다. 이 결정은 **FastAPI worker=1 · app replica=1**인 현재 production topology에서만 유효하다. v2.0은 이를 Dockerfile·Compose 구조 테스트와 배포 inventory로 증명하며, 자동 분산-owner 검출을 새로 만들지 않는다. topology를 증명하지 못하거나 scale-out/canary budget 위반이 생기면 rollout을 막고 Redis shared-store ADR 또는 SV-0을 다시 연다 | `Dockerfile:131`, `docker-compose.yml:103-124`; subprocess process-local cache 공백을 migration 없이 닫는 최소안 |
| D31 | S5/S11 Graph 성능 gate는 **Macrobenchmark로 확정**한다. S0에서 같은 AGP의 `com.android.test` 기반 `:macrobenchmark` 모듈, release 유사 `benchmark` variant, 결과 JSON 판정기를 만들고 S5에서 실제 `MainActivity → Tether` 사용자 여정을 고정 fixture·stable semantics tag로 완성한다. `androidx.benchmark:benchmark-macro-junit4:1.4.1`, `androidx.profileinstaller:profileinstaller:1.4.1`을 version catalog에 pin한다. 기준 장비는 **Samsung SM-F711N / Android 15(API 35) / 펼친 main display / 120Hz 고정**이며 2026-10-13 관측으로 개정한 단일 fingerprint 계약(:1052-1053)을 새 펌웨어 S0-f 봉인과 S5/S11에 적용한다. S5 절대 목표는 각 여정의 3개 유효 run 중앙값이 **`frameOverrunMs P95 ≤ 0ms ∧ P99 ≤ 8.33ms`**인 것이다. v2.0.0 공개는 이 목표의 통과 대신 출시 후보의 첫 유효 정식 측정과 사용자의 수용을 요구하고, 수용된 값이 다음 업데이트의 회귀 기준값이 된다(동결 후 21번, §7 S5·S11). `dumpsys gfxinfo framestats`는 triage 보조일 뿐 release pass/fail 대체물이 아니다 | Android 공식 Macrobenchmark setup·`FrameTimingMetric`·physical-device 권고; 2026-08-30 ADB 실측으로 API 35·1080×2640·120/96/60/48Hz 지원 확인 |

#### D23 상태 전이 (S1 소유, S2 Root가 소비)

| 상태 | 화면/runtime | 진입·이탈 규칙 |
| --- | --- | --- |
| `SignedOut` | Login only | Firebase UID 없음. stable state를 purge하되 user/KRX epoch를 먼저 rotate·persist하고 값을 reset/재사용하지 않음. **cold start의 첫 신원 관측이 UID 없음이면, 디스크에 이전 owner가 남아 있어도 시작 신원과의 연속성이 확인되지 않은 것으로 보고 그 시작에서 이 행을 적용한다. owner가 없더라도 보호 자료 marker(`mayContain*Data`)가 서 있으면 owner 불명으로 같은 rotate를 한다. owner도 marker도 없으면 추가 rotate는 하지 않지만 이미 기록된 pendingPurge는 평소대로 재개한다. 사용자 원본 preference(I4 uid scope)는 보존한다. 일곱 제어 키 부재에 따른 동결 후 16번의 별도 복구 은퇴는 owner·marker가 없는 경우에도 적용하되 동일 옛 namespace를 중복 은퇴시키지 않는다**(동결 후 6·16번 개정) |
| `Resolving(uid, userAccessEpoch, continuityEligible)` | 무료 snapshot. 최초 표시 예외 동안만 중립 Splash(동결 후 24번) | 새 UID 또는 same-UID cold start에서 서버 확정 전. continuity는 cache namespace 정리 provenance일 뿐 grant가 아니며 WS/bootstrap/Graph/알림 mutation/FCM 등록과 protected-cache read/render는 0. **최초 표시 예외**: 프로세스의 첫 신원 복원 중 RevenueCat의 초기 로딩 표시가 켜져 있거나 로컬 구독이 활성이면, 첫 `ArmedRootScreen` 구성부터 최대 3,000ms 동안 무료 snapshot 자리에 중립 Splash를 표시한다. 표시 전용이며 유효 접근이 `NoGrant`를 벗어나는 첫 판정(보류·판정 불가 포함)·신원 또는 인증 세대 변경·삭제 차단·마감·첫 일반 화면 표시로 끝나고 같은 프로세스에서 다시 시작하지 않는다. 접근 허용·재조회·보호 자료 read/render·등록 조건은 바꾸지 않는다 |
| `Pending(noGrant, continuityEligible)` | 무료 snapshot + 조용한 재확인 | 유효한 last-good 없이 **200 + `premium_pending=true`** 또는 권한 판정 불가. 재조회 시각은 직교 `RecheckSchedule`만 소유하며 `retry_after_seconds`/typed backoff 이전 재조회 금지; continuity가 있어도 protected cache는 봉인 |
| `FreeConfirmed` | 무료 snapshot | stable `premium_active=false`. 이전 premium runtime 또는 `mayContainPremiumData` marker가 있으면 user/KRX epoch rotate·cancel/purge. 서버 기기 등록은 남기고 새 등록만 멈춘다(동결 후 23번). 로컬 구매·복원 성공은 fresh 조회와 bounded propagation probe(`[0,2,5,10,20]s`)만 시작 |
| `PremiumConfirmed(uid, userAccessEpoch)` | topic/bootstrap/Graph/알림 허용 | `.forcePremium`의 fresh stable ACTIVE만 진입시킨다. same-UID continuity epoch는 rotate하지 않고 이 승인 뒤에만 disk seed를 개방한다. **동일 UID·동일 프로세스에서 이후 조회가 판정 불가로 끝나도 이 상태를 유지하며 시간 만료가 없다**(iOS parity; 아래 reducer 계약). 로컬 false는 강제 재확인 신호이지 단독 veto가 아니다 |
| `Rejected` | 즉시 무료 전환 | WS `premium_required`(fresh stable `premium_active=false`는 `FreeConfirmed` 행이 담당 — 아래 reducer가 정본). 일반 protected REST 403은 stable code가 없으므로 곧바로 이 상태를 만들지 않고 `.forcePremium`으로 재확인한다. user/KRX epoch rotate, premium cache/topic/graph 폐기. 서버 기기 등록은 남기고 새 등록만 멈춘다(동결 후 23번). fresh ACTIVE만 해제 |
| `DeletionPending(uid, phase)` (S10 확장) | 삭제 재시도 UI only | backup 제외 tombstone이 Root보다 우선한다. `REQUESTING_SERVER`, `SERVER_DELETED`, `FIREBASE_DELETE_IN_FLIGHT`, `FIREBASE_DELETED` 어느 phase도 일반 API·WS·mutation·FCM/register-device를 열지 않고, 허용 동작은 재인증·idempotent server DELETE·SV-4 receipt 확인·Firebase Auth DELETE뿐 |

재조회 예약은 접근 상태와 **직교**한다. `PremiumAccessCoordinator`가 process-local 단일
`RecheckSchedule(uid, userAccessEpoch, mode, notBefore, refreshGeneration)`을 소유하고, `Pending`과
`PremiumConfirmed`가 같은 owner를 공유한다. 예약은 현재 grant를 만들거나 연장·만료시키지 않는다. 중복 pending/실패는
기존 `notBefore` hard floor를 앞당기지 않고 한 task로 합치며, stable non-pending 응답·reset/logout·UID 전환·typed reject에서
cancel/invalidate한다. background에서 별도 wake를 보장하지 않고 foreground 복귀 시 due 여부를 먼저 평가한다. process death에는
실행 중이던 예약 task·binding을 복원하지 않는다. cold start의 `Resolving`은 동결 후 14번의 목표 계약에 따라 저장된 재확인 의무·floor를 인계받아 새 조회를 시작하도록 한다. 구체 저장·복구 규칙은 14번이 근거로 든 purger 설계를 따르며, process death 지속은 P2·P3의 저장·복구 모델로 land했고 P3-i에서 운영에 연결했다(동결 후 17번). 늦은 결과는 captured UID/`userAccessEpoch`/
`refreshGeneration` 중 하나라도 다르면 폐기한다.

동일 UID에서 entitlements 조회가 transport/HTTP/decoding 판정 불가로 끝나면 **새 권한을 만들지 않되 기존 premium runtime `PremiumConfirmed`는 그대로 유지한다 — 클라이언트 시간 상한은 두지 않는다.**
서버의 권한 경계와 클라이언트 표시 연속성은 분리한다. WS는 topic lease를 publish 직전에 집행하고, REST는 요청마다 premium/KRX를
다시 판정한다. 일반 REST premium 판정은 provider 장애 중 cache age `<1시간`인 값을 조건부 fallback할 수 있지만
(`app/subscription.py:454-465`), 이는 **요청이 있을 때 적용되는 서버 판정 정책이지 클라이언트 표시 TTL이 아니다**. 사용할 cache가
없고 provider 판정도 불가한 상태에서 `/api/entitlements`를 호출하면 200 + `premium_pending=true` + `krx_visible=false`가 오며,
클라이언트는 그 명시 응답을 즉시 적용한다. 응답 자체를 받지 못한 경우에는 별도 만료를 합성하지 않는다. 보호 API와 새 데이터의
최종 허용은 항상 서버가 집행한다.
새 UID·프로세스 cold start에는 last-good premium/KRX **grant**를 이관하지 않는다. 다만 backup 제외 control store의
`(ownerUid,userAccessEpoch,krxCapabilityEpoch,mayContainPremiumData,mayContainKrxData,pendingPurge)`는 정리 provenance로
유지한다. same-UID clean cold start는 epoch를 보존하되 protected cache를 봉인하고, fresh ACTIVE 뒤에만 같은 namespace를
개방한다. 미정산 선행 복구 의도가 있는 재시작은 동결 후 14번의 은퇴·정리 정책을 따른다.
fresh false/typed reject/UID 변경/logout/KRX false는 해당 marker가 가리키는 old namespace를
`새 epoch+pendingPurge persist → old namespace purge → journal clear` 순으로 정리한다. marker는 권한 정보가 아니며
protected/KRX 데이터를 쓰기 전에 해당 `mayContain*Data=true`가 먼저 persist돼야 한다.

#### D23 reducer 전이 계약

| 입력 | 유효 last-good 없음 | 이전 `PremiumConfirmed` 있음 | 공통 부수효과 |
| --- | --- | --- | --- |
| `.forcePremium` fresh stable ACTIVE | 현재 `userAccessEpoch`로 `PremiumConfirmed`(fresh 승인 전 cache 봉인) | `PremiumConfirmed` 유지 | grant 자체는 epoch를 rotate하지 않음. fresh KRX true는 현재 `krxCapabilityEpoch`를 승인 뒤 개방하고 false만 KRX epoch rotate·purge; push admission 재평가 |
| 일반/`.forceEntitlements` cached ACTIVE | grant 금지, `.forcePremium` single-flight 시작 | 상태 유지 | KRX true는 premium runtime이 열려 있을 때만 유효; **false는 edge-trigger로 즉시 capability hide/purge** |
| stable `premium_active=false` | `FreeConfirmed` | `FreeConfirmed` | 기존 protected runtime 또는 `mayContainPremiumData` marker가 있으면 user/KRX epoch rotate→cancel/purge. push DELETE는 하지 않는다(동결 후 23번) |
| **200 + `premium_pending=true`** (typed 판정 보류 envelope) | `Pending(noGrant, continuityEligible)` | **`PremiumConfirmed` 유지** | provider unavailable/cache miss에서도 발생할 수 있으므로 authoritative premium false로 판정하지 않는다. `krx_visible=false`는 즉시 KRX capability에 적용하여 edge-trigger로 hide/purge한다. 이미 hidden이고 `mayContainKrxData=false`이며 pending purge도 없으면 false→false에서 epoch rotate/purge 없이 재조회만 예약한다. `krx_visible=true`는 경합 대기가 없는 NONE에서 기존 규칙에 따라 적용한다. KRX 거절 뒤 AWAITING·HOLD에서는 Pending(true)를 재개방 근거로 사용하지 않으며 유효한 재확정과 허가 조건이 충족될 때까지 실제 KRX 노출·구독·bootstrap을 보류한다. |
| 판정 불가(network·408/429/5xx·token replay 후 401·code 없는/미지 403·decode/protocol 오류) | `Pending(noGrant, continuityEligible)` | **`PremiumConfirmed` 유지, 시간 만료 없음** | affected operation은 중단. 401은 auth 복구, code 없는/미지 403은 `.forcePremium`, 그 밖은 typed backoff로 재확인한다. 확정 결과 전 epoch rotate·hide/purge·push DELETE·teardown 타이머는 0 |
| typed `premium_required` | `Rejected` | `Rejected` | 즉시 user/KRX epoch rotate→전체 protected runtime cancel/purge. push DELETE는 하지 않는다(동결 후 23번) |
| typed `krx_entitlement_required` | premium 상태 유지 | premium 상태 유지 | KRX capability epoch만 rotate→즉시 hide/purge, `.forceEntitlements`; 전체 premium을 거부하지 않음 |

#### D24 variant 계약

| artifact | `TOPIC_V2_RELEASE_ON` | signing | 용도 |
| --- | --- | --- | --- |
| debug-off | OFF | debug | OFF UX·network-zero 회귀 |
| ci-minified | ON | ephemeral/debug | R8·serialization·v2 경로 보존 검증 |
| internal/closed | ON | 비공개 배포 서명 | 실제 서버 E2E |
| public AAB | ON 강제(OFF면 task 실패) | production | 별도 arming + upload GO 이후만 생성 |

### 5.2 미결정 로그 (동결 후 계속 추적)

| ID | 미결정 | 후보 / 제약 |
| --- | --- | --- |
| **O1** | **SV-0 중앙 evaluator ingress 방식** (rollout 차단 아님) | 후보 ① transactional DB outbox ② Redis Stream 등 durable queue ③ 중앙 전환 없이 gated legacy 유지. **process-local bridge와 Redis Pub/Sub는 부적격**(비내구성). ②는 현 Redis의 `100mb + allkeys-lru`에서 stream eviction이 가능하므로 별도 persistence/maxmemory/consumer-group 설계가 선행돼야 한다. ①은 **`db.commit() → Redis write → process_rate_alerts` 직렬 순서가 spec으로 고정**돼 있어(`crud.py:688-691`) 그 경계를 바꾸며, event identity·claim/lease·retry·dead-letter·ordering·중복 FCM·central↔legacy watermark/drain·rollback·rate-write 실패 경계를 전부 정해야 한다 → **채택 시 서버 ADR 선행**. 어느 후보든 **SV-1의 선행조건이 아니다** |
| ~~O2~~ | 서버 알림의 별도 **positive stale horizon** | **v2.0에서 새 정책을 도입하지 않고 회수.** premium은 현재 서버 `verify_premium_status`의 positive availability-first 의미(`ACTIVE`만 allow)를 재사용하고, KRX G1/G2/G3 각 축은 stale 없이 fail-closed한다. 단 KRX 최종식의 **premium 결합항에는 같은 조건부 stale ACTIVE가 적용**될 수 있다. 별도 15분 horizon·차단 중 observation 보존/재생 정책은 [`ANDROID_NOTIFICATION_RELIABILITY_FOLLOWUP.md` §5.H](ANDROID_NOTIFICATION_RELIABILITY_FOLLOWUP.md#h-premium-provider-장애-중-서버-발송-정책)에 이관한다. |
| ~~O3 · O4~~ | (초안 N차에서 각각 **D7**[Citi 편집]·**D26**[무료 preview]으로 승격되어 미결정에서 회수. **번호 재사용 금지** — 아래 O5·O6·O7을 재번호하지 않는 이유) | — |
| ~~O5~~ | Android runtime의 premium/KRX last-good 상한 | **회수(2026-08-30 사용자 결정) — iOS와 동일하게 클라이언트 시간 상한을 두지 않는다.** 사유: 동일 UID·동일 프로세스에서 이미 확인한 grant를 **권위적 false 없이 Android 자체 15분 타이머만으로** 종료하는 것은 제품 의도와 어긋난다. 확인된 사실이 이를 뒷받침한다 — ① iOS는 이미 `krxVisible=true`라면 조회 오류가 나도 값을 유지하고 시간으로 만료시키지 않는다(`EntitlementsManager.swift:420,465-483`; `freshnessTTLSeconds=10`은 중복조회 debounce). ② 서버는 새 데이터 접근을 독립적으로 집행한다 — WS topic lease와 REST의 요청별 premium/KRX 판정은 클라이언트 표시 TTL이 아니며, 일반 REST의 `<1시간` positive-stale fallback도 **요청 시점의 서버 가용성 정책**이다(`app/subscription.py:454-465`). ③ 서버가 여전히 인가하는 동안 REST Graph/snapshot은 새 값을 정상 제공할 수 있으므로 클라이언트 타이머가 이를 선제 은폐하면 안 된다. 단 `/api/entitlements`가 200+`premium_pending=true`+`krx_visible=false`를 실제 반환하면 iOS와 동일하게 false를 즉시 적용한다. 따라서 이 결정은 **모든 서버/provider 장애에서 표시 유지를 보장한다는 뜻이 아니다**. 시간 상한 또는 pending false 정책은 실제 철회 지연·오래된 KRX 잔상·pending 유발 오강등 사건이 생기면 **양 플랫폼 공통 후속**으로 연다 |
| ~~O6~~ | Android data-only FCM·binding·Worker·queue drain | **v2.0에서 회수.** iOS와 같은 `notification+data`를 사용하고, delivery profile·quarantine·28일 drain은 후속으로 이관한다. |
| ~~O7~~ | 입력 신선도·조건-event 보존·전달 만료 절충안 | **v2.0에서 회수.** age tier·client ACK·miss 재평가·summary/nudge를 구현하지 않는다. 실제 지연/오래된 값/FCM 수락 후 미표시 사건이나 운영상 명확한 신호가 생기면 별도 후속 계획으로 재검토한다. |
| ~~O8~~ | **SV-1 cross-process premium 관측·호출 예산** | **D30 B-IPC로 승격·회수.** Redis shared observation(A)은 현 topology에서 과하며, SV-0 선행(C)은 rollout 범위를 불필요하게 키운다. D30 canary 또는 worker/replica 증가가 trigger가 되면 별도 서버 ADR로 다시 연다. |

> O6/O7에서 검토했던 설계와 선택하지 않은 이유, 재검토 조건은
> `ANDROID_NOTIFICATION_RELIABILITY_FOLLOWUP.md`에 보존한다. 번호는 감사 이력을 위해 재사용하지 않는다.
> **O5 회수의 범위.** iOS parity로 돌아가되 다음은 그대로 유지한다 — 명시적 거부(fresh stable false / typed
> `premium_required` / typed `krx_entitlement_required`)·UID 변경·logout은 각 범위의 즉시 hide·purge, **저장된 사용자가
> 같은 UID로 복원된** 앱 재시작은 grant를 복원하지 않아 hide/seal하되 명시적 거부 없이 보존 namespace를 purge하지
> 않는다 **(단 그 UID의 로그아웃 의도가 기록돼 있으면 그 정산이 먼저다. 미정산 선행 복구 의도가 있는 재시작은
> 동결 후 14번의 은퇴·정리·재개방 정책을 따른다. 일곱 제어 키가 모두 없는 시작은 동결 후 16번의 복구 이행을 따른다). UID 없이 시작한 재시작은 D23 `SignedOut`
> 행을 따르며, 같은 옛 namespace를 중복 은퇴시키지 않는다**(동결 후 6·16번 개정). **200 pending envelope의
> `krx_visible=false`도 edge-trigger로 즉시 적용**한다. 사라지는 것은 *시간에 의한* 만료뿐이다.

#### D30 B-IPC 실행 계약

- main event loop의 process-scoped `AlertPremiumCoordinator`가 현재 `verify_premium_status` 의미와 cache를 소유한다.
  동일 UID는 single-flight, alert 경로의 distinct-UID provider in-flight는 **최대 4**, server batch hard deadline은
  **5.0초**다. async source/comparison sender는 직접 `await`, main scheduler sync worker는 DB session을 놓은 뒤
  `run_coroutine_threadsafe` 계열의 bounded request-response bridge를 사용한다. bridge를 기다리는 default-executor
  worker도 process-wide **최대 4개**이며 초과는 deny/no-mutation+metric이다. crawler child는 동기 HTTP client를 쓴다.
  이 세 경로 어디에도 `asyncio.run`을 쓰지 않으며, 기존 fire-and-forget `topic_trigger_bridge`도 판정 응답용으로
  재사용하지 않는다.
- crawler subprocess만 `POST http://127.0.0.1:8000/_internal/alert-auth/batch`를 호출한다. request는 UID를 재차
  dedupe하며 **최대 512 UID / raw body 1MiB / UID 128 Unicode 문자·UTF-8 512 bytes**, extra field 금지다.
  UID 상한은 bytes가 아니라 128자 계약이다(`ops/run_rc_canary.sh:111-147`,
  `tests/test_rc_canary_runner.py:244-265`). raw stream을 cap까지 읽기 전에 Pydantic/JSON 전체 parse를 시작하지 않는다.
  응답은 UID별 `ACTIVE|INACTIVE|PENDING`과 attempt generation만 포함하고 provider 원문·token을 포함하지 않는다.
  **512는 transport/parse 상한이지 cold UID 처리 보장이 아니다.** 한 평가의 distinct UID가 512를 넘으면
  chunk/fairness state machine을 만들지 않고 전체 평가를 deny/no-mutation하며 `candidate_uid_overflow` critical metric을
  남긴다. 512 이하는 cache hit을 먼저 확정하고, cold UID는 concurrency 4와 같은 absolute 5초 deadline 안에서만
  시도한다. deadline 안 처리되지 않은 UID는 deny하며
  `candidate_uid_total/cache_resolved_total/provider_attempt_total/allowed_total/denied_total/budget_unprocessed_total`을
  원문 UID 없이 기록한다. 여기서 `denied_total`은 명시 verdict/error이고 budget 미처리는 마지막 항목에만 센다.
  `ACTIVE`만 send한다.
- shared `fetch_revenuecat_result`의 전역 HTTP timeout(현재 5.0초)은 D30 때문에 임의로 1.5초로 바꾸지 않는다.
  이는 총 wall-clock 제한이 아니라 HTTPX 단계별 inactivity timeout이므로 D30의 task 수명으로 대신 쓰지 않는다.
  새 UID owner는 첫 요청의 absolute batch deadline을 `ownerDeadline`으로 고정하고, semaphore 대기와 provider fetch 전체를
  `asyncio.timeout_at(ownerDeadline)` 안에서 수행한다. 뒤에 합류한 waiter는 deadline을 연장하지 않으며 **남은 batch
  budget**까지만 `shield(ownerTask)`를 기다려 한 waiter의 timeout/cancel이 공유 owner를 취소하지 않게 한다. 늦은 결과는
  해당 send에 사용하지 않는다. process-wide pending-owner UID는 **최대 512**이며 초과는 deny/no-mutation+metric이다.
  owner는 timeout/cancel/success 모두 `finally`에서 registry를 제거한다. coordinator shutdown은 admission close → owner cancel →
  `gather(return_exceptions=True)` → registry 0 순서다. provider in-flight≤4·pending≤512·registry/queue bounded를
  fake-clock/load test로 증명한다.
- FastAPI lifespan이 scheduler보다 먼저 256-bit per-boot token을 만들고 scheduler·hana·woori 세 spawn 경로의
  **명시적 child env**에만 넘긴다. endpoint는 loopback peer와 `X-FXi-Internal-Token`을 모두 확인하고
  `hmac.compare_digest`를 쓴다. Uvicorn은 Dockerfile에서 **`--no-proxy-headers`를 명시 고정**해 외부
  `X-Forwarded-For`가 peer 주소를 바꾸지 못하게 하고 구조 테스트로 잠근다. endpoint는 `include_in_schema=False`,
  token/원문 UID 로그 금지, 재시작마다 token을 회전한다. old/orphan child의 구 token은 fail-closed다.
  `--no-proxy-headers`를 Dockerfile CMD에 넣을 때 **`DOCKER.md`의 CMD 복제본을 같은 커밋에서 갱신**한다
  (기존 테스트가 두 CMD의 바이트 동일성을 단언하므로 한쪽만 고치면 CI red).
- **nginx 규칙은 `listen 443 ssl` server 블록의 catch-all `location /`과 같은 레벨에 둔다**
  (`listen 80` 블록은 redirect-only라 대상 아님). 단일안은
  **`location ^~ /_internal/ { return 404; }`** 이며 이 location 안의 `proxy_pass`·rewrite·named-location 전달은 금지한다.
  외부에 404 status를 주는 것이 계약이고 임의 미등록 FastAPI 경로와 body/content-type/timing까지 동일하게 만드는 것은
  보안 경계나 KRX 비노출 요구가 아니므로 v2.0 범위에 넣지 않는다. 앱 endpoint도 non-loopback·invalid token은 generic
  404로 거부하되 nginx 응답과 byte-identical하다고 주장하지 않는다.
- **배포 순서를 못 박는다.** 같은 승인 SHA를 checkout한 뒤 다음 순서를 하나의 runbook으로 실행한다.
  1. route를 포함한 FastAPI는 아직 재생성하지 않은 상태에서 현재 host 파일을 mount하는
     `docker compose run --rm --no-deps nginx nginx -t`로 새 설정을 선검증한다.
  2. `docker compose up -d --no-deps --force-recreate nginx`로 deny 규칙을 먼저 로드하고, pre/post nginx container
     ID·`StartedAt` 변경, container 내부 `nginx -t`, host↔runtime config SHA-256 일치,
     외부 `/_internal/...` 404를 봉인한다.
  3. FastAPI candidate를 재생성한다.
  4. nginx upstream이 정적 `server fastapi:8000`이라 새 container IP를 다시 resolve하도록 nginx를 다시 재생성하고,
     container ID·`StartedAt` 변경, config SHA-256, 외부 `/health`와 대표 인증 API, `/_internal/...` 404를 재검증한다.
  역순 또는 마지막 nginx 재생성 누락은 §10.1 즉시 중단 조건의 사전 위반이다. rollback도 internal deny를 유지한 채
  FastAPI를 내린 뒤 nginx를 다시 재생성하고 같은 일반 API smoke를 통과해야 한다.
  `DOCKER.md`의 nginx bind-mount 배포 절차와 `KRX_CANARY.md` 04b의 hash 알고리즘은 검증된 선례지만 현재 독립 실행
  helper는 아니다. SV-1에서 **`ops/verify-nginx-runtime-config.sh`** 로 추출하고 D30 runbook과 `KRX_CANARY.md` 04b가
  같은 helper를 호출하게 하며, 기존 `test_krx_deploy_verifier.py`의 hash/fail-closed fixture도 그 실행 파일을 정본으로
  바꿔 host/runtime SHA 검사가 사본별로 갈라지지 않게 한다.
- **인증과 body read의 선후**: peer가 loopback이 아니거나 token이 불일치하면 **request body를 한 바이트도 읽지 않고**
  즉시 거부한다(단일 worker가 요청당 최대 1MiB를 소비한 뒤 거부하는 일이 없게). Pydantic body parameter가 auth보다
  먼저 parse되는 구현을 피하고 `Request` header/peer 검사 뒤 bounded raw stream을 읽는다. non-loopback이 handler에
  닿으면 원문 IP/UID 없이 `internal_auth_nonloopback_total`을 body read 전에 증가시켜 nginx 외부 차단 증거로 쓴다.
- **전송 결속 대안 기각 기록**: UDS 또는 별도 loopback-only 리스너를 쓰면 TCP 표면 자체가 사라져 drift 의존·배포 순서·
  외부 proxy 표면 두 위험이 소멸한다. 그럼에도 loopback peer + per-boot token + `--no-proxy-headers` 3중과
  위 배포 순서 게이트로 충분하다고 보아 채택하지 않는다. UDS/별도 포트는 두 번째 listener와 별도 lifespan/shutdown
  ownership을 추가하므로 현재 single-owner 최소안보다 복잡하다. **비교하지 않은 것이 아니라 기각한 것이다.**
- endpoint는 pure async다. DB dependency·`to_thread`·default executor·동기 I/O를 금지하고, caller도 DB
  transaction/session을 쥔 채 bridge/HTTP를 기다리지 않는다. startup 직후 endpoint accept 전 child가 뜨는 경합은
  최초 실패 뒤 **최대 2회(50ms, 150ms)** localhost connect retry로 흡수하되 absolute deadline을 연장하지 않고
  fixture로 잠근다. 연결은 되었으나 HTTP 응답이 실패/timeout인 경우에는 같은 평가에서 재전송하지 않는다.
- webhook invalidation과 cache write race를 막기 위해 process-local UID generation을 `subscription.py`의 공통
  state-machine layer에 둔다. alert coordinator뿐 아니라 **모든** `verify_premium_status*` fetch가 시작 generation을
  캡처하고 `_cache.set`/`_pending.mark`는 같은 generation일 때만 허용한다. webhook은 generation 증가 후 cache/pending을
  clear한다. 반환 직후에도 **중간 await 없이** generation을 비교해 달라졌으면 invalidate+deny한다. 이는 fetch 중 stale
  cache 부활만 막는다. REST/WS까지 provider single-flight라고 과장하지 않으며, 판정 응답 뒤 FCM 시작 전 revoke race와
  이미 시작/수락된 RPC는 현 SV-1 TOCTOU 한계로 남는다.
- child runtime budget은 runner start monotonic 기준으로 고정한다. `<32초`는 refresh 허용(server 5.0s/client 5.5s),
  `32초 ≤ elapsed < 38초`는 cache-only(server 0.25s/client 0.5s: fresh 또는 total-age `<1h` stale ACTIVE만 allow),
  `elapsed ≥38초`는 IPC도 시작하지 않고 deny한다. cache miss/expired/false/불완전 UID는 모두 deny/no-mutation이다.
  이 값은 **추가 auth 지연 상한**이지 child timeout/알림 누락 0 보장이 아니다. FCM sync에 hard timeout이 없고
  changed-rate만 평가하므로 timeout 뒤 같은 rate가 유지되면 crossing이 영구 누락될 수 있다.
- production invariant는 **Uvicorn worker=1 + app replica=1**이다. `tests/test_ws_message_limit.py`가 Dockerfile의
  `--workers=1`·`--no-proxy-headers`, Compose의 고정 `container_name`·`replicas` 부재·command override 부재를 잠근다.
  release evidence는 production의 FastAPI container/task와 nginx upstream target이 각각 정확히 1개임을 증명한다.
  이는 별도 runtime 분산 lease를 뜻하지 않는다. inventory로 단일성을 증명하지 못하면 rollout을 차단하고,
  scale-out 전에는 Redis shared-observation ADR 또는 SV-0 중앙 durable evaluator로 전환한다.
- **DoD**: main async+thread+4 child의 동일 UID 동시 요청에서 provider 1회 / 512 UID cold batch에서 provider
  in-flight≤4·해당 batch에서 생성된 pending queue·registry가 5.1초에 모두 0·deadline 뒤 send 반영 0 /
  HTTP trickle response도 absolute deadline을 넘지 않음 / 한 waiter cancel 뒤 다른 waiter는 정상 합류 /
  lifespan shutdown 뒤 owner task·registry 0 / caller의 513 distinct UID는
  endpoint 호출·provider·FCM 0 + overflow metric / 128자 다중바이트 UID 허용·129자/UTF-8 513-byte UID 거부 /
  `tests/test_route_auth_inventory.py`에 **INTERNAL 정책 클래스**를 추가하고(모듈 상단 set 정의 + 기존 `groups` 튜플 **한 곳**, 추가 전까지 CI red),
  그 클래스의 모든 route가 schema에서 빠지고 `route.body_field is None`인 Request-only handler이며, body receive 전에
  peer/token check를 직접 호출한 뒤에만 수동 decode함을 구조 검증 /
  invalid token·non-loopback은 generic 404 + ASGI receive 0회/body read 0바이트 + provider 0 /
  valid internal token의 1MiB 초과는 cap 이후 parse/provider 0 /
  nginx 구조 테스트에서 HTTPS server의 `^~ /_internal/`가 direct 404이며 proxy/rewrite 0 /
  nginx-first와 FastAPI recreate 후 nginx-second runbook에서 container ID·`StartedAt`·host/runtime SHA·외부 404·
  `/health`/대표 API green, 외부 probe 전후 `internal_auth_nonloopback_total` 불변 /
  31.999초 refresh·32.000초 cache-only·38.000초 IPC 0 / endpoint의 DB·default-executor 사용 0 /
  webhook-during-fetch stale allow/cache resurrection 0 / scheduler·hana·woori 실제 subprocess가 같은 owner cache를 소비 /
  child direct RevenueCat 호출 0 source tripwire / shutdown·startup 경합 deadlock 0.

**D30-CANARY 단일 게이트.** 아래 표가 SV-1·S11·§10.1에서 재사용하는 정본이며 다른 곳에 ‘3개 지표 0’ 사본을 두지 않는다.

| 구분 | 통과 조건 |
| --- | --- |
| 통제 positive/negative | known-ACTIVE UID가 main async·main sync bridge·runner child 각 경로에서 `allowed_total>0`; known-INACTIVE는 모두 deny. controlled ACTIVE의 `provider_unavailable\|cache_cold\|budget_unprocessed_total`은 0 |
| 24시간 실제 분모 | `candidate_uid_total>0` **그리고** runner 기원 `allowed_total+denied_total>0`; 0이면 통과가 아니라 창 연장 또는 동일 caller를 쓰는 합성 부하로 대체 |
| 보존식 | `candidate_uid_total = allowed_total + denied_total + budget_unprocessed_total`; `provider_attempt_total ≤ candidate_uid_total`; endpoint/FCM 원문 UID 로그 0 |
| infrastructure zero | invalid-token/non-loopback accept 0, production `internal_auth_nonloopback_total=0`, IPC connect/response timeout 0, **`budget_unprocessed_total=0`**, RevenueCat 429=0, D30에 기인한 child 45초 timeout=0, `candidate_uid_overflow=0` |
| provider 관측 | 실제 사용자의 `provider_unavailable\|cache_cold`는 원인이 외부 장애·정상 cold miss일 수 있어 미정 숫자 임계값으로 자동 판정하지 않는다. 단 **0이 아니면** family/sender별 count·rate·원인과 `expected_transient\|known_cold_start\|incident` 처분을 evidence에 남기고, 이를 수용하는 **별도 rollout 확대 GO** 없이는 다음 cohort로 확대하지 않는다. controlled ACTIVE 실패 또는 infrastructure-zero 위반은 즉시 gate 실패다 |

gate가 실패하면 수치를 임의 확대하지 않고 원인을 수정하거나 Redis ADR/SV-0을 재검토한다.

---

## 6. 서버 트랙 (SV-0 ~ SV-4)

> Android 구현의 **직렬 선행조건은 아니다.** 병렬 진행하되 **SV-1·SV-2가 공개 rollout을 차단**한다(I6).
> SV-0·SV-4와 deferred SV-3는 비차단이다.
> 이 트랙의 문서 반영(ADR / 서버 리포 문서)은 별도 승인 대상이다.

### SV-0 — 중앙 evaluator 전환 (아키텍처 정리 · **공개 rollout 차단 아님**)

**문제(실측).** 세 알림 family 중 은행 알림은 크롤러 저장 경로에서 **동기 인라인 발송**된다:
`app/crud.py:686 insert_bank_rates_into_db` → `:744` / `:660` `process_rate_alerts`.
그리고 shinhan·ibk·nh·sc는 **항상 별도 subprocess**에서 실행된다
(`app/scheduler.py:308 create_subprocess_exec(... "-m","app.crawlers.runner", …)` → `app/crawlers/runner.py:37-40`).
hana·woori는 Selenium fallback 시에만, kb·bs·citi·investing은 in-process다.

기존 FX cutover 골격(`FxNotificationBackend` `alert_storage_backend.py:238`,
`FxCanaryBackend` `:369`, `fx_alert_shadow.py`, `config.py:434/444`)은 존재하지만
**subprocess를 덮지 못한다**: `topic_trigger_bridge`는 IPC가 아니라 **동일 프로세스**의
worker-thread → main event loop 마샬링이고(`app/topic_trigger_bridge.py:31,40`),
`_main_loop`는 lifespan startup에서만 등록된다. subprocess에는 lifespan이 없어
(`runner.py`에 `register_main_loop`·bridge 호출 0건) enqueue가 skip되고 **legacy 인라인 발송으로 되돌아간다.**

> ⚠️ **설계 위험**: 이 상태로 cutover를 켜면 in-process 은행만 중앙 경로를 타고
> **4개 은행은 조용히 legacy 경로를 유지**한다. telemetry상으로는 완료로 보이는 반쪽 상태가 된다.

**결정.** 기존 FX cutover 트랙을 **기반으로 채택**하되, SV-0을 단순 canary 확대가 아니라
**cross-process authoritative cutover 설계**로 정의한다.
동시에 **SV-0을 SV-1의 선행조건에서 분리한다** — 권한 게이트(SV-1)는 중앙 전환을 기다리지 않고
현재의 legacy·subprocess 발송 경로에 **직접** 설치한다(§SV-1). SV-0은 그 위에서 진행하는 구조 개선이며
공개 rollout을 차단하지 않는다.

**SV-0 산출물**
- subprocess → 중앙 evaluator **durable ingress** (방식 = **O1**)
- full-live production backend (현재 `FxNotificationBackend.persist_result`는 shadow no-op `:328`, 실제 저장은 allowlist canary `:387`에만 있음)
- 명시적 mode: `legacy` / `canary` / `central`
- authoritative enqueue **실패 정책** (실패 시 발송하지 않음 + 경보)
- FX CRUD 캐시 무효화
- 발송 직전 **최신 device token 재조회**
- comparison trigger 단일 owner
- premium gate가 유지되는 rollback 경로

### SV-1 — 발송 직전 권한 게이트

**문제(실측).** 세 family의 실제 발송 경로는 현재 premium/entitlement를 재확인하지 않는다.
은행 후보 쿼리는 bank/currency/enabled/triggered만 보며, source·comparison evaluator에도 premium/KRX
권한 판정이 없다. 서버가 visible `notification+data`를 보내므로 background/killed 앱은 OS가 먼저 표시해
client gate로 보완할 수 없다.

**병행 크롤러 스케줄 트랙과 배포 격리.** 2026-08-30 기준 서버 worktree는 clean이고, 최근/진행 중인
크롤러 최적화는 주로 `switch_jobs`·IBK 수집 경로를, 이 슬라이스는 `execute_with_timeout`과 hana/woori
subprocess lifecycle을 바꾼다. 즉 현재 text conflict나 동일 함수 동시 편집은 아니지만, 호출 빈도와 단일 직렬
worker의 head-of-line 부하는 직접 결합된다. **스케줄/수집 경로 변경과 아래 PIPE·PGID·cancel 변경을 한 commit·한
배포·한 관측창에 섞지 않는다.** 어느 쪽을 먼저 하든 각자 baseline SHA·image/container identity·은행/모드/실제
수집 경로별 scheduled/executed/max-instance-skip 분모·duration·primary 실패·Selenium 진입/timeout·최종 모든 URL 실패·
3통화 완전성·queue reject·worker restart·orphan을 고정하고 독립 배포·관측·rollback한다. Hana/Woori top-level은
모든 fallback 실패를 로그만 남기고 반환할 수 있고 부분 통화도 저장하므로, outer wrapper의 success를 수집 성공으로
쓰지 않는다. 2026-09-01 전후 2차 스케줄 배포가 진행되면 그 관측과 판정을 먼저 닫은 뒤 SV-1 원자 patch로 handoff하는
것을 기본 순서로 하되, **현 리비전 관측창에서** stuck/queue pressure/orphan 또는 fallback/skip 증가가 나타나면
스케줄 확대를 멈추고 SV-1을 먼저 적용한다. 이는 Android scope-freeze blocker가 아니라 서버 변경의
원인 귀속·rollout gate다.

**subprocess 선행 보정(SV-1 완료조건에 포함).** `execute_with_timeout`은 현재 stdout/stderr를 `PIPE`로 만든 뒤
소비하지 않고 `proc.wait()`부터 기다린다(`app/scheduler.py:308-315`). 충분한 출력이 누적되면 child가 막혀 45초
timeout을 모두 쓰며, **Python patch level에 따라** 뒤의 `kill() → wait()`까지 정지할 수 있다. 2026-08-30 prod의
CPython 3.13.15는 gh-119710 backport로 direct child exit 시 pipe EOF와 무관하게 waiter를 깨우지만, 로컬 3.13.5에서는
SIGKILL 뒤에도 unread PIPE를 drain하기 전 `wait()`가 반환하지 않는 것이 재현됐다. Dockerfile도 floating
`python:3.13-slim`이고 `proc.kill()`은 Chrome descendant를 정리하지 않으므로, 제품 계약은 특정 patch 동작에 기대지 않는다.
발생 임계는 StreamReader limit·transport chunk·OS pipe에 따라 달라지므로 “64KiB에서 반드시 발생”이라고 고정하지 않는다.
이 경로에는 stdout/stderr protocol consumer가 없으므로 새 drain
state machine을 만들지 않고 **app-owned PIPE 자체를 제거**한다. 현 stdout은 읽히지 않은 채 버려지고 child의 structured
로그는 파일에도 남는다. 다만 ⚠️ **그 파일이 안전한 유일 사본이 아니다** — 부모·crawler child·cron one-shot 컨테이너가
모두 같은 `logs/app.log`에 **각자 `RotatingFileHandler`로** 쓰고(`app/logging.py:93-108`), 한 writer가 회전시키면 다른
writer가 붙잡은 inode가 backup으로 밀려 `app/admin/log_reader.py:43,51`(base 파일만 읽음)이 그 레코드를 못 본다.
→ 세 spawn 경로 모두 **`stdout=None`·`stderr=None`(parent/Docker stream 상속)** 으로 통일한다.
교착 회피에 필요한 것은 app-owned PIPE 제거뿐이고, 상속하면 child 로그가 파일 회전과 독립된 Docker json-file 사본에도
남는다. 이 사본은 Compose의 `50m × 3` 회전 상한을 따르지만 logging driver의 기본 blocking backpressure와 파일+stdout
중복량은 남으므로 canary에서 로그량·write 지연을 관측한다. 이를 비차단·무손실 채널이라고 과장하지 않는다.
같은 child `LogRecord`가 Docker와 `app.log` 양쪽에 생기므로 두 소스를 합산하는 판정기는 inner timestamp·message·bank·
path·outcome 등 의미 키로 source 간 dedup하거나 한 소스만 정본으로 쓴다. 현재 임시 IBK 판정기의 dedup이 동작하더라도
Hana/Woori fallback 집계와 `stdout=None` 배포 뒤에 동일 fixture로 다시 잠그며, 캡처만 늘고 summary가 없는 상태를 green으로
읽지 않는다.
**동반 수정(필수)**: `app/scheduler.py`의 non-zero exit 분기에 있는 `stderr = await proc.stderr.read()`와
hana/woori의 `result.stderr` 소비를 **함께 삭제**하고 bank/pid/exit_code/elapsed structured log로 대체한다.
삭제하지 않으면 scheduler의 `proc.stderr is None` → **AttributeError** → 상위 `except Exception`이 잡아
`crawler_stats.record_failure`가 **두 번** 호출되고(1회 실패가 `fail_count` 2로 기록 → 관리자 성공률 왜곡), 로그도
'subprocess 실행 실패'로 오귀속된다. raw stderr 앞 500자 parent 재기록은 없어지지만 원문은 Docker log에 남는다는
trade-off를 수용한다.

운영 `error.log`의 2026-08-17·18·24 IBK 45초 timeout 3건은 모두 8/29 POST-first 전 구 Selenium
날짜변경 실패→재시도 경로에서 발생했다. timeout 직전 보존 warning/error는 각 8줄·4,112 bytes이고
ChromeDriver도 DEVNULL 출력이라, 이를 PIPE 포화의 원인 증거로 쓰지 않는다. 반대로 각 timeout 약 1분 뒤
실행시간 71~77초인 Chrome/ChromeDriver 12개가 zombie cleanup에 잡혔다. PID lineage가 없어 전부 같은 IBK
실행의 후손이라고 단정하지는 않지만, direct-child `kill()`이 descendant 정리를 보장한다는 현 주석을 부정하는
강한 운영 상관 증거다. 당시 image의 Python patch version은 보존 증거가 없고 현 3.13.15 image는 8/29 생성됐으므로
소급하지 않는다. 정확 문구 기준 `Selenium Worker 멈춤 감지`·`worker_restart`는 0건이며, 단순
`grep 'Worker|worker'` 18건은 health-check job misfire라 stuck 분모에 포함하지 않는다.

process cleanup은 별도 계약이다. **적용 범위는 spawn 경로 3개** — `execute_with_timeout` + hana/woori
`_run_selenium_subprocess_fallback` 2개다(`hana.py:133`, `woori.py:154`). 후자는 현 `capture_output=True`가 내부
`communicate()`를 써 PIPE 교착 대상은 아니지만 `start_new_session` 인자가 없어 **descendant 고아 문제는 동일**하다 →
공통 sync helper의 `Popen(stdout=None, stderr=None, start_new_session=True)` + `wait(timeout=)`로 바꾸고
`TimeoutExpired` 시 같은 killpg 시퀀스를 쓴다.
단 대칭화 범위는 **timeout 축뿐**이다(APScheduler 스레드 잡은 취소 대상이 아니라 cancel 축·`CancelledError` 재전파는 해당 없음).
⚠️ **`start_new_session=True`는 산문이 아니라 구조 테스트와 런타임 가드로 잠근다.** POSIX child는 이 옵션이 없으면
caller process group을 상속하므로 무검증 `killpg`가 FastAPI까지 종료할 수 있다. spawn 직전 `parentPgid`를 캡처하고
handle 획득 직후 `childPgid = os.getpgid(proc.pid)`를 확인해 **`childPgid == proc.pid ∧ childPgid != parentPgid`** 일 때만
저장한다. cleanup 때 leader가 이미 끝났어도 시그널 직전 재조회하지 않고 이 **검증·저장한 PGID**를 사용한다.
검증 실패/`ProcessLookupError`는 critical metric을 남기고 group signal을 금지하며 살아 있는 immediate child만 종료한다.
exit/kill/PID race는 멱등 처리한다.
configured budget은 child runtime 45초 + TERM grace ≤2초 + final reap ≤2초로 **49초**다. spawn/scheduling/metric
overhead까지 포함한 엄밀한 wall-clock 등식은 아니므로 `execute_with_timeout`의 end-to-end가 60초 worker-health 경계 전에
끝나는지를 통합 테스트한다. 60초 watchdog은 dead code로 단정하거나 제거하지 않고 별도 safety-net cancel 경로로 유지한다.
`start_new_session=True`로 띄우고 timeout/cancel이면 **같은 PGID에 남은** child/descendant에
`SIGTERM → 2초 grace → SIGKILL`을 보낸 뒤 `proc.wait()`에도 최종 **2초 hard deadline**을 둔다. grace 뒤에는 leader의
종료 여부와 무관하게 저장한 group에 SIGKILL을 시도하고 이미 group이 없다는 `ProcessLookupError`만 성공으로 정규화한다.
success/nonzero exit에서도 반환 전 저장 PGID 잔존을 검사해 남은 descendant가 있으면 같은 bounded cleanup을 적용한다.
deadline 초과는 critical
metric과 process inventory를 남기되 함수 반환을 무기한 막지 않는다. `create_subprocess_exec` 중 또는 proc handle 인계 전
cancellation도 spawn helper가 handle을 회수해 같은 cleanup을 수행하고, exit/kill race를 멱등 처리한 뒤
`CancelledError`를 재전파한다. 보장 범위를 PGID에서 이탈한 descendant까지 과장하지 않고, 실제 runner/Chrome smoke에서
종료 후 same-PGID descendant와 알려진 Chrome process가 0인지 별도로 확인한다. 대용량 stdout/stderr success/failure,
timeout, cancellation, handle-handoff race integration test가 먼저 green이어야 runner child D30 canary를 시작한다.
이는 새 알림 전달 정책이 아니라 D30이 의존하는 기존 process-management 결함 보정이다.

**v2.0 최소 계약.**
- 은행·source·comparison의 **모든** visible-alert 경로에 공통 `authorizeAlertSend` 경계를 둔다.
  in-process뿐 아니라 shinhan·ibk·nh·sc subprocess와 hana·woori Selenium fallback도 포함한다.
- premium 판정은 새 15분 정책이나 별도 observation DB를 만들지 않고 현재 서버의
  **`verify_premium_status` availability-first 의미를 재사용**한다. `ACTIVE`만 이번 발송을 허용하고
  `INACTIVE`·`PENDING`은 발송하지 않는다. sender가 cache-free `fetch_revenuecat_result`를 직접 소비하지 않는다 —
  그러면 현 5분 fresh/조건부 stale fallback을 모두 우회해 provider transient마다 알림을 누락시키기 때문이다.
- 캐시 수치를 정확히 고정한다. 마지막 authoritative 관측의 `cached_at`부터 **5분 미만은 fresh**, 그 뒤 provider가
  불확정일 때만 **총 age 1시간 미만**까지 기존 값을 fallback한다(`app/subscription.py:56-69,404-465`).
  이는 `5분 + 추가 1시간`도, `구독 만료 후 1시간` 보증도 아니다. provider가 `Determined(false)`를 반환하거나
  해당 프로세스의 webhook 무효화가 적용되면 ACTIVE fallback은 즉시 끝난다.
- 현재 premium cache/pending은 process-local이다(`app/subscription.py:42,93`). 따라서 long-lived main process는 위 fallback을
  쓸 수 있지만 짧은 crawler subprocess가 직접 호출하면 매 실행 첫 관측이 cold다. D30은 cache/pending과 UID
  single-flight를 main `AlertPremiumCoordinator` 한 곳에 격리하고 child가 loopback IPC로 그 owner를 소비하게 해 이
  비대칭을 닫는다. child의 direct RevenueCat/로컬 premium cache 사용은 금지한다.
  ⚠️ **이득에는 시한이 있다.** 장애 중에는 `should_cache=False`라 `cached_at`이 갱신되지 않으므로 age가 단조 증가하고,
  **마지막 authoritative 관측 + `CACHE_STALE_TTL`(1시간)** 을 넘기면 기각된 cache-free 설계와 **동일한 전면 deny로 수렴**한다.
  즉 D30은 provider transient를 흡수하지만 장기 장애를 흡수하지는 않는다.
  `deny_reason=provider_unavailable|cache_cold` count/rate를 D30-CANARY evidence에 남기되, 원인이 다른 실제 사용자 aggregate에
  근거 없는 단일 임계값을 만들지 않는다. controlled ACTIVE가 이 사유로 deny되면 gate 실패다.
- provider 조회는 setting 수가 아니라 **평가 batch의 distinct UID 수**에 비례해야 한다. candidate를 immutable DTO로
  복사하고 기존 DB read transaction/session을 닫은 뒤 UID별 1회로 병합한다. 권한 판정 뒤 FCM 직전에는 짧은 새
  session으로 setting enabled/triggered/repeat와 최신 device token을 다시 읽는다. 후보 0이면 provider 조회도 0이다.
- **sync ↔ async 경계는 D30의 세 경로로 고정**한다: async evaluator=`direct await`, main sync worker=
  `run_coroutine_threadsafe` 기반 bounded main-loop bridge, crawler child=authenticated localhost sync HTTP.
  `asyncio.run`으로 새 loop·별도 cache owner를 만들지 않는다. main loop 미등록·종료·cancel·wait timeout과 불완전 UID는
  deny/no-mutation이며 동시성·deadline은 D30 수치가 정본이다.
- subprocess의 기존 45초는 권한 조회만의 budget이 아니라 **crawl 시작부터 runner 종료까지의 절대 timeout**이다.
  DB rate commit 뒤 authorization/FCM 중 parent가 child를 kill하면 setting/history는 보존되지만 같은 rate가 재발화하지 않아
  crossing이 영구 누락될 수 있다. D30의 32초/38초 admission fence는 이 availability 비용을 숨기지 않고 auth가
  무제한으로 child를 끄는 것만 막는다. deadline 부족·provider timeout은 deny/no-mutation + metric이다.
- KRX가 source 또는 comparison의 어느 leg에라도 포함되면 premium과 함께 G1·G2·G3를 매 발송 시점에
  다시 확인한다. G1 DB 조회 실패나 G2/G3 불확정은 **KRX만 fail-closed**한다. 다만 premium 결합항은 현 서버 `verify_premium_status`의
  availability-first 판정을 쓰므로 provider 불확정 + webhook 미반영 중에는 total cache age 1시간 미만의 stale ACTIVE가
  KRX send/read도 잠시 허용할 수 있다. G1/G2/G3 자체가 stale하다는 뜻은 아니다.
- candidate를 얻은 뒤 setting의 현재 enabled/triggered/repeat 상태와 사용자 권한을 다시 확인하고 즉시 FCM RPC를
  시작한다. 공통 context에는 적어도 UID·family·setting id·premium verdict·KRX predicate·authorization attempt id를
  담고 low-level helper가 호출 scope를 대조한다. D30 process-local generation은 fetch 중 stale cache 부활을 막지만
  cross-process durable revoke generation은 아니다. 따라서 권한 확인과 RPC 시작
  사이의 revoke race 및 이미 시작됐거나 FCM이 수락한 RPC는 회수할 수 없다. 이를 "철회 관측 뒤 전 경로 신규 RPC 0"으로
  과장하지 않고, 철회가 해당 실행 경로의 판정에 반영된 뒤 시작한 RPC 0으로 보증 범위를 한정한다.
- selected send가 거부되면 FCM·`triggered`·`last_notified_at`·history·token mutation은 모두 0이다.
  허용된 send에서 `success_count>0`이면 현재 서버/iOS와 똑같이 once를
  `triggered=true, enabled=false`로 소진하고 repeat는 enabled를 유지한 채 `last_notified_at`을 갱신하며
  성공 발송 history를 남긴다. client delivery receipt를 기다리지 않는다.
- low-level FCM helper는 `rate_alert|source_rate_alert|comparison_alert` 호출에 authorization context가 없으면
  fail-closed하고 critical metric을 남긴다. `sync_alerts`는 이 visible-alert gate와 분리한다.
- rollout은 `observe → canary → enforce` 순서다. public은 모든 sender가 enforce인 상태만 허용하고,
  rollback은 gated sender 유지 또는 alert pause만 허용한다. 구 binary·고아 subprocess가 남지 않았음을
  process inventory와 실제 subprocess smoke로 확인한다.

**등록 admission.** v2.0 서버의 `POST /api/register-device`에 새 premium gate를 추가하지 않는다.
Android S1 coordinator가 무료 등록을 만들지 않고, 정보 노출은 위 send-time gate가 최종 차단한다.
구 Android는 403/503 등록 실패를 재시도하지 않으므로 전역 POST gate 추가는 별도 호환 계획 없이는 금지한다.
DELETE는 premium과 무관하게 항상 허용한다. 등록 실패는 사용자가 설정을 만들었지만 기기가 없어 알림이
오지 않는 형태로 보이므로 register 결과와 ‘enabled 설정이 있으나 device가 없는 UID’는 운영 진단 지표로 남긴다.

**SV-1 DoD.**
- `execute_with_timeout`과 hana/woori sync fallback **세 경로 모두** app-owned stdout/stderr `PIPE`가 없고,
  success/nonzero/timeout에서 inherited Docker log와 bank/pid/exit-code/elapsed parent log를 남긴다. 세 경로 각각
  `start_new_session=True`, spawn 직후 PGID snapshot 검증, parent PGID 불변, timeout 뒤 immediate child reap·
  same-PGID descendant 0·final reap 2초 상한을 integration test로 잠근다. async 경로는 cancel/handle-handoff race와
  cleanup 뒤 `CancelledError` 재전파도 추가로 검증한다.
- process-group oracle는 실제 Chrome의 자진 종료에 기대지 않는다. 부모 종료와 무관하게 남는 **synthetic same-PGID
  grandchild**로 killpg ON이면 ≤2초 내 0, killpg 변이 OFF면 같은 시점 생존을 증명한 뒤 test finalizer가 명시 정리한다.
  실제 runner/Chrome smoke는 동시 Selenium spawn을 끈 격리 환경 또는 baseline 이후 생성된 PID/PGID delta만 추적해
  cleanup 직후 ≤2초 내 잔존 0을 확인한다. 60초-age janitor가 대신 통과시키는 global process-name=0 판정은 쓰지 않는다.
- 구조 테스트는 세 spawn 모두 `start_new_session=True`임을 잠그고, runtime snapshot이
  `childPgid != proc.pid` 또는 `childPgid == parentPgid`면 group signal 0·critical metric·immediate-child-only임을 검증한다.
  configured 49초 budget과 별도로 async 경로가 60초 worker-health 경계 전에 끝나며, watchdog cancel과 lifespan-shutdown
  cancel 양쪽이 bounded cleanup되는지도 검증한다.
- ⚠️ **실패 경로 assertion**: 반환값 `False`만 검사하면 위 AttributeError 경로가 green으로 통과한다 →
  "예상 외 예외 로그 0건 **및** `record_failure` 호출 정확히 1회"를 별도 assertion으로 둔다.
- bank legacy/atomic + in-process/subprocess, legacy source rollback 경로, common source/KRX evaluator,
  comparison evaluator 모두 같은 gate를 통과한다.
- premium 상태는 반환값 기준으로 전수 테스트한다 — fresh/cached/stale `ACTIVE`=allow,
  `INACTIVE`·`PENDING`=deny. `PENDING`이 두 원인(확정 비구독+cache miss의 12초 propagation window /
  provider 불확정+cache miss)을 같은 값으로 접어도 둘 다 deny라 접근 결과는 갈리지 않는다
  (`app/subscription.py:124-127,443-465`). provider가 `Determined(false)`를 반환하면 stale ACTIVE가 즉시
  INACTIVE로 내려가고, cache age 정확히 1시간이면 삭제되는 경계를 잠근다.
- main async caller + sync worker bridge의 same-UID single-flight·thread safety, batch UID dedupe·deadline·부분 timeout을
  별도 테스트한다. D30 endpoint 인증/body cap/단일 owner/cache 공유/세 구간 runtime budget과
  45초 parent deadline 직전 rate commit 뒤 auth timeout·영구 crossing 누락 metric을 fixture로 고정한다.
  그 밖에 G1/G2/G3 각 OFF, mixed normal/KRX comparison, setting disable/delete와 발송 경쟁,
  revoke 직전/직후 경계를 테스트한다.
- deny 뒤 FCM·setting 전이·history·token mutation 0, allow+FCM success 뒤 현재 once/repeat/history 의미를
  PostgreSQL integration test와 실제 runner subprocess test로 잠근다.
- canary 관측에 provider 호출 수/unique UID ratio, auth batch latency·timeout·deny reason과
  **default executor queue delay 회귀 없음**(`app/default_executor_probe.py`)을 포함한다.
- production deploy는 관측 metric 확인 → canary → enforce → old process 0 → 실제 FCM smoke 순이며,
  하나라도 ungated이면 SV-1 미완료다.


### SV-2 — settings · history의 서버 측 KRX 필터

구현은 SV-1과 병렬 가능하다. read 경로의 premium은 FastAPI의 기존 `verify_premium_status` projection을,
KRX는 같은 G1/G2/G3 predicate를 재사용한다. D30 coordinator refactor 뒤에도 REST의 12초 PENDING propagation UX는
그 adapter에서 그대로 보존한다.
read는 `PENDING`을 503으로 표현하고 sender는 이번 발송을 deny하지만, 어느 쪽도 premium/KRX 접근을 허용하지 않는다.

**문제(실측).** premium GET gate는 있으나 KRX entitlement 필터는 mutation 4곳(`main.py:4099,4222,4478,4570`)에만 있고 **대상 GET에는 없다.**
게다가 히스토리는 SQL에서 자른다(`crud.py:3590-3593` `order_by(sent_at.desc()).limit(limit)`, offset 없음).
→ 클라이언트가 KRX row를 사후 제거하면 **밀려난 정상 USDT 기록을 되가져올 수단이 없다.**

**요구**: KRX visibility filter(G3∧G2∧G1∧premium)를 **ORDER BY / LIMIT 이전**에 적용한다.
source KRX는 정확히 `(source,asset)==("krx","usd-krw-futures")`, comparison은 어느 leg든 그 pair면 제외한다. `total_count`는 API 변경 없이
**필터·limit 후 반환 페이지 길이** 의미를 유지한다.
DB row는 보존(재승인 시 복원). 대상: source settings/logs, comparison settings/logs(한쪽이라도 KRX인 row).

**SV-2 DoD**: G1/G2/G3 각 OFF, comparison 좌/우 KRX, 최신 KRX 100개가 limit을 채운 뒤 더 오래된 USDT가
정상 반환되는 사례, premium inactive/pending, entitlement 판정 오류, 재승인 row 복원을 서버 contract test로 잠근다.
entitlement/DB 판정 오류는 partial 200이 아니라
503으로 응답하고 row를 노출하지 않는다.

**영향 범위**: 승인이 철회된 프리미엄 사용자 중 KRX 이력 보유자. 교차 사용자 노출(IDOR)은 아니며 **기능 entitlement 인가 누락**이다.

### SV-3 — 알림 전달 신뢰성 hardening (**DEFERRED · 공개 rollout 비차단**)

범위·수용 한계·재개 trigger의 **정본은 `ANDROID_NOTIFICATION_RELIABILITY_FOLLOWUP.md`**(§1/§2/§4)다.
여기에 사본을 두지 않는다 — 이중 서술은 반드시 어긋난다(이 리포의 반복 실패 사례).
v2.0 release gate로 소급하지 않는다.

### SV-4 — cross-device 계정삭제 tombstone (**DEFERRED · 공개 rollout 비차단**)

Android S10의 v2.0 보증은 **현재 설치의 crash/process-death 복구**까지다. app-data clear·재설치·다른 기기에서도
서버 삭제 완료와 Firebase Auth 삭제 미완료 사이의 상태를 복원하려면 서버가 durable deletion request/receipt를 소유해야 한다.
그 후속 계약을 SV-4로 부른다.

- 후보 protocol: client가 network 전 영속한 `deletion_request_id`와 `X-Account-Deletion-Protocol: 2`를 보내고,
  서버는 동일 request를 멱등 처리하며 `pending|finalized|not_found` typed receipt를 제공한다.
- deletion pending UID의 일반 API·WS·device registration·data recreation은 typed
  `410 account_deletion_pending`으로 막고, 허용 동작은 재인증·동일 DELETE·receipt 확인뿐이다.
- receipt 보존 기간, Firebase 삭제 완료를 누가/어떻게 확정하는지, 재설치 UID 매칭, 정리·감사 보존, 구 client 호환,
  401/404/410 의미는 별도 서버 ADR과 수정 GO 전에는 확정 계약이 아니다.
- SV-4가 배포되기 전 S10은 위 header/status/receipt를 전송·소비하지 않는다. S10의 해당 문구는 **조건부 adapter seam**이며,
  cross-device 보증이나 public rollout gate로 읽지 않는다.
- 후속 DoD: 동일 request 재시도, 서버 commit 직후 crash, app-data clear/재설치/다른 기기, token 만료·재인증,
  typed 410에서 Root보다 tombstone 우선, 삭제된 domain/device row 재생성 0을 server+Android E2E로 검증한다.

---

## 7. Android 트랙 (S0 ~ S11)

계획 전체가 승인된 뒤에도 각 슬라이스는 다음 승인 경계를 지킨다:
**범위 확정 → 별도 수정 GO → 구현·테스트 → diff/self-claim 검증·외부 검토 → 별도 commit GO → 별도 push GO → 다음 슬라이스 GO**.
서버 production deploy/config, Android release arming, Play upload, rollout 확대도 서로 다른 GO다. 사용자가 수정·구현·실행 권한을
주었고 계획도 승인됐지만, **S0 및 이후 각 슬라이스는 해당 착수 GO 전에는 시작하지 않는다.** commit/push/deploy는 별도 GO가 필요하다.

### S0 — 계약 동결 · 하네스 · CI
- topic ACK/error/lease/snapshot, free FX·Tether snapshot, Graph catalog/tab/in_progress/carry_in, 알림 3 family + FCM payload, HTTP status/Retry-After, 허용 source·asset·series ID, **KRX negative payload** fixture
- 무료 오염 fixture: 허용 series ID로 위장한 KRX provenance, cross-tab series, futures rate group, duplicate key(first-wins), `in_progress` 주입
- 테스트 하네스: coroutines-test, MockWebServer(응답 시퀀스 스크립팅), 주입 가능한 Clock
- **CI 신설**(동결 baseline 당시 Android CI 없음): **GitHub Actions hosted `ubuntu-24.04`**에서 unit contract test + lint +
  debug compile + **v2-ON minified(R8) lane**
  - production keystore/local.properties를 쓰지 않는 `ciMinified`(또는 동등 variant) + ephemeral/debug signing
  - ignored `google-services.json`은 CI secret에서 임시 공급하거나 비운영 Firebase project fixture 사용
  - production signing은 protected manual job에서만 사용하며 일반 CI에서 접근 금지
  - tracked `gradle.properties`의 host 전용 `org.gradle.java.home=/Applications/...`를 제거하고 다른 절대경로로
    대체하지 않는다. 로컬은 Android Studio/user-level Gradle 설정, hosted CI는 명시적으로 pin한 **JDK 17** toolchain을
    사용한다. clean `ubuntu-24.04` checkout에서 `./gradlew --version`과 아래 모든 lane이 project-local 경로 수정 없이 실행돼야 한다
- **D31 Macrobenchmark 하네스 신설**:
  - root/version catalog에 같은 AGP `8.13.2`의 `com.android.test`, stable Macrobenchmark `1.4.1`,
    UIAutomator `2.4.0`, ProfileInstaller `1.4.1`을 pin하고 `include(":macrobenchmark")`한다
  - `:app`의 `benchmark` build type은 `release`를 `initWith`해 R8/minify·동일 applicationId를 유지하되
    non-debuggable + ephemeral/debug signing으로 만들며 production keystore를 쓰지 않는다. benchmark manifest overlay만
    `<profileable android:shell="true" />`와 fixture admission을 열고 public release variant에는 해당 action/data가 없어야 한다.
    target app에는 `benchmarkImplementation(androidx.profileinstaller:profileinstaller:1.4.1)`을 실제 연결하고
    merged benchmark APK의 ProfileInstaller component/version을 검사한다; catalog alias만 추가한 상태는 green이 아니다
  - `:macrobenchmark`는 `targetProjectPath=":app"`, compile/target 36, min 31, AndroidJUnitRunner,
    self-instrumenting과 app의 `benchmark` matching fallback을 명시하고 `benchmark-macro-junit4`+UIAutomator로 구성한다.
    hosted Linux CI는 target/test APK assemble과 결과-parser fixture를 검증한다. 계측 smoke·숫자 gate는 hosted runner나
    emulator가 아니라, 현재 Mac에 연결한 API 34+ **고정 실기기의 로컬 manual device-only lane**에서 실행한다.
    이를 위해 별도 macOS CI/self-hosted runner를 요구하지 않는다
  - v2 기준 실기기는 **Samsung SM-F711N**으로 고정한다. 기준 fingerprint는 2026-10-13 OTA 관측으로 개정한
    `samsung/b2qksx/b2q:15/AP3A.240905.015.A2/F711NKSSFKZH5:user/release-keys`이며 serial은 기록하지 않는다. S0-f·S0-g 봉인 당시 계약(`…/F711NKSSEKZE1:user/release-keys`)의 evidence는 과거 계약의 기록으로 보존하고 새 계약의 측정 기준으로 쓰지 않으며, 현재 검사기로 재검증하지 않는다(재검증은 봉인 commit의 검사기로 한다). 새 펌웨어 S0-f는 2026-10-15 `evidence/android-v2/s0-f/launcher-smoke/launcher-smoke-a074f3c-r1/`(source `a074f3c`)로 다시 봉인했다(slice 7). 출시 후보의 S0-f는 2027-01-01 `launcher-smoke-ddb707d-r2/`(source `ddb707d1`)로 봉인했다. S0-g는 과거 계약의 기록으로 유지한다.
    preflight는 device state `OPENED`, inner display 1080×2640 portrait, min/peak 120Hz, animation scale 3종 1.0,
    low-power OFF, 충전 전원 OFF, battery ≥30%, Android thermal status `NONE(0)`를 assert한다. 설정 변경은 원값을
    캡처한 뒤 `finally`에서 복원하고, fingerprint·display/posture 조건이 다르면 측정하지 않는다
  - 실기기 evidence에는 model·build fingerprint·API·고정 refresh mode·animation scale·thermal 상태를 기록한다.
    결과 parser는 `frameOverrunMs` P95/P99 또는 `frameCount`가 누락되면 fail한다. S5 절대 경계와 S11
    `min(8.33ms, max(0ms, B99+2.0ms))` 회귀 경계를 pass/fail/missing JSON fixture로 자체 테스트한다.
    evidence manifest schema에는 source commit, target benchmark APK, macrobenchmark test APK, fixture payload,
    checked-in parser, harness dependency lock/resolved graph, production dependency graph·R8 rules의 각 SHA와
    Benchmark/UIAutomator/ProfileInstaller version을 필수 필드로 둔다. 하나라도 없거나 형식이 틀리면 parser가 fail한다
  - S0에서는 module/variant/parser와 launcher smoke까지만 만든다. Tether 11-series fixture·selector·세 측정 여정은
    기능이 생기는 S5가 소유하고, D24의 별도 ON-artifact 승인 전에는 benchmark build가 v2 arming을 우회하지 않는다
- `targetSdk 36`, `versionName 2.0.0`; debug-off는 OFF, ON artifact 생성 권한은 D24와 별도 GO를 따른다
- **D24 gate 실설치**: Activity/Root 진입, `FirebaseMessagingService.onNewToken/onMessageReceived`, MainActivity의
  notification extras/tap을 포함한 background entry point를
  BuildConfig admission 한 곳으로 묶는다. OFF는 내부 unavailable UI만 구성하고 app-owned legacy/v2 data REST·WS와
  register-device·AlertEventBus·app tray/tap callback을 시작하지 않는다. Firebase 자체 SDK 트래픽과 이미 등록된 token에 대한
  OS-rendered background tray는 앱이 차단할 수 없으므로 data-plane network-zero assertion 범위와 분리하고 debug-off 테스트는
  등록 이력이 없는 fixture token을 쓴다
- **DoD**: fixture가 서버 route/schema와 1:1 / ON-minified lane green / `:app`+`:macrobenchmark` benchmark APK assemble,
  GitHub-hosted `ubuntu-24.04` + pinned JDK 17에서 host 전용 Gradle property 없이 wrapper/CI lane green /
  target benchmark APK의 ProfileInstaller 1.4.1 dependency·merged component 확인 /
  parser pass/fail/missing fixture와 고정 실기기 launcher smoke green / debug-off에서 unavailable UX + 앱 data-plane
  legacy·v2 REST/WS·device registration **0** / gate를 우회한 Activity 재생성·process cold-start·FCM token/message callback·
  notification intent의 app-owned side effect 0 /
  기존 37 unit + 1 instrumented 테스트 무회귀. S3/S4는 별도로 legacy **소비 코드 0**을 증명한다

> R8 lane을 S11로 미루지 않는 이유: kotlinx-serialization + R8은 keep 규칙 누락으로 실제로 깨지는 조합이다.

### S1 — 기반 계약 (identity · cache · KRX deny · push admission)
- **WireJson**(`ignoreUnknownKeys=true`, `coerceInputValues=false`, `isLenient=false`, `explicitNulls=true`, 필수 필드 기본값 금지) ⊥ **StorageJson**(qualifier 분리)
- process-scoped coroutine **`AuthTokenProvider`**를 REST·WS·Graph·free snapshot·알림·entitlements·push registration이
  공용한다. token snapshot은 `(uid, authGeneration, token)`이며 current token 취득과 forced refresh를 UID별
  single-flight로 합친다. await 전후 current UID/generation을 다시 확인해 계정 전환 뒤 결과를 폐기하고,
  동일 rejected snapshot은 refresh/replay를 한 번만 소유한다. refresh가 같은 token을 돌려주거나 이미 reject된 token이면
  다시 replay하지 않는다. 현 OkHttp interceptor의 요청별 blocking `Tasks.await(getIdToken(false))`는 제거하고 transport가
  provider snapshot을 명시적으로 받아 header를 만든다(`NetworkModule.kt:38-52`).
- 인증 transport: Bearer, **GET/HEAD만 401 강제 refresh 후 1회 replay**, mutation 자동 재전송 금지,
  status/Retry-After와 현재 서버 body를 손실 없이 보존한다(snapshot은 `error`, FastAPI 예외는 `detail`).
  서버에 없는 공통 stable `error_code`를 가정하지 않고, endpoint+status+알려진 body 조합 외 403/404는
  `unknownAuthz`/`unknownNotFound`로 fail-closed한다. **D12**: 429는 Retry-After가 없는 것이 정상이며,
  헤더가 있으면 하한으로 존중하고 없으면 jitter backoff하되 terminal로 취급하지 않는다
- backup 제외 `AccessEpochStore`: `(ownerUid,userAccessEpoch,krxCapabilityEpoch,mayContainPremiumData,
  mayContainKrxData,pendingPurge)`를 한 crash-safe control record로 관리한다. 일반 key=`(uid,userAccessEpoch,feature,tab,period)`,
  KRX key에는 `krxCapabilityEpoch`를 추가하고 모든 in-flight가 동일 fence를 캡처한다.
  - same-UID clean cold start는 epoch namespace만 이어받되 `.forcePremium` fresh ACTIVE 전 protected read/render는 0. 미정산 선행 복구 의도가 있는 재시작은 동결 후 14번의 은퇴·정리 정책을, 일곱 제어 키가 모두 없는 시작은 동결 후 16번의 명시적 복구 이행을 따른다.
    UID 불일치·불완전 teardown journal은 새 epoch를 먼저 persist하고 old namespace를 purge한다
  - protected/KRX 첫 write 전에 해당 `mayContain*Data=true`를 먼저 persist. teardown은
    `새 UUID + old namespace pendingPurge persist → runtime cancel → old namespace purge → journal clear` 순이며 각 crash 경계를 재실행한다
- **`PremiumAccessCoordinator`가 D23 sealed state를 소유**하고 `/api/entitlements`의 200 stable/pending,
  protected REST의 403/503 재확인 신호, WS `premium_required`, 로컬 purchase/restore 신호를 한 reducer로 직렬화한다.
  일반 REST 403은 `.forcePremium`을 촉발할 뿐 단독으로 free 전이를 확정하지 않는다. fresh stable false 또는
  WS `premium_required`의 확정 거부만 user/KRX epoch rotate·persist → topic/bootstrap/graph cancel·purge →
  Root free로 전이시키며 로컬 `true`가 재개방하지 못한다
  - refresh intent를 분리한다: `.ifStale`(10초 client debounce), `.forceEntitlements`(debounce만 우회),
    `.forcePremium`(`fresh_premium=true`, 서버 premium cache도 우회). cold start 최초 grant,
    purchase/restore, protected REST 403, WS `premium_required`, premium push tap은 `.forcePremium`; 일반 foreground는 `.ifStale`,
    KRX-only rejection은 `.forceEntitlements`를 쓴다. pending retry는 원 요청 mode를 보존하며 premium 판정 pending을
    ordinary mode로 약화하지 않는다
- UID namespace, migration journal, `UserScopePurger`/`CapabilityScopePurger` 인터페이스와 **Android 백업 제외 규칙**을
  먼저 만든다. backup 가능한 순수 사용자 의도는 전용 DataStore 파일에만 두고 token/capability/epoch/cache/journal/tap과
  물리적으로 분리한다(D27). 이 단계에서는 아직 소비자가 살아 있는 legacy rate/graph store를 삭제하지 않는다(§9의 슬라이스별 소유권)
- **purge 2종 분리**: ① `UserScopePurger` — logout / 계정 전환 / 계정삭제 시 전체 **domain/user data**(세션 메모리 그래프 관측 기록기·복구 요청 포함, 동결 후 7번). 단 active
  `DeletionPending`/deletion request+phase와 완료되지 않은 access/push/purge journal은 purge 대상이 아니라 작업을 지키는 control-plane이며,
  각 전용 finalizer만 마지막에 clear한다. ② `CapabilityScopePurger` — KRX 권한 철회 시 **KRX server-derived 범위만**(시세 행·그래프 series·live 버킷·settings/history 응답 cache·pending tap). source raw preference는 보존하며 철회가 사용자 전체 데이터를 지우지 않는다
- Entitlements repository — `krx_visible` 단일 신호. 정책명은 **첫 확인 전 deny-by-default + 동일 UID/`userAccessEpoch`/`krxCapabilityEpoch` 안에서 시간 만료 없는 last-known grant**다:
  새 UID/프로세스의 runtime grant는 false, stable true는 visible, 같은 두 epoch의 판정 불가는 메모리의 마지막 stable 값을 **시간 만료 없이 유지**하고, 200 응답에 실린 `krx_visible`은 pending이어도 즉시 적용,
  stable false/WS `krx_entitlement_required`/UID 변경은 즉시 false + KRX capability epoch rotate + capability purge.
  premium/UID 변경은 user epoch도 rotate한다. grant는 디스크에 영속하지 않는다
  - KRX false teardown은 **edge-trigger + idempotent**다. 현재 grant가 열려 있거나 `mayContainKrxData=true`이고 unfinished journal이
    없을 때만 새 capability epoch를 1회 rotate해 `pendingPurge`를 persist한다. 기존 `pendingPurge`가 있으면 같은 old namespace purge를
    재개할 뿐 추가 rotate하지 않고, already-hidden clean false→false는 epoch/journal/cache write 없이 no-op이다
  - `.ifStale` 10초는 **권한 TTL이 아니라 stable-success 중복조회 억제창**이다(만료값이 아님 — iOS `freshnessTTLSeconds` 동일 의미)
- **KRX deny-by-default**: registry capability, DTO sanitizer, pre-cache 필터, UI·접근성 제외, late-response 필터
- **push coordinator 실설치(D21)**: `release gate ON ∧ auth ∧ 서버 확정 premium runtime ∧ 현재 OS 알림 capability`를
  process/restore마다 재구성한다. 별도 persisted/backup `shouldRegister`를 권위로 쓰지 않는다.
  auth 복원·foreground·permission/channel·FCM token·premium 상태/`userAccessEpoch` 변화에 재평가하고,
  logout·UID 변경에서는 DELETE를 시도한 뒤 local token-registration 상태와 app-owned
  pending tap/event를 지운다. 무료 전환·서버 premium 거부에서는 DELETE 없이 로컬 등록
  intent를 false로 다시 구성해 새 등록을 멈추고 app-owned pending tap/event를 지운다(동결 후 23번). DELETE는 premium과 무관하게 항상 허용한다.
  - token rotation과 unregister/register는 단일 mutex로 직렬화한다. old token DELETE를 best-effort로 완료한 뒤
    current UID만 latest token을 등록하며, late callback은 captured UID/generation이 다르면 폐기한다.
    process death 뒤에도 pending teardown을 새 POST보다 먼저 재개한다.
  - 등록의 503/Retry-After는 hard floor를 지켜 재시도하고 403은 fresh premium 판정 뒤에만 terminal 처리한다.
    현재 `PushNotificationManager.kt:71-77`의 로그-only 실패를 보강하되 delivery profile·registration id·recipient
    binding을 새 wire 계약으로 만들지 않는다.
  - foreground `onMessageReceived`와 tap callback은 현재 auth/premium을 확인하고, KRX family면 현재
    `krx_visible`도 확인한 뒤 local state event/refetch만 수행한다. 실패하면 side effect 없이 폐기한다.
    background/killed visible push는 OS renderer가 먼저 표시하므로 이 검사는 사전 표시 보증이 아니며 SV-1이 정본 방어선이다.
  - logout/free/KRX revoke에서 `cancelAll()`은 이미 보이는 app tray를 정리하는 best-effort hygiene다. v1→v2 update의
    정리는 안드로이드의 패키지 교체 처리가 하고 앱은 부르지 않는다(동결 후 23번).
    broker queue 회수나 D29식 28일 보증으로 해석하지 않는다.

- cold-start 요청 예산: nginx `3r/s burst=20` + `limit_conn 20` / `/ws 10r/s burst=20`(`nginx/conf.d/default.conf:19,25,88-90,116-119`) → 인증·entitlement → 현재 탭 → 나머지 탭 → 알림 → 히스토리 순 지연, single-flight, 비활성 탭 lazy
- **DoD**: 이전 UID/`userAccessEpoch`/`krxCapabilityEpoch` 응답 반영 불가 / 서버 ACTIVE 전
  WS·bootstrap·Graph·FCM 등록·mutation 0 / 200 pending을 premium 전체 INACTIVE로 오인하지 않되 응답의 `krx_visible=false`는 즉시 적용 /
  동일 UID의 기존 grant에서 HTTP 503·최종 401·code 없는/미지 403·decode/protocol 오류가 epoch rotate·hide/purge·push DELETE를 만들지 않음 /
  active/no-grant 양쪽의 pending·실패가 동일 `RecheckSchedule` owner로 합쳐지고 Retry-After hard floor 단축 0 /
  stable/reset/logout/UID 전환/typed reject가 예약을 취소하며 late generation 결과 반영 0 /
  반복 pending `krx_visible=false`에서 KRX epoch rotate·journal write·purge는 최초 edge에만 1회 /
  REST+WS 동시 401이 같은 rejected token에서 forced refresh 1회로 합쳐지고 replay도 각 GET/HEAD 1회뿐 / mutation replay 0 /
  token await 중 A→B 계정 전환·동일 token 재발급·late refresh에서 A header/응답 반영 0 /
  protected REST 403 뒤 fresh entitlements reconcile / fresh stable false·WS `premium_required`만 공통 free 전이 /
  KRX cold-start·UID 변경 hidden /
  명시적 거부(fresh false·typed reject·UID 변경·logout) 시 process-death 첫 protected use 전 journal materialize+purge /
  marker persist·epoch rotate·namespace purge 각 crash 경계 재실행 /
  token rotation·unregister 응답 유실·A logout 직후 B login에서도 current UID token만 등록 /
  foreground alert/tap의 current premium·KRX 실패 시 app-owned local update/refetch 0 /
  background notification은 SV-1 없이는 client가 사전 차단하지 못한다는 integration fixture /
  API 30 full backup과 API 36 cloud+D2D restore에서 allowlisted DataStore만 복원 /
  legacy rate·graph store는 이 단계에서 삭제되지 않음


### S1.5 — 공통 표시 기반
- Graph DTO/domain, prepared builder, renderMode(live · snapshot), `RateSourceRegistry`(wire source/asset · 표시명 · icon/color/precision · 사용 가능 표면 · tab/alert family · KRX 필요 여부)
  - **구현 대응(2026-12-31, 1형)**: 이름이 `RateSourceRegistry`인 한 타입을 두지 않고 속성마다 소유자를 하나씩 둔다.
    사용자에게 보이는 차이를 만들지 않는 파일 배치이므로(개정 절차의 "구현 세부") 요구 자체는 바뀌지 않는다.

    | 속성 | 소유자 |
    | --- | --- |
    | wire source/asset, 탭별 사용 가능 표면 | `domain/model/RateSourceSets.kt` |
    | 은행의 표시명·아이콘·색 | `domain/model/Bank.kt` |
    | 거래소의 표시명·아이콘·색 | `domain/model/Exchange.kt` |
    | 달러선물 행의 표시명과 노출 조건 | `ui/rates/KrxRateRowProjection.kt` |
    | 그래프 이름·선색 | `ui/graph/GraphSeriesStyle.kt` |
    | 거래소·달러선물 알림의 탭·정밀도·KRX 필요 여부 | `ui/alert/SourceAlertTabScope.kt` |
    | 비교·김프 알림의 조합과 KRX 조건 | `data/alerts/ComparisonAlertRowPolicy.kt`, `ComparisonAlertKrxPolicy.kt` |
- **`SourcePreferenceManager` 등가**(순서·표시 영속, 원본 보존 + effective 투영 D17·D18) — **무료 테더 탭(S2)이 소스 순서를 필요로 하므로 S5가 아니라 여기**
- `BankPreferenceManager` v2: known bank code만 dedup, 상대 순서·visibility 보존, Citi는 신규 표시 기본에서 제외.
  KRX는 raw bank preference에 섞지 않고 capability-aware effective row로 주입한다. v1 `fxi_bank_preferences`는 UID
  소유권/backup-restore provenance를 증명할 수 없으므로 **변환 이관하지 않고 v2 UID 기본값으로 재설정**한 뒤 legacy store를 삭제한다
- **공통 rate-row presenter**: 선형 폭(ScalePolicy displayRange 도메인) · 0.5s linear · pulse 제거 · 첫 composition·Reduce Motion snap · ▲▼ cue(0.01, latest-wins, Reduce Motion에서도 기준값 갱신)
- **DoD**: free/premium domain fixture가 같은 presenter contract test를 통과 / presenter가 runtime/network에 의존하지 않음 /
  기존 Bank enum에 거래소·KRX를 편입하지 않음 / upgrade·backup restore·계정 교체 모두 v1 bank preference가 다른 UID로
  귀속되지 않고 v2 default로 수렴. 실제 양 경로 wiring은 S2·S3/S5 DoD에서 확인

> 무료 탭(S2)도 시세 막대를 쓰므로 presenter를 S5로 미루면 재작업이 생긴다.

### S2 — Root 접근 상태 연결 + 무료 실데이터
- `SignedOut → Login only` / `SignedIn non-ACTIVE → 실제 FreeSnapshot`(D23의 최초 표시 예외 동안만 중립 Splash이며 그 Root는 무료 snapshot 조회를 시작하지 않음) / `PremiumConfirmed → premium destination`.
  S10의 `DeletionPending`은 이 일반 non-ACTIVE 분기보다 우선하는 별도 차단 destination이다
  - 현재 `RootScreen.kt:133-144`는 로그아웃 상태에서도 예시 화면을 연다 → 제거
- S1의 `PremiumAccessCoordinator`를 Root에 바인딩한다. S2 종료 시 Topic은 아직 S3이므로 premium destination은
  **내부 전용 unavailable shell**이고 legacy로 fallback하지 않는다. S2와 S3 사이 artifact는 배포 불가이며 S3에서 이 임시 상태를 제거한다
- `GET /api/v2/free/snapshot?tab=&period=`, envelope의 tab/period echo **fail-closed** 검증
- **cache 전 무료 전용 sanitizer**(premium/KRX registry와 독립): rate `(group,source,asset)` allowlist, futures group 전량 폐기,
  duplicate first-wins; graph `(tab,seriesId)` allowlist + point/provenance contamination 검사. 정화된 값만 UID-scoped free cache에 저장
- snapshot adapter는 `in_progress=null`, live bridge/WS/resync 의존 0
- 기준시각 두 값: **as_of basis slot = HH:30**(서버 canonical 기준), **`refresh_not_before` = HH:31:00**(다음 조회 하한)
- 단일 scheduler: `refresh_not_before`(HH:31:00) + per-install/tab 결정적 jitter 10~30초 one-shot, stale backoff 20/40/80 → 300초, **선택 data 탭만 활성**(뉴스=0), 다른 기간 preload는 실제 실패 시만 300초 cooldown
  - fetch 완료 owner만 `nextEligibleAt` 재계산; 탭 활성화/foreground는 저장 deadline 재평가만 하고 backoff를 reset하지 않음
  - stale 응답은 20/40/80→300, 무캐시·fetch 실패는 즉시 300, cancellation은 실패/cooldown 아님
  - fetch scheduler와 독립된 24h expiry wake; 동일 `as_of`라도 새 `refresh_not_before` 반영
- 신선도: <2h 정상 / 2~24h 지연 배지 / 24h+ unavailable. 마지막 유효값 유지, 가짜 fallback 금지
- 5탭 공통 last-tab UID 저장(최초 USD), data 탭별 VM/cache 생존, 4기간 전환·순차 preload, zoom/fullscreen.
  무료 visible-series preference는 premium과 별도 UID namespace, all-off 허용, tether `dxy↔dxy_futures`만 상호배타
- 미캐시 기간 전환은 chart loading/empty이며 이전 기간 chart를 재사용하지 않는다. header/rates만 자기 `as_of`와 함께 sticky 허용
- 무료 알림은 D26의 in-memory preview + 별도 SubscribeCTA만(구조적 no-persist, 구매 후 draft transfer/auto-save 없음)
- **Sample\* 파일 삭제** — 소비자 0이 된 뒤 같은 슬라이스에서 제거
- **DoD**: 탭 순서 **뉴스→테더→달러→엔화→유로**, 최초 선택 달러, UID별 마지막 탭 복원 / 로그아웃 상태 API 호출 0 /
  무료 상태 WS·Graph V2·topic bootstrap·알림 mutation·FCM 등록 0 /
  모든 오염 fixture가 cache 이전 제거 / 24h 독립 만료 / 탭 왕복으로 backoff 우회 불가 / KRX 문자열·데이터·접근성 semantics 0 /
  fake generator 소비자 0. Sample 삭제와 Root cutover는 같은 변경 세트지만 S3 전에는 public artifact를 만들지 않는다

### S3 — Topic 런타임 + FX 수직 슬라이스
- `TopicSessionCoordinator`: desired = `usdt:krw`, `fx:usd-krw`, `fx:jpy-krw`, `fx:eur-krw`, `dxy:spot`.
  KRX hook은 정의하되 desired/bootstrap 활성화는 S6이 소유한다
- subscribe에 `request_id` + Firebase `id_token`, ack 상관, `active_subscriptions`를 최종 상태로 수렴(누적 금지)
- 매 시도는 새 `request_id`를 쓴다. **실제 송신에 도달한 각 시도**가 송신 직전의 단조 시각을 기준으로
  **20초 ACK deadline과 45초 delivery deadline**을 한 arbiter에 등록한다. ACK는 그 시도의 delivery deadline을
  연장하지 않는다(= "절대"의 뜻). 재시도는 이전 arbiter를 폐기하고 **새 송신 시각에 두 deadline을 다시 앵커**한다.
  재시도 가능한 송신 경로 실패·ACK 무응답·`temporarily_unavailable`는 최초 시도를 포함한 **총 3회 예산**을 공유하며,
  송신 전 준비 단계(토큰 취득 등)의 재시도 가능한 실패도 같은 예산을 쓴다. 최초 송신부터 재시도 전체를 묶는
  **별도의 45초 delivery deadline은 두지 않는다**(3회 횟수 상한과 기존 연결·권한·의도·lease 만료 종료 조건은 그대로).
  command 완료는 ACK, topic delivery 완료는 topic별 receive-generation 증가로 증명한다
- 재연결 backoff는 **D3**: linear `2s × attempt ±20%`, 최대 5회, **30초 안정 후에만** attempt 초기화(수신 프레임으로 초기화 금지 — legacy `rates` 프레임 포함)
- 재연결 후 desired set 일괄 재구독(jitter 0~2초). 앱 foreground/background, network change, premium access state/`userAccessEpoch`을
  coordinator 한 곳이 소유하고 연결 종료 시 confirmed/lease/zero-duration 기록은 폐기하되 desired만 보존한다
- lease: `max(0, shortestDuration−180−U(0,60))`에 갱신, `duration 0` = 즉시 재인증(연결·lease_id당 1회).
  `lease_id`/duration 한쪽 누락·음수·overflow는 control frame fail-closed(store 무변). 같은 `lease_id` ACK는 최초
  absolute hard-expiry를 연장하지 않으며 foreground 복귀 시 ping/resubscribe 전에 expiry를 강제한다
- **`dxy:spot` DTO/decoder/store 신규**(작성 시점에는 topic 계층에 없었음 — ✅ 이후 세 슬라이스에 나눠 land: DTO와 decoder 분기는 S3a `32f5994` (`DxySpotEntry`·`DxyTopicMessage`·`DxyTopicData`, `TopicFrameDecoder`의 `dxy:spot` 분기), domain 값과 merge는 S3b `32446fc`(`TopicDollarIndex`와 그 `merge` overload), coordinator 수신은 S3k-1 `4f50b64`(`receiveIndex`)), `type:"update"` 제거(D9), JSON pong(D10), malformed 프레임 격리(D11)
- 오류 행렬:
  - whole request `invalid_token` = token 강제 refresh 후 공유 예산 안 1회, `temporarily_unavailable` = body `retry_after_seconds` 하한,
    `invalid_request`/`request_too_large` = terminal programming error, 미지 request/error = 상태 무변·격리
  - per-topic `topics_disabled`/`unknown_topic`/`topic_unavailable` = 해당 topic terminal/degraded,
    `premium_required` = S1 공통 Rejected 전이, `krx_entitlement_required` = S6 hide+force refresh
  - topic body `retry_after_seconds`와 HTTP `Retry-After`는 서로 다른 typed source로 fixture를 둔다
- REST bootstrap `/api/v2/topics/snapshot?topic=` — UID/`userAccessEpoch` fence + 시도당 10초 monotonic 예산, typed 오류 행렬 적용
  - ⚠️ **REST는 WS와 일부 오류 문자열을 공유하지만, envelope·적용 범위·인증/권한 표현이 달라 WS 오류 행렬을
    그대로 적용할 수 없다.** 위 행렬을 복사하지 말고 이 endpoint의 실제 응답으로 만든다. 아래는 `exchange-rate`
    `52650f6`의 `get_v2_topic_snapshot`·`require_premium`·`verify_firebase_token`을 읽어 확인한 것이며, 줄 번호 대신
    심볼로 적는다(그 파일은 자주 움직인다).
    - `topic`은 **스칼라 필수 1개**(반복 시 마지막 값, 누락 422) → desired 5개는 **논리 호출 5회**. 401 replay가
      하나를 둘로 만들 수 있어 HTTP 송신 수와 같지 않다
    - `topics_disabled`: per-topic이 아니라 **인증 전 endpoint 전체** 404(dormant 분기가 `verify_firebase_token`
      호출보다 앞선다 — 서버 주석이 '첫 실행문 계약'이라고 명시)
    - `temporarily_unavailable`: 503, body `{"error":"temporarily_unavailable"}` — **`Retry-After`도
      `retry_after_seconds`도 없다**(서버 주석:
      분 단위 failover에 5초 재시도는 storm). 위 행렬의 원천 분리 규칙은 그대로 적용된다
    - `topic_unavailable`: **404**, body `{"error","topic"}`. 지원 topic이지만 현재 payload가 없을 때
      (예: `FX_TOPIC_ENABLED` off) — `unknown_topic`(body `error`+`detail`+`supported_topics`)과 **모양으로 구분된다**.
      S6는 prior-grant KRX bootstrap의 404를 body의 `error` 값으로 판별한다(`unknown_topic`=revoke /
      `topic_unavailable`=degraded). 두 응답 모두 L-1 fixture 대상
    - premium: INACTIVE 403 `detail` / PENDING **503 + `Retry-After: 5`**. **인증 인프라 실패도 503 + `detail`**
      (Firebase 미초기화·인증서 조회 실패) → **503은 세 종류**다
    - REST에는 `invalid_token`·`premium_required`·`krx_entitlement_required`가 **없다**. KRX 미자격은 404
      `unknown_topic` + `supported_topics`에서 제거(존재 은닉)
- merge: `(source, asset)` 키, `mergeAt = rate_changed_at ?? timestamp`, **strictly-newer only**, 동일 시각은 기존 유지, 그룹 누락 ≠ 삭제
  — 표시 저장소 규칙이다. 그래프 관측은 이 병합 전에, 기존 권한·세션 검사와 `RateSanity`를 통과한 같은 entry 집합에서 원 시각
  (`timestamp`·`rate_changed_at`·DXY 공급 source)과 전달 topic·경로를 보존해 따로 인계한다. 관측 채택 결과는 사용 가능한 가격
  판정·배달·watchdog을 바꾸지 않는다(동결 후 7번)
- **그래프 관측 연결**(동결 후 7번): WS·REST bootstrap의 일반 시세와 DXY 네 경로에서, 표시 병합이 버리는 재관측·역순 입력을
  포함한 관측 후보를 인계한다. 어댑터는 전달 topic이 아니라 source·asset 의미로 고르며(Tether payload의 은행·인베스팅도 단일
  시각), 원래 topic은 출처로 보존해 topic·source·asset·catalog 매핑을 S4 채택 전에 검사한다. 관측과 연속성 사건은 coordinator
  직렬 scope가 확정한 상태 전이 순서로 동기·비차단 인계하고 ACK·lease 만료·identity retirement·shutdown 경로를 포함한다 —
  입력 Channel 순서와의 일치는 주장하지 않는다. 연속성 사건은 초기·접근 재개, topic별 전달 중단·재개, 인증 실패·회복,
  ACK active set 변화, 연결 생성 실패, 인계 유실, 명시적 취소·접근 봉인·topic purge·기록기 종료를 구분하고 자료 scope·권위
  세대와 epoch 발생 시각을 싣는다(deadline용 monotonic 시각과 구분하며 가격 봉 배정에 쓰지 않는다). 연결 open은 전달 재개의
  증거가 아니고 WS 종료는 REST bootstrap 경로의 종료가 아니다. ACK·인증 회복만으로 과거 공백을 해제하지 않는다. 배선하는
  sink는 즉시 반환·비예외이며 enqueue 실패·닫힘·포화를 조용히 무시하지 않고, 인계 유실은 기록기에 연속성 상실·복구 필요로
  전달한다. 권위 토큰은 지연 작업 차단에만 쓰고, 보존·폐기는 entitlements가 관측과 독립적으로 발행하는 접근 제어 입력을
  따른다(§7 S4 보존·폐기). last-known 복원 seed는 관측이 아니다. KRX 분기는 S6 전까지 소비 0. 소비자(기록기)와 어댑터는 S4
  소유이며 연결 추가(dormant)와 runtime 배선을 분리한다. 관측 연결 구현 전 L-4d 권위 토큰·거부 결속,
  L-4c ACK 적용 경계, L-4f bootstrap 발급 제어의 최종 구현을 대조한다. L-4e grant 전달·재개와 live 접근권한
  철회 검증은 runtime 배선 전에 대조한다(대조 완료 10-08: `R4c/S4/freeze7_record.r1/record_final.r3.md`, 최종 HEAD
  `355af6c`, 종결 조건은 §7 S4 F2 항목)
  - 진행(10-05): **GObs-1** `ffda7b9` — 네 경로 후보 인계(원 timestamp·`rate_changed_at`·DXY 공급 source·topic·경로),
    입력이 허용된 원 use의 `TopicUseAttribution`·WS 회차 귀속, 일반 시세 후보의 KRX 제외, sink 결과의 누적 유실
    상태(`graphLoss`), 기본 `DormantTopicGraphSink`. 계약 GOBS-01~19.
    **GObs-2a** `4233c4a` — 연속성 사건(`TopicGraphInput.Continuity`, 같은 sink·순번)과 `wallClock`. 권위 시작
    (INITIAL·ACCESS_RESUMED, 같은 grant에서 lifetime이 바뀐 새 use는 옛 권위 종료 뒤 재개), (topic, 경로)별 공백과
    첫 유효 후보의 DELIVERY_RESUMED, 캡처한 귀속으로의 AUTHORITY_ENDED(철회·교체[+TOPIC_PURGED]·identity·premium·
    사용 보류 — 보류는 세션이 처음 보는 지점에서), HANDOVER_ENDED, 유실의 epoch·원 귀속 key. 계약 G2A-01~28.
    **GObs-2b-1** `c30d615` — 전달 중단: WS_ENDED(cause)·CONNECTION_CREATION_FAILED·LEASE_EXPIRED·SUSPECT(실제
    변화만)·DEGRADED·REST_UNDELIVERED(8종). 계약 G2B-08~15.
    **GObs-2b-2** `b5e6501` — ACK 적용 사실(전체 confirmed·rejected, 제거·거절 topic의 WS만 재개방), AUTH_FAILED
    (INVALID_TOKEN·REFRESH_UNUSABLE — 후자는 CMD의 FAILED 기록 직후 동기 callback), 증명 ACK의 AUTH_RECOVERED.
    계약 G2B-01·01b·03~07·14b·15b. 최종 DoD의 관측 다섯 항목은 이 JVM 계약으로 검증했다. 최종 DoD 자체의
    재검증(P3-i 활성화 뒤 실제 purger)은 그대로 남는다
- **topic last-known disk 계약**: 정화·domain 검증을 통과한 FX/Tether/DXY를 서로 다른
  `(uid,userAccessEpoch,topic-kind)` namespace에 저장하고, fresh server premium 승인 뒤 WS/bootstrap보다 먼저 복원한다.
  restored seed는 `refreshingCached/offline` 표시용일 뿐 ACK/delivery 완료·freshness·silence deadline을 충족시키지 않는다.
  현재 session의 strictly-newer live/bootstrap 값이 seed를 이기며, 변경 시 최대 5초 write throttle로 저장한다.
  S6 전에는 KRX/futures를 tether cache 경계에서 폐기하고, S6 이후 KRX를 저장한다면
  `(uid,userAccessEpoch,krxCapabilityEpoch)` 별도 namespace만 사용한다. 일반 tether/FX/DXY cache에 섞지 않는다.
- 최초 delivery watchdog과 지속 staleness를 분리한다. 지속 정책은 D14(첫 유효 Tether delivery 뒤에만 45초
  silence owner arm, KRX-only/미수신은 미arm, FX 시간 만료 없음), legacy `rates` 무시(I1)
  - **iOS 이탈(의도적, §2.2 기록).** iOS는 빈 tether payload에도 `markTetherFresh()`를 부른다
    (iOS `a36682f`의 `ExchangeRateViewModel.applyTetherSnapshot`, '수신 자체가 생존 증거'). Android는 정화 후
    **사용 가능한 가격이 하나도 없으면 배달로 세지 않는다**(`TopicSessionCoordinator.receive`의 `quotes.isEmpty()`
    되돌림) — D8로 `usd_krw_futures`를 DTO에서 뺀 뒤 빈 스냅샷과 KRX-only payload가 구분 불가라, iOS를
    그대로 옮기면 KRX-only 200이 tether 창을 무장시킨다. D14와 §7 S3 DoD(KRX-only가 Tether delivery·
    freshness를 충족하지 않음)를 따르는 강화이며 새 정책이 아니다. '사용 가능한 가격 존재'와 '캐시 변경
    발생'은 다른 검사다 — merge 결과가 불변이어도 유효한 가격이 있었으면 배달이다
- **저장값 배너 해제(R4-c F2, 의도적 iOS 이탈 포함, §2.2 기록).** "저장된 환율 · 최신 데이터 확인 중"은 현재 표시 회차에서
  세션이 응답을 수락하면 내린다. 응답은 현재 연결의 유효 가격(병합 변경 여부 무관), 명령이 수락한 ACK 또는 분류된 요청
  오류, 적용된 REST bootstrap이다. 해제는 가격·seed 표시·배달·freshness·인증 상태를 바꾸지 않으며, 연결 종료·새 연결
  시도(transport 생성 실패 포함)·owner/grant/신원 경계·적용 lifetime 무효화로 끝난다
  - iOS `a36682f`는 네트워크가 연결된 현재 소켓에서 envelope을 해독하면 type별 본문 수락 전에 연결 상태를 확인한다.
    Android는 기존 적용 검사를 통과한 유효 데이터·ACK·분류 오류만 해제 증거로 삼는다. Opened, legacy `rates`, pong,
    미지원·해독 불가 프레임, 비희망·거절 데이터, 빈·전부 무효 Tether, 미분류·unmatched·늦은 오류는 제외한다
  - iOS는 유효 KRX 데이터 적용으로도 해제한다. Android는 S6 전까지 KRX 구독·데이터 소비가 범위 밖이므로 KRX를 해제
    증거로 쓰지 않는다
  - iOS도 bootstrap 적용으로 해제한다(`ExchangeRateViewModel`의 `applyTetherSnapshot`·`applyFxSnapshot`). Android는
    bootstrap의 기존 grantEpoch·신원·refusal latch·lifetime 적용 검사를 유지한다. 요청 발급 당시 소켓 회차는 요구하지
    않으며, 유효 응답의 표시 효과는 적용 당시 표시 회차에 귀속한다
  - REST DXY는 유효 index가 표시 슬롯을 실제로 교체할 때 해제하고, WS DXY는 유효 수락 자체로 해제한다. iOS
    `applyDxySnapshot`의 strictly-newer 적용과 소켓 확인 경로의 차이를 그대로 따른다
  - iOS는 topic 인증 FAILED 진입 시 전체 topic 데이터를 purge한다. Android는 topic 인증 오류만으로 기존 가격을 제거하지
    않고 control·failure·auth 상태를 갱신한다. F2는 이 기존 차이를 기록할 뿐 가격 제거 정책을 바꾸지 않는다
  - **F2만 적용한 상태는 출시 불가다.** 수락된 오류로 저장값 배너가 내려가도 seed 가격이 남고 topic 배너가 아직 없는
    상태가 가능하다. C2+b-1(canonical snapshot 노출)과 C2+b-3(실패·재검증·재시도 표시)까지 완료·검증해야 하며, 그
    완료도 기존 출시 게이트를 자동 충족하지 않는다
- **탭별 수동 topic 재시도(R4-c C2+b-2a, 의도적 iOS 이탈 포함, §2.2 기록).** 대상은 canonical `manualRetryTopics`와 탭이
  보여 주는 topic의 교집합이다. 등록된 batch 하나가 REVALIDATION command 하나를 만들며, 최초 시도를 포함한 최대 3 attempt의
  예산을 공유한다. lane이 비기를 기다리는 요청은 topic 단위 합집합으로 다음 batch가 되고, 등록 직전에 자격을 다시 검사한다.
  lane이 풀리면 renewal, 자동 재확인, 기존 자동 인증 회복이 수동보다 먼저 나간다. 대상별 종료는 다음과 같다. registration
  뒤 새 수신이 없는 대상의 ACK 뒤 무수신·ACK 불일치·예산 소진(인증 종료가 겹쳐도)은 DEGRADED다. terminal·replay 재거절·
  refresh 무효는 이번 batch가 옮긴 것만 되돌린다. 실행 중인 자동 Tether 재확인을 인계하면 그 정리 책임도 인계하며, 이미 끝난
  자동 Tether 인증 의무는 Tether를 인계할 때만 정산한다
  - iOS `a36682f`는 연결이 없으면 대상이 없는 경우에도 재연결한다(`retryTopicsManually`). 대상이 없고 연결되어 있으면
    아무것도 하지 않는다. Android는 연결 재시도를 C2+a의 별도 경로로 두고, 탭 재시도는 대상이나 열린 연결이 없으면 아무것도
    하지 않는다
  - iOS는 invalid_request 계열 terminal 오류에서 `abortRevalidation`으로 수신 이력이 있는 topic을 HEALTHY로 돌린다.
    Android 수동 batch는 이번에 옮긴 DEGRADED·SUSPECT를 그대로 되돌린다. 수신 증거 없는 상태를 HEALTHY로 가리지 않기 위한
    강화다. 인계한 자동 재확인은 자동 abort와 같은 의미로 정리한다
  - iOS는 송신할 때마다 수신 기준을 다시 읽는다(`pending.receiveGenerations`). Android 수동 batch는 등록 때 읽은 기준을 송신
    대상 계산·ACK 뒤 무수신·예산 소진·늦은 결과 검사에 함께 쓴다. 앞선 시도의 cooldown 중 도착한 수신을 다음 시도가 흡수해
    잃지 않기 위해서다
  - iOS는 수동 재검증이 진행 중이어도 D14 침묵이 오면 `revalidateSilencedTopic`이 SUSPECT로 표시하고 재확인을 시작해
    지연 송신을 예약한다. Android는 수동 batch가 Tether를 가진 동안 자동 재확인을 시작하지 않는다. 같은 delivery 결과에
    소유자가 둘이 되지 않게 하기 위해서다. registration 이후 미수신 결과는 수동 batch가 판정한다. 이미 무장된 D14가 수동 소유
    중 만료되고 batch 종료 처리 뒤 SUSPECT가 남으면, registration 이후 새 수신 유무와 무관하게 수동 소유권 해제 뒤 기존 lane
    우선순위와 현재 권위·topic 조건에 따라 자동 재확인을 처리한다
  - **인증 종료 batch의 회복 재개(R4-c C2+b-2b).** 인증 종료(`authEnd`가 있는 종료 네 종류)로 끝난 batch는 아직 소유한
    대상과 원 registration 기준을 기록한다. 2a의 종료 처리(DEGRADED·되돌림)는 그대로다. 검증된 회복 1건은 기록된 대상 중
    현재 desired이고 거절되지 않은 것을, 남은 renewal·자동 Tether·첫 전달 의무와 한 command·한 예산으로 재개한다. 회복은
    rejection을 열지 않는다. 원 기준 뒤 수신이 있는 대상은 구독 확인만 다시 하고 delivery를 기다리지 않으며 REVALIDATING으로
    옮기지 않는다. 수동 Tether는 자기 delivery 의무가 남았을 때만 자동 Tether 의무를 넘겨받는다. 새 클릭은 실제로 등록한
    자기 topic만 기록에서 넘겨받는다. iOS `a36682f`는 회복으로 명령을 재개하지 않는다(12번 (2)의 의도적 개선)
  - **D14 보류 질문 재개(R4-c D14 보류 단위, 의도적 iOS 이탈).** Android는 topic 인증 FAILED만으로 기존 가격과 D14 창을
    제거하지 않는다. 현재 연결에서 실제 발생했으나 FAILED로 시작하지 못한 D14 질문을 보존하고, 인증을 증명하는 ACK 뒤
    현재 권위·topic·소유권 조건과 기존 lane 순서에 따라 한 번 재개한다. 회복 신호나 refresh가 쓴 RESOLVED만으로는 재개하지
    않는다. 등록 전에 다음 사건이 오면 보류 질문을 지운다.
    - tether 거절·desired 제외
    - 유효 Tether 수신(WS 또는 REST — REST는 수신 세대를 올리지 않고 창만 재무장한다)
    - 재확인이나 수동 Tether delivery를 넘겨받는 command의 등록
    - 연결 종료·권위 상실

    iOS `a36682f`는 FAILED 진입 시 topic 데이터와 freshness 창을 제거하며(`purgeTopicData(.all)`), 서비스 재검증 시작
    자체에는 FAILED 가드가 없다. 이 재개는 등록 전 D14 질문의 보존·재개다. 실제 command의 인증 종료에 대한 기존 credential
    recovery 재개(2b)와는 다르다
- **topic 배너·재시도 표시(R4-c C2+b-3, iOS `ExchangeRateViewModel.swift:499-546`·`OfflineBanner.swift:72-155` 대응).**
  - 순서: Offline → Failed → 저장값 확인 중 → 연결 중 → 재연결 중 → 열린 연결에서만 topic 줄. 저장값 배너가 남아 있으면
    topic 문제가 있어도 저장값 배너가 먼저다(iOS `.refreshingCached`와 같다).
  - 문구(iOS 그대로, 앞이 우선): 인증 FAILED이고 desired topic 있음 "로그인 상태를 다시 확인해 주세요" / desired·TOPICS_DISABLED
    "실시간 시세를 일시적으로 제공할 수 없습니다" / desired·TOPIC_UNAVAILABLE "일부 실시간 시세를 사용할 수 없습니다" /
    DEGRADED "실시간 시세 수신이 지연되고 있습니다". 각 탭이 보여 주는 topic만 본다.
  - "다시 시도"는 문구가 있고 탭의 topic 중 하나가 `manualRetryTopics`일 때 보인다. 클릭은 현재 owner·확정된 탭·현재 줄을
    다시 확인한 뒤 그 탭의 수동 재시도로 한 번만 보낸다. 클릭만으로 줄을 숨기거나 진행 중 표시를 만들지 않는다. 버튼
    이름은 시각 문구와 같다(iOS와 같고, 별도 접근성 이름·알림 없음).
  - iOS 이탈: 탭 scope에 KRX가 없다(iOS는 테더·달러 탭에 KRX 포함). KRX 구독은 S6 범위다.
  - **기기 확인(10-05, 증거 `R4c/C2b/device.r1/report.r2.md`).** F2 저장값 배너의 표시와 사라짐, 오프라인 동안
    premium·가격 유지, 오프라인 cold start의 premium 미표시와 복귀 뒤 자동 진입을 관찰했다. topic 줄 문구와 "다시 시도"는
    운영에서 자연 발생하지 않아 미수집이며, 계약 시험(B3-00~10·09c)이 근거다. 해제 원인·순서는 기기에서 볼 수 없다
- **USD/JPY/EUR 현재가를 topic으로 전환하고 `/api/rates`·legacy WS 소비 제거**. S2의 premium unavailable shell을
  실제 premium Root destination으로 교체한다
- rate consumer cutover와 같은 변경 세트에서 `fxi_cache`의 legacy `rates`·`rates_timestamp`를 제거하고
  legacy rate DTO/repository/VM을 삭제한다. 아직 S7 알림 편집기가 소비하는 `last_bank_*`는 이 단계에서 건드리지 않는다.
  S1에서 만든 migration journal은 소비자 전환과 대상별 legacy 삭제가 확인된 뒤에만 rate target을 committed로 표시한다. 이 표시는 purge journal의 USER 의무 정산이나 R4 최종 DoD 완료를 뜻하지 않는다
- **R4 준비·소비자 전환 판정**: last-known·grant/runtime 연결과 업그레이드 fixture를 검증하고, rate 소비자 전환·legacy 삭제·대상별 migration 증거를 확보한다. 이 단계의 현재 동작 변화·회귀 0을 별도로 검증한다. 운영 purger가 placeholder인 동안 UID/epoch 전환 purge를 완료로 세거나 R4 DoD를 완료로 선언하지 않는다
- **최종 DoD(P3-i 활성화 뒤 실제 purger로 재검증)**: premium 런타임에서 legacy rate API 호출 0 / REST↔WS 경합에서 오래된 값이 최신을 덮지 못함 /
  3회 공유 budget·시도별 absolute 45초(ACK 비연장)·lease-id hard-expiry·30초 안정 후 reconnect reset / server premium rejection 즉시 무료 전환 /
  최초 delivery watchdog과 persistent-silence owner의 중복 resubscribe 0 / KRX-only가 Tether delivery·freshness를 충족하지 않음 /
  same-UID clean cold start는 fresh server premium 승인 전 protected last-known read/render 0, 승인 뒤 정화된 last-known을
  복원해 `refreshingCached`로 표시하고(protected 사용 뒤 재시작의 seed 복원은 동결 후 20번으로 이연) 승인된 동일 프로세스의 오프라인에서는 `offline` 표시를 유지하며, 복원 seed는
  delivery/freshness 증거가 아님 /
  live-wins·5초 write throttle·UID/epoch 전환 purge / Tether payload와 disk cache의 KRX 오염 폐기(D8) /
  표시 병합이 버린 재관측·역순 입력이 관측 인계에 원 시각째 남음 / 무효 가격·검사 실패·KRX 입력의 관측 0 / 권위 종료 뒤 옛
  권위의 지연 관측·사건 0 / sink 실패·포화에서도 merge·배달·deadline 계속 / 관측 연결 전후 배달·watchdog 결과 동일(동결 후 7번)

### S4 — Graph V2 (FX)
- `catalog` + `tab` 전환. catalog `version`은 **String**, tab별 `periods`와 동적 series ID만 소비하고 top-level
  `supported_periods`는 사용하지 않는다. `metadata.domain_*` X축, carry_in, insufficient_history(200 + 빈/부분 data)
- 일반 graph disk key=`(uid,userAccessEpoch,tab,period)`. same UID의 `.forcePremium` fresh ACTIVE 뒤에만 seed를
  즉시 표시할 수 있고, 그 전 Resolving/Pending에서는 읽기·표시 0이다. seed는 server-confirmed freshness가 아니며 online 200만
  freshness를 기록한다. 판정 불가 fetch는 last-good를 시간 만료 없이 유지한다. KRX series는 일반 envelope에서 분리해
  `(uid,userAccessEpoch,krxCapabilityEpoch,tab,period)` cache에만 저장하고 현재 capability 승인 뒤 join한다. 따라서 KRX revoke가
  비-KRX series를 지우지 않으면서도 old KRX namespace를 재개방하지 않는다. `visibleSeriesIds`와 `initializedSeries`를 함께
  UID-scope 영속해 신규 default와 사용자 all-off를 구분한다. 디스크에는 검증·권한 필터·namespace 분리를 적용한 서버 유래 자료만
  저장하고, 앱 관측·재구성 표시 범위·복구 상태는 세션 메모리에 둔다. 캐시 표시를 복구 성공으로 세지 않는다(동결 후 7번)
- topic `(source,asset)`→catalog series bridge(DXY 별도)는 S3 관측 인계를 입력으로 받고, 원래 topic·source·asset·catalog 매핑을
  채택 전에 검사하며 non-finite/비양수/오염 sample을 reducer 전에 제거한다. 표시 저장소(`TopicRates`) snapshot을 관측으로
  재투입하지 않는다(동결 후 7번)
- **1d live-tail 계약**(동결 후 7번에서 재작성): 서버 closed bucket + optional `in_progress` seed, 클라는 진행 중 봉을 만든다.
  600초 epoch 정렬(서버 코드 `graph_v2_intraday._bucket_align`과 동일 — 계약 문서가 아니라 코드 정의)
  - **봉 배정은 관측의 서버 시각으로 한다.** 앱 수신 시각·현재 시각으로 배정하지 않고 관측 시각을 now로 보정하지 않는다.
    어댑터는 source·asset 의미로 고른다: 두 시각 소스(`usdt-krw` 거래소·`usd-krw-futures`)는 의미가 확인된 일반 경로에서
    `(가격, 변경 시각)`·`(가격, 재관측 시각)`을 각자 봉 후보로, 은행·인베스팅은 어느 topic으로 왔든 `timestamp` 하나로
    (snapshot 재전달·다른 source 갱신은 새 관측이 아님), DXY는 `timestamp`+공급 source. 소스별 시각 의미·legacy/fallback 채택은
    해당 어댑터 구현 전 fixture로 확정한다
  - **서버 범위와 검증된 앱 관측 범위를 `(자료 scope, series, 봉 시작)` 단위로 분리 보관**하고, 합친 결과는 표시용으로만 계산해
    다시 입력으로 누적하지 않는다. 저장 시와 렌더 시 seed 병합 규칙은 하나다. 현재 봉 = 채택 seed
    (`bucket_start == floor(now/600)*600`일 때만 fold) ∪ 검증 관측, high/low는 합집합 max/min. 같은 봉에서 채택한 서버 seed들의
    범위는 합집합으로 보존하고, 새 seed나 더 늦은 `sampled_at`만으로 기존 서버 극값이나 정상 앱 관측을 삭제하지 않는다. REST가
    제공하기 전 지난 앱 봉은 보존한 서버 범위와 검증 관측을 유지하고, 서버로 대체된 닫힌 봉에는 이후 도착한 앱 관측을
    재합성하지 않는다. 다른 봉의 응답 누락은 해당 봉의 대체나 복구 완료가 아니다
  - **close**: 현재 봉 close는 해당 봉 검증 관측 중 관측 시각이 가장 늦은 가격, 해당 관측이 없으면 채택 seed close. 동시각 가격
    충돌 규칙은 어댑터별로 고정한다. 이 우선순위는 seed close보다 실제로 최신임을 보증하지 않으며, `sampled_at`을 close 가격
    시각·집계 완료 경계·seed 간 포함 관계의 증거로 쓰지 않는다
  - **타이머**(10초 rollover tick·30초 freshness tick)는 시간축 이동·봉 경계 감지·재조회 예약·선 사용 판정만 하고, 마지막 가격을
    관측으로 넣거나 빈 봉 고저를 만들지 않는다. source freshness는 기본 600초/hana 1200초이고 선 사용 판단일 뿐 현재 봉 관측
    증거가 아니며, 만료만으로 채택한 극값을 지우지 않는다. bucket 600초와 freshness를 같은 상수로 취급하지 않음
  - 기록기는 화면·탭이 아니라 사용자 세션 자료 scope 수명이다. 공통 자료는 scope·series·period·봉 간격 단위로 적용 버전을
    관리해 늦은 응답이 새 버전을 되돌리지 않고, 요청 single-flight는 같은 scope·권한·tab·period 단위이며 서로 다른 탭 payload
    전체를 같은 요청으로 취급하지 않는다. 공유 자료는 각 소비자의 현재 세션·topic·권한 검사를 통과한 뒤에만 쓰며, 한 경로의
    허용으로 다른 경로의 취소를 우회하지 않는다. active period가 1d가 아니어도 600초 live bucket은 누적하고 24시간 창 + 1시간
    여유(총 25시간) 밖은 prune; 렌더는 1d에서만. 장기 응답의 마지막 봉 시각으로 1일 누적을 정리하지 않는다. age-prune 외에
    관측 근거·중복 식별·미복구 봉의 크기 한도를 두고, 한도 초과·시각 이상으로 근거를 버릴 때 복구 상태도 갱신한다. 기록기는
    화면 생성·catalog 도착과 무관하게 허용된 입력을 받고, 아직 매핑되지 않은 입력의 보관 한도와 복구 인계를 정하며, 표시
    저장소 snapshot 재투입으로 대체하지 않는다
  - 350ms trailing publish(리셋 debounce 아님), off-screen은 누적하되 publish task 0, 재노출 즉시 flush
  - **수신 공백이 걸친 모든 봉에 복구 필요 사유를 남긴다.** 현재 seed 적용 여부, 과거 수신 공백 이력, 닫힌 봉 복구 요구를 따로
    관리하고 seed 하나로 공백 전체가 수집됐다고 판정하지 않는다. 복구 요구는 캐시 hit·쿨다운·진행 중·실패·취소로 지워지지
    않으며, 요청 자료 scope·복구 세대·series·봉 구간을 검증해 실제 제공된 봉만 해제한다(최대 `lastClosedTs` 이하 일괄 해제 금지,
    응답 도중 경계가 바뀌어 온 옛 봉 seed를 현재 봉으로 옮기지 않음). 요청 중 새 공백은 새 복구 세대다. 그래프 REST의 실패·부분
    응답·취소는 S4 복구 담당자가 처리한다
  - **보존·폐기**: 기록기는 관측 유무와 독립적으로 entitlements에서 현재 신원·자료 namespace·접근 허용 상태·명시적 종료 사유를
    받는다. 이 제어 입력과 관측·응답 적용은 순서와 세대가 검증되는 한 소비 경계에서 처리한다.
    관측 envelope 자체가 현재 접근을 개방하지 않는다. 자료 namespace와 현재 접근 허용·명시적 철회·기록기 수명을 구분하며
    namespace 불변이나 권위 토큰 변경만으로 보존·폐기를 결정하지 않는다. 확인된 일시 수신 중단은 검증 자료와 복구 사유를
    보존한다. 명시적 premium 취소·사용자 세션 종료는 해당 범위를 재사용 불가로 하고 KRX 취소는 capability 범위만 대상으로 한다
    (D23: 판정 불가·pending envelope은 기존 grant 유지, stable false·typed `premium_required`·SignedOut·UID 교체는 premium 범위 취소,
    `krx_visible=false`·`krx_entitlement_required`는 KRX만, Resolving·Pending(noGrant)·DeletionPending은 protected read/render·요청 0).
    명시적 철회의 epoch 저장이 실패하거나 결과가 미확정이면 일시 공백으로 취급하지 않으며 해당 범위의 read/render·관측 채택·
    신규 요청·재시도·지연 완료 적용을 봉인한다. 영속 정리는 I4의 persist→cancel/purge→journal 완료 순서를 유지하고, 인계 완료를
    실제 purge 완료로 보고하지 않는다. 이 봉인·재승인·정리 재개 계약은 S1 잔여에서 확정·검증하며 그래프 runtime 배선의 선행조건이다(P3-i 전 범위는 동결 후 18번)
  - **복귀 직후** 출처 없는 누적·tip을 무효화하고 첫 발행 전에 한 직렬 실행자에서 재구성한다. REST 대기 중에도 수집을 계속한다
  - rollover 10초 tick, foreground 복귀(≥60초, 30초 cooldown)·WS 재연결 시 resync(첫 연결 제외). 실행·복귀·재연결로 생긴 복구
    요구는 ≥60초 조건·TTL·첫 연결 제외로 소멸하지 않고, 첫 연결 중복 요청을 생략할 때도 초기 요청 담당자가 실패·부분 응답
    이후의 미충족 요구를 이어받는다. 재시도 간격·상한·봉 경계 재조회의 단일 담당은 구현 전 고정한다. 10분 경계 재조회는 활성
    1d 전용이며 D15의 TTL·same-day·장기 자정 갱신은 유지한다
  - **렌더**: 현재 봉만 now까지 연장하고, 시각 없는 최신값으로 고저를 재확장하지 않으며, 무효 구간을 이웃 음영으로 잇지 않고,
    선의 마지막 가격을 음영 입력으로 역류시키지 않는다. 음영 모양은 바꾸지 않고(미결) DXY 음영을 신설하지 않는다
  - **장기(1w/3m/1y) 오른쪽 끝**은 검증되고 선 정책에 맞는 최신값만 쓰고, 출처 없는 옛 tip은 복귀 후 첫 발행부터 제외한다.
    끝점을 now에 두는 것은 현재 10분봉 관측 기록이 아니다. 1일 복구 성공이 장기 REST 요구를 해제하지 않는다
  - **DXY tip**: timestamp 우선, 동시각이면 investing > cnbc > yahoo. 같은 timestamp·source의 가격 충돌은 최초 채택 tip을 유지하고
    충돌 관측을 중복으로 삭제하지 않는다. 서버 row id가 wire에 없어 마지막 tie-break의 완전한 parity는 보장하지 않는다.
    `TopicRates` 병합은 유지한다
- 갱신 2기전 분리(D15), 단일 주입 Clock으로 TTL·same-day·타이머 공유
- **`/api/graph` 및 v1 graph cache 소비 제거**. 같은 변경 세트에서 `graph_cache_*.json`과
  `fxi_graph_preferences`를 삭제하고 v2 graph namespace를 authoritative로 전환한다
- **DoD**: catalog version String·TTL override / catalog에 없는 series 합성 0 / Resolving/Pending의 disk read/render 0,
  same-UID fresh ACTIVE 뒤에만 seed 개방·fresh로 오인하지 않음 / KRX cache 분리 및 capability revoke 뒤 비-KRX cache 유지 /
  은행·인베스팅(통화별)·DXY 어댑터에 iOS 확정 계획(ios `89e866d`) 합성 입력을 원문 입력·기대 결과 그대로 적용해 통과 —
  T02·T04~T12·T14~T21·T23(일반 범위)·T25(무료 회귀)·T26(은행)과 저가 대칭 T05-L·T06-L·T07-L·T08-L·T10-L·T16-L, 추가 경계 입력
  (빈 입력·NaN/Inf·파싱 실패·역순·중복·source 불일치·같은 5초 구간·시계 차이·보관 범위 밖·low>high·진단 로그 on/off). DXY에는
  범위·음영 사례를 적용하지 않고 시각·중복·복구·선 사례만, T21은 catalog가 제공하는 기간에만 적용한다 / 타이머만으로 봉·고저
  생성 0 / 복귀 후 모든 발행에서 출처 없는 옛 tip 0 / 반복 seed 합집합·닫힌 봉 재오염 0 / 명시적 철회·세션 종료 뒤 기록·요청
  부활 0, 철회 저장 실패·미확정 중 read/render·채택·요청 0, KRX 취소만으로 비-KRX 관측 폐기 0, 공유 자료의 소비자별 접근 검사 /
  close 계약·25h prune·크기 한도·off-screen flush·freshness 600/1200의 선 사용 역할 / 23:59→00:00 전이 / 동시 fetch single-flight
  (scope·권한·tab·period 단위)(동결 후 7번)
- **S4·S5·S6 공통 시험 계약**(동결 후 7번): 각 슬라이스에 배정된 T 번호는 iOS 원문의 전체 입력·기대 결과를 승계한다.
  위 추가 경계 입력도 S4·S5·S6의 해당 어댑터마다 적용한다. topic–asset 불일치 / WS·REST 같은 관측 재전달 /
  catalog·화면 전 입력 / 공백 이력≠복구 완료 / sparse 응답·경계 통과 / 크기 한도·미래 시각 / 비동기 purge 완료도
  세 슬라이스의 해당 어댑터에서 검증한다. T21은 catalog가 제공하는 기간만, T22는 장기 교집합·catalog 변경까지,
  T23은 공유 자료의 소비자별 접근 경계까지 포함한다. DXY의 범위·음영 사례 제외 규칙은 그대로 적용한다.
- 진행(10-05~07, 모두 운영 배선 없음):
  **A 요청·갱신** — A1 `0265bdf` catalog·tab 응답의 도메인 경계 · A2a `923c8d0` 타이머 없는 요청·갱신 담당 ·
  A2b-1 `f5f71a6` cold 재시도와 rate-limit 하한 · A2b-2 `74d03ad` fixed_start 자정 갱신.
  **B1 디스크·접근** — B1a-1 `681fac4` 서버 자료의 디스크 envelope 분리·되읽기 · B1a-2 `6fc6e8c` 디스크 저장소·원자
  교체·purge adapter · B1b-1 `9f3cbc1` 접근 게이트 · B1b-2a-1 `1444e21` 디스크 seed로 빈 슬롯 채우기 · B1b-2a-2 `c9deb4c`
  보호 노출과 component 슬롯 · B1b-2b-1 `51e49b5` 채택한 온라인 답의 디스크 쓰기 · B1b-2b-2 `a96f049` 쓰기 경로의
  admission·철회·순서·소유권 계약 · B1b-2c-1 `dae09d5` capability 구성 변경에 맞춘 슬롯 재필터 · B1b-2c-2 `2767b38`
  구성 변경 뒤 온라인 한 번 재확인.
  **B2 선택** — B2a `9c63d5f` series 선택 정책 · B2b-1 `710b7f3` UID별 선택 저장소와 계정 삭제 adapter · B2b-2 `e718260`
  선택 session.
  **C1 화면** — C1-1a `c76cefc` presenter · C1-1b `bc8f2cf` 화면 상태 holder · C1-2a `8a52c03` 인라인 화면 · C1-2b-1
  `1542630` 전체화면 · C1-2b-2 `0aac1c6` 제스처 연결 시험 · C1-3a `d621eea` premium 화면의 FX 그래프 slot과 overlay 배타.
  C1-3b는 C1 변경의 무료 화면 회귀를 기존 증거로 확인해 닫았다. T25 재실행은 C2/F2에 남는다.
  **D 1일 live 봉** — D1 `8c9fe29` 관측·봉 순수 모델(관측 식별·close·tip) · D2 `cf4747c` seed·닫힌 봉 적용(서버와 앱
  근거를 따로 보관하고 표시할 때만 합성) · D3 `046d3fa` 봉별 복구 요구·공백 이력·응답 적용 버전, 자료 25h·요구 24h 창,
  봉 합집합 152·식별 ID 4,096 한도.
  **E 관측 어댑터** — E1 `d11f120` FX Quote→series 관측과 catalog 전 입력 보관(512단위, 넘치면 topic 손실 기록) ·
  E2 `ac8b003` 달러지수 관측과 공급 source 순위(investing > cnbc > yahoo).
  **C2 live 표시** — C2a `fa15bc2` REST 그래프와 D3 상태를 시계 읽기 없이 합치는 순수 projection(1일은 b−24h~b
  slot을 서버 점 우선으로 합쳐 다시 빌드, 현재 봉만 now까지, 신선도 600초·hana 1200초 strict, 장기는 tip rate만,
  달러지수 음영 없음) · C2b-1 `c842ac3` holder가 보이는 동안에만 350ms trailing 마감(리셋 없음)으로 발행하고,
  재노출·시간 사건·새 준비 키는 즉시, 숨김·차단·퇴역은 예약과 결과를 버림 · C2b-2 `6755832` GraphChart 오른쪽 끝
  전달과 표면 가시성 보고(token·STARTED·overlay 없음·viewport 양수 면적).
  **F 기록기** — F1 `cafc9f1` 보존·폐기 순수 reducer(user 종료 sequence가 증가하거나 현재 non-null scope가 보유 scope와
  다르면 series·보관 입력을 폐기하고 응답 하한을 마지막 발급 버전으로 갱신. 새 user 종료 없이 fence나 epoch가 없으면
  자료를 보존. hold·차단·token 교환·admission 거절만으로는 자료를 폐기하지 않으며, 현재 scope 일치·userAllowed·
  입력/소비자별 admission 등 사용 조건이 닫힌 경우에만 사용 0. 낡은 snapshot은 호출 전체 거절.
  scope가 이어지고 입력 owner scope가 일치하는 batch가 사용 조건 때문에 거절되면 매핑된 기존 series에 HANDOVER_LOSS를
  남기고, catalog 전이면 topic 손실을 기록. 응답은 series를 만들지 않음).
  **G v1 정리** — G-a `33fc342` C4 뒤 호출처가 없는 v1 graph 화면·VM·repository·`/api/graph` 서비스·DTO·preference 저장소·
  cache 저장·로드·promotion 제거(실행 경로 변화 0). 계정 삭제의 `clearAllCache()`는 v1 graph 파일을 계속 지우고, §9.1 두 의무와
  manifest 항목은 유지한다. v1 파일 삭제·선택 reset·v2 authoritative 전환(G 설계의 migration)은 F2 runtime과 같은 변경 세트로 한다.
  **F2 dormant** — F2a `6a78e80` 기록기 owner(직렬 mutation과 반환 전 발행, reducer에는 호출 시점 snapshot·현재 fence,
  gate에는 원 fence·lifetime으로 공급자 읽기 뒤 마지막 판정, clock 1회, 소비자별 검증 읽기, 멱등 close; production 생성 없음)
  · F2c-1 `6e6bab8` 연속성 사건(원 owner scope가 보유 scope인 DELIVERY_RESUMED만 의미, admission 미확인. 현재 scope가 보유 scope이고 catalog가 있으며
  보관 입력이 없으면 매핑되는 기존 series에 요구 창 전체 [current−24h, current] RECEIVE_GAP, 아니면 보관), 보관 입력 원순서
  재생(관측은 원 capture 재bind)과 시각 없는 손실 인계(기존 series와 뒤에 생성되는 series에 요구 창 전체 HANDOVER_LOSS).
  현재 fence가 null이라 버린 같은 scope 관측의 손실(F2c 합의 N1)은 F2b에서 고정한다.
  · F2b-1 `8d4d90c` entitlements snapshot의 `userEndInvalidationsFloor`(마지막 user end의 최초 발행에서 그 발행의 무효화
  계산 뒤 고정하고 다음 end까지 유지. 그 end 전에 acquire한 lifetime은 이보다 작고 뒤에 acquire한 lifetime은 이 이상)
  · F2b-2a `f15053f` 기록기 N1(현재 scope가 없어 버린 보유 scope 관측을 거절과 같은 손실로 남기고, 앞선 보관 손실 인계는
  scope 복귀까지 대기), 하한 비교(원 lifetime이 하한 미만인 입력은 손실·재개·topic 손실로 쓰지 않음. 가격 채택은 gate가
  현재 count와 같은 lifetime만 받아 따로 비교하지 않음), `loseTopics`(원 owner scope의 topic별 최대 invalidations)
  · F2b-2b `9656686` topic sink(512단위 FIFO, batch 전체 수락 또는 FULL, 자기 FULL·FAILED를 원 scope별 장부로 입력 하나마다
  `loseTopics` 인계, close·소비자 예외 시 파이프라인 종료, S3 GOBS-20 실제 sink 정상·포화 trace 동등). F2b 설계 합의
  (Codex r1을 4관점 검증과 r2·r3로 줄임)에 따라 coordinator·`TopicGraphLoss`는 바꾸지 않고 coordinator 누적 graphLoss도
  소비하지 않는다. sink와 기록기는 프로세스 수명이고 자료 수명은 reducer 폐기가 맡는다. 한 sink에 coordinator 하나, 기록기와
  gate의 공급자 공유, 같은 fence 철회가 end 또는 invalidations를 올린다는 deliverer 계약은 RT01에서 다시 확인한다.
  · F2d `8c12749` 요청 coordinator의 선택적 recorder(startTab에서만 recorder·1d key·채택된 catalog가 있을 때 그 탭의
  1d allSeries를 등록 자신의 fence·lifetime으로 한 번 capture해 등록에 보관, 성공 완료는 coordinator 채택 뒤·발행 전에
  원 fence·lifetime으로 적용, catalog 채택 발행 직후 `replayPending`, recorder 호출 실패는 호출마다 격리해
  `onEventFailure`로 보고. 복구 요청의 발송·재시도 시점은 RT03/RT05)
  · F2f `2f14da6` 화면 holder의 선택적 recorder(recorder.state는 변경 알림으로만 구독하고 발행 때 현재 소비자의
  fence·lifetime으로 `exposed`를 읽음. live와 합치지 않고 빈 결과도 live로 채우지 않으며, holder는 recorder를
  start·close하지 않음)
  · F2e `169259c` 메모리 purge 대상 `memory:graph_recorder`(DERIVED_HERE·USER 축만, adapter는 시험 fixture에서만 등록).
  adapter가 대상·축·owner·현재 epoch 검증 뒤 공통 직렬 실행자에서 기록기·sink·coordinator 순서로 그 owner의 현재 아닌
  모든 epoch를 정리하고, 현재 fence가 선택된 scope면 Failed. 완료 범위는 기록기 상태·sink 큐와 장부·등록된 복구
  capture이고, 진행 중 요청이 붙잡은 해제 등록·coordinator entries와 protected slots·화면 발행·topic 세션 graph loss
  기록은 runtime 정리 몫이다. 세 보유처의 같은 조립·실행자는 RT01에서 확인한다.
  F2 dormant는 F2e로 끝났다. 다음은 runtime 배선이다(F2 설계 합의 r2).
  · RT03a `543b897` graph REST 송신 guard(운영 `GraphV2Fetching` 구현이 호출자의 owner·guard를 그대로 넘기고, graph 두
  client 메서드가 guard를 transport에 전달해 첫 송신·replay·OkHttp 반복을 송신 전에 거절, coordinator는 필수
  protectedAdmission을 use 검사마다 읽고 보류 증거의 Retry-After를 원순서로 공유 하한에 반영. 운영 생성 없음).
  · U1a `c57528c`·U1b `da833dc`·U1c `8218d02`·U1d `355af6c` 실제 issuer 그래프 통합 계약(18번 (1), 시험 전용,
  PremiumAccessTopicSnapshotTest). 사용자 축 봉인·회전 복구·재승인·P4 보류·stale 해제·확정 손실·불확실, CAPABILITY 축
  보류·불확실·봉인·회전 완료와 보류 해제의 KRX 복원 경로(디스크 쓰기 포트 없는 조립), fence 공개 상태의 옛 완료 적용 0,
  실제 issuer 위 화면 holder의 render 0과 fresh lifetime 재개. 사용자 축 차단은 조정자·기록기 판정도 같은 snapshot으로
  닫으므로 holder 자체 사용 판정은 재개에서만 판별된다.
  · 동결 후 7번 대조(`R4c/S4/freeze7_record.r1/record_final.r3.md`, Claude·Codex AGREE_DESIGN, 최종 HEAD `355af6c`):
  L-4e grant 전달·재승인·보류와 종료의 구분, 같은 fence 보류 왕복의 옛 lifetime 무효, 기록기·sink 귀속과 holder 읽기,
  송신 guard·하한 인계, placeholder 아래 정리 인계를 대조했다. 종결 조건으로 넘긴 것:
  RT01 — 운영 조립·DI와 세 보유처·holder가 같은 snapshot·fence 공급자·직렬 실행자를 쓰는지, `currentAccessFence`의
  종료 의미(같은 UID 신원 변경의 보존·폐기는 종료와 새 grant가 합쳐져 전달되든 따로 전달되든 같은 결과로 운영 배선 전에
  확정), 같은 fence의 철회·복원에 종료나 무효화가 따르는 전달 계약, 조정자와 게이트가 공유하는 하나의 실시간·스레드 안전·비차단
  protectedAdmission 공급자(D23의 Resolving·Pending(noGrant)·DeletionPending 포함), 보류 해소용 제어 조회를 그래프 닫힘이 막지 않음, runtime 정리 4종과 CAPABILITY
  은퇴 시 조정자 메모리 KRX 절반 정리, WS 거절 → issuer 결정 사이 창(issuer 공개가 그래프 무효화 경계이며 세션 권위
  종료와 구분) 전후 시험, 기록기의 catalog 공급자는 현재 범위에서 조정자가 채택한 마지막 catalog, 쓰기 포트가 있는 조립에서
  디스크 supplement seed의 KRX 복원, holder 운영 표시·focus 배선 /
  RT03b·RT05 — 같은 범위 문맥 변경 뒤 남은 복구 요구를 다시 실을 요청의 계기·시점·담당과 문맥 변경마다의 catalog 재요청을
  동결 후 12번 (3)·(4)와 맞추는 일(두 단위 사이 단일 담당은 구현 전 고정) / P3-i — 실제 purger 연결·정산(메모리·디스크
  대상, CAPABILITY 메모리 KRX 절반 포함) / S6 — KRX 관측 소비.
  runtime 앞에 S1 잔여(봉인·재승인·정리 재개)와 동결 후 7번 대조를 게이트로 둔다(F1 설계 합의 r2) — P3-i 전 S1
  잔여의 범위는 18번(실제 issuer 그래프 통합 계약·실제 purger 설계·7번 대조)이며, 세 선행조건은 U1a~U1d·purger 설계
  v3 final·7번 대조 기록으로 충족했다(10-08). T25는 공용 GraphChart 회귀만 C2b-2에서 확인했고 나머지는 F2에 남는다.
  실제 purger를 포함한 S4 최종 DoD 재검증은 P3-i 활성화 뒤에 하고, F2에서는 placeholder purger 아래 회귀 0만 본다.
  · RT01 runtime 조립과 정리 포트(dormant): A1 `6c6cadb` 같은 data scope에서도 새 USER 종료를 보면 조정자 메모리 은퇴,
  A2 `e531e10` 계정 삭제 admission 저장소와 그래프 protectedAdmission 공급자, A3 `be8bf74` 그래프 runtime 조립·fence
  bridge·catalog 공급자와 조정자 close·sink 지연 시작(운영 factory·startup·route 연결, 전달자 fan-out, TopicRuntime 주입은
  cutover 몫), B1 `f2185c0` topic graph loss의 scope별 독립 장부와 선택 정리, B2a `b31f3b0` 끝난 USER data scope 선택 은퇴,
  B2b-1 `72693f4` 끝난 KRX capability epoch 선택 은퇴, B2b-2 `224be58` KRX capability 은퇴가 쓰기 작업의 KRX 후보를 store와
  함께 철회, B3 `6566768` runtime 정리 포트가 coordinator 정리 뒤 holder의 USER 선택 은퇴 또는 CAPABILITY 상태 재발행을 수행.
  · RT03b 복구 요청(dormant): 0 `7b4c490` 요청 snapshot 출처 표지(같은 scope의 새 use가 옛 catalog·failure를 읽지 않음),
  1a `d0ce86a` recorder가 한 탭 1d의 보존 창 내 닫힌 봉 요구·매핑/인계 대기 및 접근·catalog 상태를 변경 없이 답하는 질의(현재·미래 봉 요구 제외), 1b `1c6efb3` recorder가 있는 조정자의 1d cold 사다리를
  (data scope, tab) 복구 예산으로 흡수, 2a `4df3ebe` recorder가 있는 조정자는 새 USER 종료 없이 이어지는 같은 data scope의 ContextChanged 통지만으로 catalog를 재요청하지 않음,
  2b `ca2dcb9` 복구 회차의 tab 발급 앞에 catalog 확인 단계를 둠(성공 수신 보장은 없으며, 확인 종료 뒤 같은 scope 문맥 변경으로 catalog가 사라져도 재확인하지 않는 한계 유지), 3a `45d6708` RT05 계기가 1d 복구 예산을
  재개·재개방·최초 개방, 3b `86facb4` P7 permit 공급자를 주입한 구성에서 복구 회차가 직접 발급하는 자동 요청은 permit이 허락할 때만 발급·송신(미주입 구성은 P7 검사 없음; 운영 publisher·조립 배선은 cutover 몫).
  위 RT03b·RT05 종결 조건의 단일 담당은 이렇게 고정했다: 복구 예산과 회차는 요청 조정자(RT03b), 계기는 시간 경로(RT05).
  · RT05 계기·시간 사건(dormant): a `06c4c1c` foreground의 10초 tick과 복귀에서 600초 봉 변화를 감지하면
  보존·시간 사건과 공개 문맥의 경계 계기를 전달(복귀는 봉 변화가 없어도 보존·시간 사건, 30초 tick은 시간 사건만).
  b `323437f` 공개 문맥이 있는 60초 이상 복귀와 foreground에서 관찰한 세션의 새 Connection이 복구 계기를 냄
  (생산자가 처음 관찰한 Connection 제외, 두 계기는 30초 cooldown 공유; background에서 관찰한 Connection은 복귀 때 재전달하지 않음).
  · RT07 `43b72d8` §9.1 v1 graph cache와 graph 선호 저장소를 대상별 journal로 은퇴시키는 migration(dormant). 대상마다
  기록된 단계부터 재개하고, 삭제는 decode 없는 물리 sweep이며 다시 읽은 목록이 비어야 완료다. 운영 readiness 구현·
  startup 실행·backup 제외는 cutover 몫이다.
  · 통합(dormant): INT-a `66e059d` graph 요청의 owner 확인을 운영 인증 위에 둠, INT-b `3645a04` 실제 issuer·운영
  protected client 위의 cold start 예산 준비 harness.
  · critical cutover: dormant 준비 P1 `b8f7fd7`·P2 `f97373a`·P3a `28a5662`·P3c `3ea0b6f`·P3b `2343273` 뒤 운영 배선
  CC1 `145e155`·CC2a `69ba821`·CC2b `007cdef`·CC3 `04d094e`·CC4a `0114d37`·CC4b `a52ecec`·CC5-1 `a299092`·CC5-2 `671e51a`·
  CC5-3 `12df28e`·CC5-4 `9cf3079`. CC5-3부터 armed 프로세스의 premium FX 탭이 graph REST·cache를 쓰고, CC5-4부터 graph 초기화 뒤
  v1 graph 파일을 은퇴시킨다(배포·공개 arming 아님). D8 `095adf5` v1 graph 잔재 제거.
  · 인수: 운영 조립 인수 하네스·필수 CI job `83a16ea`, C01 묶음 `9785df7`…`553f760`, C02 (b′) 계량 `26ccb45`…`e3073f6`, 추가 검증
  `0a1adf2`·`d3349e9`·`5a8e801`. CUT-C01은 조건부 통과(사용자 결정 B·r2 — PASS 18, 조건부 예외 승인 10, P3-i 뒤 검증 의무 2;
  개별 예외 12건·구조적 제외 5건은 PASS가 아니다; 대응표 `R4c/S4/cut_c01_final_progress.r2/c01_mapping.md`). CUT-C02는 최종 후보
  `5a8e801`의 CI 계량 13행 통과(L1c는 결정 A로 조건부 제외 — S6 KRX 구독이나 FORCE_ENTITLEMENTS 직접 호출자 추가 전에 재판정).
  CUT-C03(실기기 SM-F711N)은 조건부 통과 — PASS 후보 5건(Hilt·Context 경로, 프리미엄 화면 회귀, v1 graph 파일·선호 삭제 완료,
  크래시 미관측, T25 무료 화면 회귀), 관측 한계 개별 예외 4건(generation 교체·watchdog 동등성·부분 중단·Crashlytics 전달,
  PASS 아님; 근거 `R4c/S4/cut_c03_run.r1/result.r2.md`·`R4c/S4/cut_c03_run.r2/result.r2.md`, 판정 합의
  `R4c/S4/cut_c03_final_agreed.r1.md`). T25 PASS는 화면 회귀 범위이며 iOS T25 원정의의 데이터·요청 불변성 전체 PASS가 아니다.
  이로써 S4 소비자 cutover 인수는 조건부 통과다.
  남은 것: P3-i(실제 purger·지속 저장 활성화 뒤 B01·B02·B03·A02 purge 분기 검증), 3e(시계 주입 — T01·T02·T04 예외의 종결
  조건), C01·C03 개별 예외의 후속·종결 조건, 공개 arming·release 게이트.

### S5 — 테더 탭
- 거래소 5 + 참조(kb·hana·investing) 시세 (preference는 S1.5에서 도입, 여기서 테더 표면에 연결)
- 테더 Graph — **1d만이 아니라 catalog가 제공하는 전 기간(1d/1w/3m/1y)** 소비. 1d 다중 series 성능 검증
- **DoD**: Graph → 시세 순서와 S8/S9용 안정 insertion slot / 거래소5+참조 effective projection /
  catalog 전 기간 동작 / 거래소 5종 각각에 합성 입력 T01·T03·T03-L과 해당 경계·복구·극값 보존·권한·기간 전환 사례(T02·T04~T12·
  T14~T16·T19·T21·T23, 저가 대칭 포함)를 적용해 통과, 테더 참조(은행·인베스팅) 행에 단일 시각 T17·T18, 비-KRX 공통 series 두 탭
  일치(T22 비-KRX 부분 — 1일과 장기 교집합·catalog 변경 포함), `dxy_futures` REST 전용(T24), 무료 snapshot 회귀(T25). 장기 거래소 series는 catalog 구성을 따르고 없는 series를 합성하지
  않는다(동결 후 7번). **성능은 판정 가능한 명제로 고정**: 고정한 실기기·빌드·fixture에서 1d 11-series 전체 표시 상태로
  실제 `MainActivity → RootScreen` 진입의 premium 목적지를 거친 Tether 경로를 사용하고 운영 계정·운영망에 의존하지 않는 benchmark-variant 전용
  deterministic fixture로 같은 11-series/period/clock을 공급한다. public release에는 fixture action·payload·우회 branch가 0이어야 한다.
  benchmark fixture root의 상위 semantics에 `testTagsAsResourceId=true`를 켜고 Tether 탭·기간·스크롤 대상에
  중복 없는 stable Compose `testTag`를 부여해 UIAutomator resource selector로 각각 독립 측정한다.
  각 여정은 `CompilationMode.Partial(BaselineProfileMode.Disable, warmupIterations=3)` + `StartupMode.WARM` +
  **측정 5 iterations**로 고정한다. 각 여정의 benchmark invocation을 thermal `NONE(0)`에서 **3회 독립 실행**하고,
  run별 Macrobenchmark `FrameTimingMetric.frameOverrunMs` P95/P99 중 각각의 중앙값을 판정값으로 쓴다.
  절대 목표는 모든 여정이 **`median(P95) ≤ 0.0ms ∧ median(P99) ≤ 8.33ms`**인 것이다. v2.0.0의 완료조건은 이 목표의
  통과가 아니라 아래 'v2.0.0 성능 조건'이다. `frameOverrunMs`는
  실제 display deadline을 이미 반영하므로 120Hz의 8.33ms를 다시 빼거나 60Hz로 낮춰 기준을 완화하지 않는다.
  각 run의 P95는 그 run frame 95%의 on-time 여부를 나타내며, 세 run 중앙값은 run 간 noise를 제어한다.
  P99 중앙값은 대표 tail 99%가 deadline 뒤 한 120Hz interval을 넘지 않게 한다.
  각 tag의 UIAutomator lookup 정확히 1건, 기대 화면 상태와 action 완료·`frameCount>0`을 함께 assert해
  bridge/tag 누락·selector miss·무프레임 false-green을 막는다.
  이를 “dropped frame 0”으로 바꿔 쓰지 않는다.
  고정 SM-F711N 실기기의 model/build fingerprint/OPENED posture/120Hz가 개정된 현재 기기 계약(:1052-1056) 및 그 계약으로 새로 봉인한 S0-f evidence와 다르거나
  thermal throttling·metric 누락이 있으면
  해당 run을 무효화한다. 여정별 최대 5회 시도 안에 3개 유효 run을 얻지 못하면 환경 gate 실패이며 무한 재실행하지 않는다.
  각 유효 run 사이에는 thermal `NONE(0)` 복귀를 기다리고 세 여정을 한 invocation으로 묶지 않는다.
  JSON과 Perfetto trace를 보존하고 checked-in parser가 threshold를 실제 process exit 실패로 연결한다.
  `dumpsys gfxinfo framestats`는 실패 triage에만 쓴다.
  **v2.0.0 성능 조건(동결 후 21번)**:
  · 출시 후보의 source를 측정 전에 고정하고 S0-f 재봉인 1회와 정식 측정 1회를 한다. 위의 유효성 조건은 하나도 줄이지
  않는다. 유효한 정식 측정은 장부가 `complete`로 끝나고 세 여정의 유효 run 3개씩을 담은 manifest가 판정기 검증을
  통과한 것이다. 이때 verdict fail(종료 코드 1)은 목표 미달의 보고이며 그것만으로 공개를 막지 않는다. 행동 실패·시도
  소진·중단도 종료 코드는 1이지만 유효한 측정이 아니고, 종료 코드 2는 증거 결함이다.
  · 첫 유효 정식 측정의 값만 쓴다. 유리한 수치를 얻으려고 다시 재지 않는다. 유효한 측정을 얻지 못하면 원인과 기록을
  남기고 사용자에게 별도 승인을 받은 뒤 다시 잰다.
  · 여정별 `median(P95/P99)`와 절대 목표까지의 거리를 보고한다. 기간 전환의 마지막 프레임 누락 등 집계의 한계도 함께
  적는다. 사용자가 이 결과를 보고 받아들일 때만 S5의 성능 항목을 닫는다. 수용 기록에는 후보 source commit, manifest
  SHA-256, 사용자가 본 보고서와 사용자 답변 원문을 함께 봉인한다. 받아들이지 않으면 공개를 보류하고 개선이나 계획
  개정을 다시 정한다.
  · 수용은 측정한 후보에만 유효하다. 공개 후보의 source나 성능 관련 빌드 입력(version catalog/lock, production
  dependency graph, R8 rules)이 달라지면 수용은 무효이고, 새 후보를 재서 다시 묻는다.
  측정한 후보의 evidence manifest에 **source commit SHA, target benchmark APK SHA,
  macrobenchmark test APK SHA(선택자·action 포함), fixture payload SHA, checked-in parser SHA,
  macrobenchmark harness dependency lock/resolved graph SHA, Benchmark/UIAutomator/ProfileInstaller version,
  target production dependency graph·R8 rules SHA, device fingerprint·preflight, 결과 JSON·Perfetto trace**와
  여정별 `median(P95/P99)`를 이름이 구분된 필드로 봉인한다. 사용자가 수용한 manifest의 여정별 `median(P95)`·
  `median(P99)`가 다음 업데이트의 회귀 기준값 **`B95`·`B99`**이며, S5의 절대 목표를 바꾸는 데 사용하지 않는다.
  최종 Graph→시세→거래소 가격알림→김프→비교 순서는 S9에서 검증
- **진행(2026-10-13, 근거 `R4c/S5/`)**
  · S5-1 `1096d68` 테더 topic 관측을 그래프 기록기에 연결. 거래소5는 재관측 timestamp와 rate_changed_at을 각각 관측
  후보로 내고, rate_changed_at이 timestamp+5초 이상이면 그 후보만 버리고 현재 봉에 TIME_ANOMALY를 남긴다. 같은 topic의
  kb·hana·investing USD 행은 `<source>.usd`(timestamp만), 매핑은 tether 1d catalog exact allowlist다. 거래소5 각각
  T01·T02·T03/T03-L·T04·T06/T06-L·T07/T07-L·T10/T10-L, recorder 경로의 T08/T08-L·T11(capture·미응답 부분)·
  T12(recorder 부분)·T14·T15, 참조 T17·T18, T19(거래소5·참조3·hana USD/JPY/EUR), T23 테더 부분.
  · S5-2a `24b1710` 테더 탭 holder·화면 연결과 시세 뒤 순서 고정 slot. catalog 4기간 채택·합성 0, T17·T18,
  T22 비-KRX 부분, T24, 거래소5+참조 effective projection.
  · S5-2b(시험만) `6a28918` 거래소5 각각 T05/T05-L·T09·T16/T16-L, T21 장기는 catalog가 제공하는
  bithumb 1w·3m·1y, 600초 strict 경계는 거래소5 각각의 1d와 bithumb 장기.
  `e8b6b76` T11 요청 조정자 부분: 거래소5 각각 진행 중·부분 응답·다음 활성 주체, 대표 gopax에서 실제 복귀·
  cache hit·disk seed·복귀/재연결 cooldown·Retry-After floor·503·철회.
  `1c85f59` T12(로그아웃·UID 교체·premium 상실·KRX 취소 대조)는 한 fixture의 거래소5 각각을 단언,
  화면별 접근은 대표 1회, purge 뒤 runtime 정리도 검증.
  · S5-3 `cbaad54` T25 무료 회귀의 단위 시험과 에뮬레이터 화면 회귀. 실기기 화면 회귀(D1, 2026-10-13 SM-F711N)는 무료
  테더 표면(기간·시리즈·전체화면·확대·탭 왕복·백그라운드 복귀 뒤 상태 유지, 크래시·ANR 0) 범위의 PASS 후보로 기록했다.
  요청 수·여러 10분 경계를 포함한 U2 전체의 실기기 재현은 아니다. 어느 결과도
  iOS T25 원정의 전체 PASS가 아니다.
  · S5-4 준비(사용자 GO 전 범위): `67f6fb6` A 테더 benchmark fixture를 benchmark 소스 세트 asset 한 곳에 동결
  (1d 11 series×144점+현재 봉, 1w 5 series×180점, 11-series 선택 seed)하고 실제 holder에서 11→5→11 표시를 검증.
  `be9ea33` B 판정기가 유효 run마다 행동 기록(selector lookup 정확히 1회·시작/끝 상태·action·scroll 이동)을 요구하고,
  behavior-failed attempt는 S5·S11 모두 지표와 무관하게 fail. `4f04f7d` C 페이지 스크롤 container tag
  `premium_page_scroll`과 resource-id bridge를 에뮬레이터에서 실증(lookup 1건·기간 click·스크롤 이동/복귀).
  `fcbb6e8` D 세 측정 여정의 Macrobenchmark 소스(컴파일 검증뿐, 실행 전).
  · S5-4 E(사용자 승인 범위: 로컬 ON artifact 생성·fixture runtime·Root 연결·행동 기록 writer, 2026-10-14):
  `7a05035` 1a 실패 terminal 보고서와 판정기, `f165aa8` 1b 기기 계약 개정(새 펌웨어 fingerprint), `ce990c5` 2 graph
  시계 바인딩, `3d3e2dd` 3 인증 사용자 관찰 port, `1cc213a`·`26e2842`·`2d4735c`·`4594543` 4a~4b s5Benchmark build
  type·loopback fixture runtime·자기 검사, `d78d250` 4c fixture APK 패키지 검사기와 CI, `36d6e6f` 4d-1 fixture 시세 행·
  여정 탭 읽기(에뮬레이터 dry-run 봉인 통과), `8438a43` 5 행동 기록 writer(슬롯 배정·실패 기록·호스트 시험),
  `b71e967` 6a attempt ledger와 manifest·실패 보고서 조립기, `1f386c6` 6b 정본 입력 산출기, `225d1b0` 6c 기기 runner
  (가짜 기기 시험뿐, 실기기 실행 전). S5 밖 `8b7de72`는 cutover acceptance 다섯 곳(B06a·RT01-A03·RT03b-Q05d·RT01-H01a·RT01-A04 두
  변형)이 관측을 끝까지 기다리게 한 하네스 대기 조건 수정이다(단언·예산 불변).
  · S5-4 slice 7(2026-10-15): 새 펌웨어 S0-f를 고정 SM-F711N에서 clean source `a074f3c`로 봉인했다
  (`launcher-smoke-a074f3c-r1`, 도구·검사기 pass, 설정·임시 패키지 복원). 무선 adb·USB 분리 상태였고, 기존
  `com.jay.fxi` 설치는 사용자 선택으로 제거했다.
  · S5-4 slice 8(2026-10-15): rehearsal `s5-9d39ad4-rh1`은 tab-entry 5회가 모두 invalid로 분류되어
  attempts-exhausted로 종료했다(period-switch·scroll 미실행). 이 검토에서 파서와 thermal 대기 구현의 두 결함을 확인했다.
  `6202cf1` 8b — 파서가 결과 JSON `context.compilationMode`(self-instrumenting test APK 자신의 ART 상태)를 대상 앱의
  Partial 컴파일 결과로 오해해 모든 결과를 거부했다. 그 검사를 지우고 Partial은 `warmupIterations`로 확인한다.
  `23bbe3f` 8a — DoD의 '유효 run 사이 thermal NONE(0) 복귀 대기'를 runner가 구현하지 않았다. attempt마다 900초
  예산 안에서 폴링하고 `thermal-waits.jsonl`에 기록한다(대기는 attempt를 판정하지 않는다).
  정식 측정 `s5-23bbe3f-r1`(source `23bbe3f`, 9 attempt 모두 valid, thermal 대기 9회 모두 0)은 complete·verdict
  fail이다: tab-entry median P95 41.24 / P99 42.70 ms, period-switch 34.69 / 34.81 ms, scroll 12.98 / 15.23 ms
  (합격선 P95 ≤ 0.0, P99 ≤ 8.33). 계획대로 golden 없음·통과 목적 재실행 없음·기준 유지로 S5 미완료다. 원시
  Perfetto trace에는 폰의 Wi-Fi 사설 IP가 시스템 trace 표시로 들어 있어 비공개로 보관한다(serial은 없음).
  · 원인 분석(trace·코드·측정 정의, 반박 검증 포함; 확정 아님): tab-entry에서는 탭 전환의 `pager.scrollToPage` 경로와
  일치하는 프레임 밖 강제 재측정(11.8~14.3 ms)이 관측됐다(호출 스택 증명 없음). 다음 프레임의 전체 시작 지연은
  17.8~25.7 ms이며 큰 지연 프레임의 가장 큰 성분이다. 여기에는 앞선 프레임 작업과 원인 미확인 시간도 포함된다. period-switch에는 클릭
  처리와 그래프 표면 재생성이 관여하며, 전환 프레임의 deadline 초과량은 22.45~37.03 ms(중앙값 31.99)다.
  그래프 기록이 3회 일어난다. 모든 여정에서 반복의
  첫 RenderThread 프레임의 `eglSwapBuffers` 안에 D-state 대기 약 3~4.5 ms가 관측됐다(전체 호출 시간과 구별).
  확인한 press 프레임에는 Runnable 대기도 0.4~2.3 ms 포함된다. 원인은 미확인이며 높은 클럭에서도 남는다.
  이 첫 프레임 비용을 줄이지 못하면 전환 여정의 P95 ≤ 0은 매우 어렵다. scroll 프레임의 약 89%는 측정 블록 안의 맨 위로 되돌리는 스와이프(늘이기
  오버스크롤)에서 나온다(여정 설계 문제). AndroidX 1.4.1 FrameTimingMetric은 tab-entry에서 프레임 12개를 조용히
  빠뜨렸다(다시 세어도 판정은 같다).
  · 계약·UX 중립 개선 후보 평가(2026-10-15, 근거 `R4c/S5/s5_4e/s9_perf_fix/`, 제품 코드 무변경): 후보마다 설계 1건과
  반박 검토 2건을 거쳐 Codex와 합의했다. F2(탭 전환 `scrollToPage` → `requestScrollToPage`)는 프레임 밖 재측정을 같은
  마감의 다음 프레임 안으로 옮길 뿐이라 S5 지표 개선이 예상되지 않고(설계의 1~2.5 ms 추정을 반박 검토가 trace로 0, 소폭
  악화 가능으로 재평가), drag 중에는 가드가 필요하며, 탭 복귀 때 목록 스크롤 위치가 달라지는 UX 변화가 코드 분석으로
  드러나 불채택했다. F6(TextMeasurer·Path 캐시)는 기간 전환·탭 진입의 P95·P99 결정 프레임이 새 측정기의 첫 기록이고,
  Path는 기록마다 plot이 달라 캐시가 적중하지 않으며, scroll은 그래프를 기록하지 않아 S5 지표 개선이 예상되지 않으므로
  불채택했다. F3는 기간 전환 때 새 token의 그래프 표면이 '안 보임'으로 시작해 holder가 live→rest→live를 다시 게시하는 한
  프레임 깜빡임을 없애고 그래프 기록을 3→1로 줄이려는 변경이며, 구현하지 않고 보류했다. 정식 기간 전환 trace 15개 중
  12개에서 마지막 DrawFrames에 매칭되는 actual slice가 없어 FrameTimingMetric 계수에서 빠졌다. F3로 전환 프레임이 마지막
  그리기 프레임이 되면 같은 제외 위험에 놓이고, 빈 반복이 하나라도 있으면 판정기는 증거를 무효로 본다. 이 누락과 후속
  합성의 인과관계는 미확인이다. 계약 시험 초안(K01~K07·V22b)은 patch로만 보존했다.
  · 연구 A·B(2026-10-16~17, 근거 `R4c/S5/s5_4e/s10_next/`, 제품 코드 무변경, 정식 증거·ledger·golden과 분리): 연구 A는
  정식 45 trace·2,960 프레임을 계수 차이 0으로 재현하고 여정마다 판정 프레임이 한 종류임을 확인했다. B1(마지막 프레임 행
  생성 조건)은 대상 뒤 추가 합성이 없을 때 누락 5/5, 같은 앱 후속 스와이프 5/5·상태바 시계 합성 4/4에서 complete·자기 UI
  계수를 관찰했다. 후속 합성이 대상 행·계수에 기여한다는 가설을 지지하지만 두 세션의 연결·전원 조건이 달라 필요·충분조건과
  기전은 입증하지 않았다. B4-H2(동일 모델·OS fingerprint로 기록된 기기, 같은 도구·집계·여정 구조의 단순 참조 앱
  `com.jay.fxiref`)도 두 여정 모두 합격선 미달이었다: tabClick median P95 28.97 / P99 29.35 ms, scroll 7.86 / 8.81 ms.
  화면·저장 구현이 달라 같은 시험은 아니며, FXi 부하의 원인이나 이 환경 전체의 불가능을 입증하지 않는다. 결정 메모는
  `s10_next/C/decision_memo.r4.md`(Codex AGREE_MEMO)가 이전 `decision_memo.final.md`의 참조 기준선 대비 합격선 권고를
  대체했다: 합격선을 지금 바꾸지 않고 마지막 프레임 계수 보정을 먼저 검증한다(실행안 V).
  · 실행안 V(2026-10-17~18, 근거 `s10_next/V/`): 대상 뒤 토스트 합성으로 마지막 프레임 계수를 확보하는지 기기 세션 3회로
  검증했으나 미확인으로 끝났다(세션 3: 토스트 대상 행 45/45·계수 44, 대조와의 차이는 기간 전환에서만이고 짝 없는 비교).
  2026-10-18 사용자 결정으로 V를 미확인 종료하고, 추가 기기 측정 없이 S5 미완료·현행 합격선을 유지했다. 성능 개선(A)과
  합격선 변경(B)의 비교안 `s10_next/C/decision_options.r3.md`(Codex AGREE_PROPOSAL, 권고는 Claude와 Codex가 갈려 병기)와
  기존 기록만 쓴 2시간 상한 분석(`s10_next/D_trace2h/report.r2.md`, 판정을 바꿀 새 수치 없음) 뒤, 사용자는 '개선을
  우선하되 먼저 원인과 소요 시간을 확인한다'로 정했다.
  · 원인 확인 0단계(2026-10-18, 폰 없음, 근거 `s10_next/A2_plan/phase0/report.r2.md`, Codex AGREE_REPORT): API 35 가상
  기기에서 commit하지 않은 진단 구간으로 tab-entry의 `scrollToPage` → 프레임 밖 재측정 경로를 확인했다(구간 구조가 폰
  기록과 같음). 두 여정에서 `GraphV2ScreenPresenter.content`가 READY/NO_DATA만 가르려고 전체 투영을 tab-entry 1회에
  7~9번, period-switch 1회에 6번 만들고, tab-entry 1회에 시세 숫자 서식 객체를 152번 만드는 것을 쟀다. 가상 기기 수치는
  호출 횟수·비중만 뜻하며 폰 ms가 아니다.
  · 개선 구현(2026-10-19, 근거 `s10_next/A2_impl/`, 설계·계약 시험 Codex AGREE_DESIGN, 변이 배터리 21개 중 20 검출·남은
  1개는 동등 변이): `7bd404b` 시세 숫자 서식 객체를 스레드마다 하나만 만들어 재사용(U-A), `9c1e3f6` content가 전체
  투영 대신 판정식 `GraphProjection.hasDrawableLine`과 공용 `GraphProjection.visibleSeries`로 판정(U-B). 둘 다 표시
  결과를 바꾸지 않도록 계약 시험으로 잠갔다. 폰에서의 효과는 아직 재지 않았고, 이 두 변경으로 현행 합격선에 닿는다고
  보지 않는다(목적은 체감 지연 감소).
  · 폰 비교 세션(2026-10-19, 연구 전용·사용자 승인, 근거 `s10_next/A2_phone/analysis/report.r3.md`, Codex AGREE_REPORT):
  U-A·U-B 전(B0d)·후(B1d) 진단 빌드를 고정 순서로 1회씩 쟀다. 정식 지표 중앙값 P95/P99(ms, 참고값·판정 아님) 탭 진입
  40.67/41.65 → 35.01/35.76, 기간 전환 36.56/38.32 → 28.93/29.88, 스크롤 10.70/13.21 → 11.14/14.48. 순서·계측 부담 효과와
  분리되지 않는다. 진단 구간에서 presenterContent는 창별 1.7~3.5 ms → 0.1 ms 미만, 탭 진입 두 창의 서식 생성 구간은 88회 →
  0회였다(재사용과 계측 누락은 trace로 구분하지 못함). 폰 숫자 표시의 동일성은 미검증이다.
  · 다음 후보 선정(2026-10-20, 근거 `s10_next/A3/step1/selection.r3.md`, Codex AGREE_SELECTION): 기존 폰 trace로 판정
  프레임을 재현하면 세 여정 모두 거의 모든 프레임이 늦다(탭 진입 76/83, 기간 전환 36/36, 스크롤 98~100%). 검토한 후보 중
  S5 전체 합격을 기대할 근거는 없고, 그 가운데 실사용 근거가 있고 범위가 작은 C1을 골랐다.
  · C1 구현(2026-10-20, 근거 `s10_next/A3/impl/`, 설계 Codex AGREE_DESIGN·비용 이동 AGREE_COST_MOVE, 계약 시험 r3, 운영 코드
  변이 14개 전부 검출): `efbe2a6` 기간 전환 때 새 토큰의 그래프 표면이 측정 전 시작 보고(false)로 홀더의 보임을 끊고 REST
  상태로 되돌리던 것을 없애고(종료 false는 측정 전에도 보고), REST 준비 그래프를 처음 읽을 때 계산한다(1d 보임 상태에서는
  병합 build만, 1d 밖은 기존 계산 순서 유지). 그만큼 REST build는 그 키에서 처음 숨겨지는 render(스크롤 이탈·시세
  오버레이·1d 전환 직후 전체화면 열기·숨은 상태의 전체화면 닫기·종료)로 옮겨 간다. 가상 기기 진단에서 기간 전환 클릭의
  REST build가 빠지고 측정 구간의 발행이 2→1회가 됐다(가상 기기 수치, 폰 ms 아님).
  · C1 전·후 폰 비교(2026-10-20~21, 연구 전용·사용자 승인, 근거 `s10_next/A3_phone/analysis_report/report.r3.md`, Codex
  AGREE_REPORT): 진단 빌드 B1d·C1d를 교대 순서 두 세션(B1d→C1d, C1d→B1d)으로 쟀다. 세션 1은 정상 완료했다. 세션 2는
  마지막 팔 B1d가 스크롤 도중 중단돼(중단 원인 미확인, 정리 단계 adb offline으로 실행기 정리 실패, 수동 복구 뒤 기기 원상태 확인) 스크롤은 세션 1에서만
  비교했다. C1d의 확인된 반복에서 기간 전환 클릭 안 REST build는 0회, 측정 구간 발행은 2→1회였고, 세션 1 클릭 처리 dur
  중앙값은 8.18→5.80 ms였다(세션 2 C1d는 확인된 반복 1개). 그러나 기간 전환 정식 지표 P95 중앙값의 차이는 세션 1 +1.94 ms,
  세션 2 −0.91 ms로 방향이 반대였고, 탭 진입은 두 세션 모두 차이가 작고 run 범위가 겹쳤다(참고값·판정 아님). 클릭 처리
  단축이 정식 프레임 지표로 이어진다는 근거는 이 비교에 없다. 1d 전환 직후 전체화면 열기·이탈 경로의 비용은 미검증이다.
  · 2026-12-30 사용자 결정(동결 후 21번): 합격선 재검토를 택해 위 'v2.0.0 성능 조건'으로 개정했다. 측정 계약(첫 프레임
  포함, 기기/주사율/클럭, 지표, 여정 내 polling·되돌리기 동작)과 누락 프레임의 판정기 처리는 유지한다. 출시 뒤로 미룬
  것은 추가 성능 개선, 세션 2 B1d 스크롤 공백, 마지막 전환 프레임의 계수 유효성을 확보·검증하는 방식(여정에 후속 합성
  유도 단계를 추가한다면 측정 계약 변경으로 다룬다), F3(같은 context 안의 재키를 정의하는 계약 정리 뒤에만), 제품/UX
  절충(비활성 탭·holder 활성화, ripple·overscroll·zoom 의미), trace 계측 범위다.
  · 출시 후보 `ddb707d1`의 S0-f는 2027-01-01 `launcher-smoke-ddb707d-r2`로 다시 봉인했다(실행 확인이며 성능 합격이 아니다. r1이 빌드 전에 끝난 경위는 `tools/performance/README.md`).
  남은 것: 새 정식 측정 → 사용자의 수용. 정식 측정은 따로 승인받아 고정 SM-F711N에서 사용자 손(USB 분리·잠금 해제)으로 진행한다. Play Internal에서 고칠 것이 정리된 뒤에 재는
  편이 수용이 무효가 될 위험이 작다. 그 뒤 이 절의 DoD에 대조해 S5를 마감 판정한다.

### S6 — KRX positive lifecycle
- `krx_visible` flip → `krx:usd-krw-futures` desired/REST bootstrap 시작·중단, 표시 표면 노출. KRX bootstrap만
  transient 3회(0.5/1.5s ±20%)다. 401은 auth 복구, 403은 `.forcePremium` 재확인 신호로 D23 reducer에 보낸다.
  prior-grant KRX bootstrap의 404 body `error=unknown_topic`은 존재 비노출형 revoke 신호로 즉시 hide/purge +
  `.forceEntitlements`; `topic_unavailable`은 capability를 바꾸지 않고 degraded 처리한다. status만 보고 두 404를 합치지 않는다
- 표면 inventory: USD 현재가 row/fullscreen/customizer, Tether source row/fullscreen/customizer, tether·USD Graph
  series/toggle/cache/live/in-progress, USD source-alert, USD absolute comparison, tether signed 김프, settings/history,
  FCM event/tap, accessibility/analytics/log text. S6은 공통 gate/purger를 만들고 S8/S9가 해당 알림 표면을 완결한다
- Graph **tether 탭의 hana.usd↔krx.*** 쌍만 visible+initialized에서 제거 후 새 default를 영속(D17).
  다른 tab/series 선택은 건드리지 않고 source preference raw 원본은 보존
- WS `krx_entitlement_required`를 유효한 현재 거절로 인계하면 즉시 KRX를 숨기고 강제 재조회를 요구한다. 신선한 stable true 재확정에 따라 허가를 발급하고 세션이 그 허가를 소비해 재구독한다. 같은 키의 600초 이내 반복 경합은 2회차부터 5·10·20·40·60초의 보류를 적용한다. 타이머는 이미 받은 재확정의 허가 시점을 늦추며 새 조회를 시작하지 않는다. 정상 철회 후 신선한 재부여에는 추가 보류가 없다. 반복 경합 해소 뒤의 추가 지연은 명시된 연결·응답 전제에서 최대 60초+T다. 전용 재승인 조회의 간격·후보 대기·소멸, 거절 뒤 Pending(true)의 숨김 및 NONE의 일시 재노출은 U12에서 수용한 조건을 따른다.
- **DoD**: WS rejection과 REST `unknown_topic` 모두 revoke 즉시 unsubscribe + KRX 메모리·디스크·live-tail·pending tap purge + late response 폐기 /
  KRX 관측 인계 연결과 합성 입력 T01·T02·T03·T04~T16·T21·T22(KRX 부분)·T23(KRX 부분),
  저가 대칭 T03-L·T05-L·T06-L·T07-L·T08-L·T10-L·T16-L 통과. T12/T23은 KRX 취소를 포함한다(동결 후 7번) /
  승인 없으면 inventory의 구현 완료 표면에서 선택지·빈자리·placeholder·semantics도 없음 / 재승인 시 raw preference와 서버 row 복원
- **진행(2026-10-21, 근거 `R4c/S6/`)**
  · 범위·계약: S6-0 범위 문서(r6)와 P1(a) 제안서를 Codex와 합의했다. P1(a) 제안서 합의는 P1(a) 통과가 아니다.
  S6-0b 계약은 트리 밖 manifest(r1~r3)로 잠그고, 슬라이스마다 구현 전에 다음 판을 더한다.
  · S6-1 `f7232fc` KRX 관측 어댑터: timestamp·rate_changed_at 두 시각을 원래 값으로 내고 5초 상한, tether 1d ∪ usd 1d
  catalog 승인, 시계 입력 없음. 프리미엄 KRX 행 projection: 판정된 gate만 입력으로 받고, roster 적용 전에 krx를 맨 앞에 넣고, 저장된 KRX 위치가 있으면 그 순서를 따른다. 테더 탭은
  tetherReceived가 있어야 하고 gate 기준 hana 기본 숨김은 rescue하지 않는다. D17 정책 시험과 운영 호출자 0 scan도 함께다.
  T01·T02·T03/T03-L·T04와 T06/T06-L·T07/T07-L·T10/T10-L의 KRX 순수 부분, 공통 경계 입력 중 S6-1 몫, KRX 시각 의미 fixture K01~K27(K23 다는
  S6-2b·S6-5 몫).
  · S6-2a `5a7a0f1` topic bootstrap 재시도·분류 순수 정책: 총 3회, 0.5·1.5초 ±20%, 시도별 10초 예산 참조, 404 세 종류
  분리, 401·403 종료, 408·429·5xx·temporarily_unavailable·네트워크·토큰 실패 재시도, snapshot 선도착 조기 종료,
  Retry-After 하한. 운영 호출자 0.
  · S6-2b0a `e0eef8e` KRX 경합 상한 순수 정책(KrxContestPolicy): phase NONE·AWAITING·HOLD·OPEN, OPEN 전이마다 permitSeq
  증가, barrier 이하 응답은 STALE_ANSWER, n = 2..6 hold 5·10·20·40·60초(그 뒤 60초), 마지막 단계 뒤 QUIET 600초가 지나면 n을 0부터 다시 센다. 운영 호출자 0.
  · S6-2b0b `f102623` 그 상한의 PAC 배선(계약 설계 r9·시험 r6, 트리 밖 manifest r6): KrxContestSwitch 기본 OFF,
  운영 생성 지점 무변경. 스위치 켬(시험 전용)에서 키(binding·identity·userAccessEpoch·decisionGeneration)·사건 연결·
  hold 타이머·S1·QH 후속·같은 키 Stale 해제 FE, `KRX_CONTESTED`·`krxPermitSeq`, R13‴ 재승인(G1~G8,
  KrxReapprovalEvidence)을 둔다. 꺼짐 경로는 HEAD에서 뽑은 기록 상수 8개 시나리오로 대조한다. 사전 변이 76개 중
  KILLED 71, 보류 1(C_guard_024: 단일 스레드 harness로 강제할 수 없는 타이머 발화 경합).
  · S6-2b-1a `159cbbf` KRX 허가 판정·예약 표지(계약 설계 r3·D4 r7·scope r10·시험 r8, 트리 밖 manifest r15):
  KrxSendMarker(epoch·permitSeq, 값을 채우는 송신 경로는 S6-2b-1b)와 예약의 선택 필드, 운영 생성 지점 무변경. 스위치
  켬(시험 전용)에서 KRX 거절을 허가 단위로 판정(rejectedPermit, epoch 가드 두 위치, 판정 전 지연 C0 반영)하고 W1~W3·
  reopenOwed·H1 후속 등록·무장의 취소 보호, A1(KRX epoch 제외 투영), capabilityInvalidations(켬에서만)를 둔다. 꺼짐
  경로는 DormantTrace D1~D8·KW07과 꺼짐 회귀 잠금(OffPreservation)으로 대조한다. 사전 변이 88개 중 KILLED 83·다른
  시험으로 KILLED 2, 생존 3은 시험 추가(C17 → C0b~C0f, OFF_guard_031 → OffPreservation)와 증거 종결(OFF_guard_011:
  그 자리 꺼짐 코드가 HEAD와 같음)로 처리했다.
  · S6-2b-1b-α `da1f293` KRX 소비자 판정·송신 표지 운반(계약 설계 r9a·scope r12a, 트리 밖 manifest r18): SUA의 KRX
  사용권과 송신 판독 seam(한 스냅숏에서 일반 사용·KRX 사용권·표지), OFF 가드 krxConsumerGuard(permitSeq > 0), 그래프
  gate의 C-1(epoch·capInv)과 노출 시 원래 capture capInv 비교, TSC의 송신·발행 시점 표지 캡처와 표지 거절 채널(REST
  unknown_topic 전달 포함), TGD·issuer 3인자 운반, 같은 판독 싱글턴 배선. KRX 프레임·REST 응답·그래프 후보 버림은
  유지(KRX 프레임·REST 응답의 활성 적용은 S6-2b-2, 그래프 후보의 C-1 적용·버림 해제는 S6-3). 참조 구현은 Codex가 고정된 계약 시험 위에서 작성했고, 사전 변이를 변이–행 쌍 단독 실행
  211쌍으로 확인했다(계약 단언 검출 194·담당 재배치 6·허용 구성 통과 10·정상 캡처 불변식 아래 동등 1, 추가 2 검출).
  꺼짐에서 KRX 제한은 비활성이지만 새 배선(판독기·표지 채널)은 실행되며 원장 결과는 HEAD와 같다(시험 단언).
  · S6-2b-1b-β `f79d334` KRX 소비자 켬 짝 시험(β 설계 r2a·scope r13, 트리 밖 manifest r20): 운영 코드 변경 없이
  스위치를 켠 시험 조립에서 scope 4.6의 OFF 시험 전제가 바뀌는 지점을 짝 시험으로 잠갔다 — PATST 10, ReGate rotate
  14곳과 F04 15, 그래프 #26 나머지 12, 03-R(실제 PAC 같은 epoch hold 왕복, 탐침으로 도달 확인) 4, 세션 보존 3,
  TetherGraphAccessEnd 2. 공통 ON factory 한 곳에서만 스위치를 켜고 KW15를 명시 개정했다. PGCAT·PGCSB는 클래스 끝
  표식 구간에 ON-C·C01~C14·ON-B·B01·B02를 덧붙였고(표식을 지우면 기존 파일과 같다) cutover 목록은 95개에 15개를
  더했다. 시험은 Codex가 쓰고 Claude가 Gradle 원본·변이–행 쌍 단독 실행으로 검증했다(첫 실패가 담당 행 계약
  단언인 경우만 검출로 셈, 평가 불가 3은 제외). 단위 9220/0, cutover 110/0과 검증기 통과. U10은 10개 행군 모두
  기존 판정 유지·사용자 재결정 0으로 종결했다(전제 변경 보고 대상).
  · S6-2b-2α `48bb96a` KRX 세션 허가 소비·typed 송신·REST 사다리(설계 r2·scope r14·seam r3, 트리 밖 manifest r22):
  스위치 꺼짐 뒤에 TopicSessionCoordinator·SnapshotTopicUseAuthority·TopicSubscribeCommand를 배선했다. 한 snapshot의
  표지·permit·use로 typed WS 시도를 준비하고 encode 직전 revision을 비교해 성공 송신의 permit만 소비한다. ACK·frame은
  store/lease 적용 전에 원래 capture로 검증한다. 숨김·capInv 변화·use 상실은 소비를 되돌리고 KRX capture 격리와
  bootstrap 취소만 한다(WS 연결이 없어도). REST 사다리는 grant별 initial plan·p별 사다리 이력·시도 진입 floor 판정을
  따르고, p=0 세션은 같은 snapshot의 hint로 첫 permit을 발견한다. 운영 KRX desired 생산자는 없다. 시험은 Codex 작성
  스레드가, 참조 구현은 고정된 시험 위에서 Codex 구현 스레드가 썼고, 시험·구현을 쓰지 않은 독립 검토 스레드가 구현
  (3회 — 9305 통과 뒤에도 계약 누락 5건 지적)·seam r3·commit·push를 판정했다. α 계약 메서드 99개와 기존 메서드 명시
  개정 18개. 단위 9319/0, 스텁(HEAD 동작) 실패 103 전부 계약 표식, 변이 95종 104쌍에서 모든 변이가 최소 한 행에서
  계약 검출(원 행 생존 5·전제 1은 보강 행이 검출), CI 세 변형 로컬 통과, hosted CI run `40590710986` green.
  seam r3가 보장 범위 밖으로 둔 열(token 대기·401 replay 중 floor 재검사 등)은 계약 문서에 명시했다.
  · S6-3a `24ea81c` KRX 구독 실제 정리·세션 메모리 purge(S6-3 설계 r2·scope r15·seam r4, 트리 밖 manifest r24):
  S6-3은 scope r15에서 3a·3b·3c로, r16에서 3b를 3b-1·3b-2로 나눴다. 3a는 KrxSubscriptionRetirer.SESSION 선택 표지를
  같은 세션 턴에서 동기 해석해 old KRX registry만 정리하고, 열린 같은 연결·종료 아님·새 capture 선점 없음일 때만 KRX
  unsubscribe를 한 번 보낸다(토큰·재시도 없음, 실패는 성공으로 바꾸지 않음). 세션 메모리는 명시 capability/USER end·
  confirmed rotation·WS topic_unavailable을 원래 자료 scope로 구별해 두 rates의 KRX key만 지우고 KRX canonical 상태를
  expire한다. 단순 보류·REST Degraded는 지우지 않고, 출처 미확정 자료는 지우지 않은 채 미확정으로 기록한다. 시험·
  구현은 공유 API를 고정한 뒤 두 스레드가 병행했고, 독립 검토가 구현에서 계약 누락 3건(canonical 귀속, GENERAL-only
  ACK의 귀속 해제, 미확정 판정)을 찾아 보강 행으로 잠갔다. 계약 메서드 33개와 기존 시험 명시 개정 4건. 단위 9352/0,
  스텁 실패 29 전부 계약 표식, 변이 25종 27쌍에서 모든 변이가 최소 한 행에서 계약 검출, CI 세 변형 로컬 통과, hosted
  CI run `40613982278` green. 그래프·recorder(3b), pending tap(3c), 디스크 purge(P3-i)는 포함하지 않는다.
  · S6-3b-1 `1fff9b8` 그래프 KRX 원본 귀속과 D1 cutoff(S6-3b 설계 r4·scope r16·seam r5, 트리 밖 manifest r26):
  WS prepare·REST issue·graph 요청 시작에서만 원본 stamp를 발급하고, ACK·frame·drain·replay·완료·노출은 그 원본으로
  C-1을 다시 검사한다. 신규 KrxGraphFence는 유효한 현재 KRX ACK의 topic_unavailable(D1)만 namespace cutoff를 설치하고
  revision을 올리며, holder는 이를 관찰해 이미 게시한 old KRX를 내린다. 종료·WS 중단 사실은 같은 연결 authority의
  알려진 원본을 운반한다(가격이 없거나 lease가 먼저 끝나도). 시험·구현은 병행했고, 원본 운반 누락을 독립 검토가
  2건(종료 사실·가격 없는 종료), 시험 작성 스레드가 1건(WS 중단 사실) 찾아 보강했다. land 검토는 OFF 비교가
  같은 빌드 consumer를 공유해 독립 HEAD 비교가 아님을 지적했고, O03을 깨끗한 HEAD `24ea81c`에서 실제로 실행해
  동결한 trace와 비교하도록 바꿨다. 계약 메서드 31개와 기존 시험 명시 개정. 단위 9384/0, 스텁 실패 35 전부 계약
  표식, 변이 33종 34쌍 전부 해당 행 계약 검출, CI 세 변형 로컬 통과, hosted CI run `40649209381` green.
  CAPABILITY 물리 purge·recorder target·fake disk 집계(3b-2), pending tap(3c), 디스크 purge(P3-i)는 포함하지 않는다.
  · S6-3b-2 `0302b58` 그래프 KRX 선택 물리 purge와 CAPABILITY memory target(S6-3b-2 설계 r2·scope r17·seam r6, 트리 밖
  manifest r27): 3b-1 원본 stamp와 생성 시 동결한 명시 증거(USER/CAP end·확정 rotation·유효 D1 cutoff)로만 지울 대상을
  고르고, recorder·sink·coordinator·session graph loss·holder cache의 선택분을 실제로 지운다. GENERAL·USER floor·공유
  recovery budget은 보존하고, 관련 unknown은 지우지 않고 미확정으로 남긴다. memory manifest target에 CAPABILITY를
  더했고, 명시 fixture의 fake disk 결과와 합친 집계는 모든 target이 끝났을 때만 Completed로 답한다(실패 우선, 미완료는
  Deferred, 미완료 동안 journal·control 기록 보존). 실제 disk·운영 purger DI는 P3-i다. 독립 검토가 3b-1에서 상속된
  seam C5-02 누락(WS prepare 원본을 known source로 기억하지 않음)을 찾아 보완했다. Claude는 그 시험 기대(E04)를 코드
  동작 기준으로 시험 결함이라 판정했다가 철회했다. 상한은 누적 4시간 재산정 뒤 scope r17로 8h → 10h. 계약 메서드
  21개와 기존 시험 명시 개정 8파일(P07·G32 포함). 단위 9406/0, 스텁 실패 26 전부 계약 표식, 변이 25쌍 전부 해당 행
  계약 검출, CI 세 변형 로컬 통과, hosted CI run `40695775153` green. pending tap(3c), 디스크 purge(P3-i)는 포함하지 않는다.
  · S6-3c `4be5b85` 알림 탭 의도의 metadata 보존과 KRX tap 선택 폐기(S6-3c 설계 r2·scope r18·seam r7, 트리 밖
  manifest r28): 착수 전 질문에 사용자가 첫째(현재 계약 유지, 남는 UNKNOWN을 보고한 뒤 U5/U7은 별도 결정)로 진행을
  지시했다(2026-10-29). 서버 push의 source/asset·좌우 pair를
  exact tuple로 분류하고 설정 lookup은 쓰지 않는다(scope r18이 r17의 조회 의존 서술을 명시 개정). 누락·빈값·미등록·
  형식 오류·귀속 불명은 UNKNOWN으로 격리해 소비하지 않는다. pending tap은 process singleton owner가 소유하고, custody와
  소비 ACK를 나눠 HANDLED만 정상 ACK로 본다. 소비자가 없는 SOURCE·COMPARISON은 UNHANDLED로 보존한다. 명시 CAPABILITY
  end·확정 rotation은 분류된 KRX tap만, USER 종료·UID 교체는 old owner의 tap 전부를 지운다. 소비는 예약 → lock 밖 두
  판독 → 비차단 최종 대조 → CLAIMED → lock 밖 callback 순서다. 독립 검토가 F01(판독과 claim 사이 간격), F02(다른 ticket이
  서로를 무효화), F03(detach 뒤 재예약), F04(재시도 뒤 FIFO 역전)를 차례로 찾아 보완한 뒤 4회차에 승인했다. OFF는 같은
  KrxContestSwitch.OFF를 DI로 PAC와 공유하고, Activity·Root·FCM의 OFF 본문을 0302 원문 바이트로 결속한다. CI가 단말
  시험을 실행하지 않아 Android 비의존 진입 객체를 JVM에서 실행하고, 실제 0302 HEAD의 graph·tap trace와 OFF 원문 span을
  동결해 비교했다. 단말 Activity/Compose/PendingIntent/FCM 실행은 하지 않았다(β 단말 확인 목록). 계약 메서드 23개와 기존
  시험 명시 개정 5파일. 단위 9432/0, 스텁 실패 19 전부 계약 표식, 변이 40쌍 전부 해당 행 계약 검출, CI 세 변형 로컬 통과,
  hosted CI run `40793383536` green. 남는 UNKNOWN(metadata 없는 옛 알림, 값 무효와 서버 registry drift, 귀속 불명, 운영 FCM
  전달, 단말 미실행, 무소비 tap의 메모리 수명)은 사용자 보고 대상이고, 그 때문에 S6-3 완료는 아직 선언하지 않는다.
  디스크 purge(P3-i)는 포함하지 않는다.
  · S6-3c-fix `e7a5004` 비KRX pending tap의 인증 경계 귀속(S6-3c-fix 설계 r2·scope r19, 트리 밖 manifest r29): 3c land
  뒤 JVM 판정에서, 수신 때 USER epoch가 아직 게시되지 않은 정상 BANK tap이 같은 계정에서 영구 미소비되는 진행성 결함을
  확인했다(같은 입력의 OFF 경로는 처리한다. 실제 단말 cold start의 발생 빈도는 미측정). 분류 NON_KRX이고 수신 identity가
  유효하며 revision·end sequence·scope에 모순이 없으면 USER epoch 없이 문맥을 확정하고, 그런 tap은 수신 뒤 같은 uid의
  binding 없는 USER end에서도 보수적으로 제거한다. 나중 snapshot으로 USER epoch·KRX scope를 채우지 않고 KRX 처리는
  바뀌지 않는다. 운영 변경은 PendingAlertTapOwner.kt 한 파일이다. 설계 검토 2회차 합의, 계약 메서드 13개(F01~F17),
  단위 9445/0, 변이 16쌍 전부 해당 행 계약 검출, CI 세 변형 로컬 통과, hosted CI run `40891148576` green. 잔여(identity 없는
  수신 tap의 잔류, end 없는 USER epoch 변화, binding 없는 같은 uid end의 보수 제거, ownerUid 없는 end, 관측하지 못한 중간
  end)는 사용자 보고 대상이다. scope r19가 r18 머리말의 'U5/U7 답'이 3c 착수 선택이며 U7 승인이 아님을 정정했다.
  · S6-3 완료(2026-10-31, 내부 이정표, 트리 밖 scope r20·manifest r30·판정 기록): 직전의 U7·U2 결정 요청에 사용자가
  '모든 권한을 줄테니 … 막히는 부분이 있다면 코덱스와 상의해서 진행해줘'로 답해, Claude·Codex가 그 둘만 정했다(다른
  사용자 결정 항목은 그대로). U7 = A안: pending tap(H25)의 S6-3 근거를 계약 동작·앱 내부 배선과 OFF 동등·출처 사전
  조사로 한정하고, 단말 실행과 대표 재현은 S6-2b-2β 최종 동일 후보의 측정용 켬·운영 반영 전 관문에 두며, 운영 사용자의
  실제 pending 잔존·출처 증거는 S6-3 판정에서만 유예한다. 필수 행 H01~H29의 계약 메서드 121개가 통과했다(단위
  9445/0). 실제 UNKNOWN 0을 확인한 것은 아니며, S6 최종 완료 조건(그 증거 또는 별도 결정, P3-i 실제 disk purge)은
  그대로다. U2 = 을: 다음 S5 정식 측정·golden은 S6-4의 fixture 갱신 뒤에 한다(U1 결정, S0-f 재봉인, 정식 측정, 기기
  조작의 승인은 아니다). S6-4 진입 조건은 S6-4 변경 후보의 exact-state 합의만 남았고 설계를 시작했다.
  · S6-4a(`6087b64`, 2026-11-01, 스위치 꺼짐): S6-4를 4a(운영 desired 생산자·정리·same-read·허가 소비, F1/G1·TBO 분리,
  실제 HEAD OFF)·4b(fixture·Python·K1x)·4c(예산 하네스·D18/D19·D06 same-p)로 나눈 첫 슬라이스다(트리 밖 scope r22 분할, r23 상한).
  TopicSessionCoordinator에 start 전 1회 installer와 같은 판독 기반 desired 동기화를 두고, OFF에서는 HEAD와 같은 runtime
  동작을 유지한다. 실제 종료는 원 tuple 은퇴 → KRX job 취소 → 선택 purge → desired 제거 순서이고 AWAITING/HOLD는 종료가
  아니다. CAP-only 전이에서는 GENERAL을 보존하고, USER/grant 종료에서는 기존 GENERAL use를 차단한다. 같은 (grantEpoch,
  permit)의 수락된 WS receipt만 automatic 의무를 충족하고 explicit은 기존 계약이다. 신규 계약 18메서드(231 하위열),
  단위 debug 9465/0·ciMinified·benchmark·s5Benchmark 전체 통과, 실제 4f4cc63 HEAD에서 동결한 OFF trace와 4변형 비교 통과,
  변이 91항목(PATCH 77 계약 검출·컴파일 호환 4·내부 음성 10), 독립 검토 통과. 새 OFF C02 13행은 PR #1(run `41250569042`)에서
  통과했다. main 반영 뒤 hosted CI는 C02 `41255398506`이 green이고, Android `41255398504`는 attempt 1에서 cutover
  RT01-B04a의 관측 단언이 실패한 뒤 attempt 2에서 통과했다. 이 실패로 S6-4a 완료를 보류했다. 독립 검토가 처음 낸
  시험 공백 3건(explicit-after-receipt 미도달, D11 B 준비 경합, D14 두 축 측정층)과 teardown 진단 1건은 시험 쪽에서 고쳤다.
  · S6-4a-fix(`0cb5f05`, 시험만): RT01-B04a를 원 요청 신원 기반 관측(원 E1 registration 해제·옛 완료 적용 0·KRX 쓰기 0)으로
  바꿨다. 그 PR(#2) CI에서 다른 행 RT03b-Q05c가 `byRound=true, permitOpen=false`로 실패했고, 진단(S6-4a-diag)은 기준·후보
  양쪽에서 near-miss를 관측했지만 원인은 정하지 못했다.
  · S6-4a-obs(`35e7d5a`, 시험만): 같은 permit 관측을 쓰는 6행(RT03b-Q04·Q04u·Q05a·Q05c·Q05d, S6B C08)만 원 registration의
  round 표지와 실제 final network guard의 단일 permit 판독에 결속했다. 나머지 104행과 C02 계량 13행은 원 경로를 그대로 쓴다.
  fix와 함께 PR #3으로 같은 tree의 Android·cutover·OFF C02 13행 CI를 통과한 뒤 main에 반영했고(2026-11-01), post-land
  Android `41316463835`·C02 `41316463854`는 attempt 1에서 green이다. S6-4a는 2026-11-02 통합 완료로 판정했다(내부 이정표,
  기본 꺼짐 준비 슬라이스 한정 — S6-4b·S6-4c·β 최종 켬·S6 DoD는 미완료). 원 RT03b-Q05c 실패의 원인은 여전히 정하지 못했다.
  · 보류: S6-4b(상한은 트리 밖 scope r24에서 14시간+CI 대기로 확정)·S6-4c, 스위치 켬(S6-2b-2β)이 남았다. S7 ON custody의 is_repeat 운반·읽기·제거와 새 bank 단일 소비는 B11에서 구현 및 debug 단위 시험 통과를 확인했다. S6-2b-2β 최종 동일 후보의 측정용 켬 전에는 U1 완료·검증 근거를 해당 후보에 결속한다(2026-11-20 사용자 결정). KRX 축 반복 고리 상한 설계는 D4(`loop_bound.r4.md`)와 보충
  A2 r8·A1 r9로 Codex와 합의했고, P1(a) 제안서 5절 D1에는 사용자가 '아니오'(기존 예외 확대 없이 상한 설계)로
  답했다(2026-10-21). P1(a) r2 r7은 AGREE_P1A_R2(조건부)다. 다음 D4 판 조건은 D4 r6(A2 r8·A1 r9 반영, 트리 밖
  manifest r7)으로 채웠고, 남은 조건은 2b-2 계약의 CAP-W09 확장, P1(b) 실측과 P1A C1~C4다. scope U10(CUT-C01
  근거 행 전제 변경 보고·재검토)은 S6-2b-1b-β에서 확정했다(기존 판정 유지, 사용자 재결정 0 — 켬 전제에서 같은 계약을
  새 행으로 재증명). U12(상한이 만드는 사용자에게 보이는 지연, D2)는 2b-2 스위치 켬 전에
  사용자 결정이 필요하다(scope r10 2.l). S6C3의 'KRX 총 3회·비-KRX 1회' 선택은 S6-2b 필수 계약으로 넘겼다. S6 완료
  판정은 P3-i 실제 purge 증거 뒤에만 한다.

### S7 — 은행 알림 (repeat · history · `rate_alert`)
- `repeat_interval_sec` 허용값 `{60,300,600,1800,3600,7200,14400,21600,43200,86400}` + null,
  **PUT 3-state**(Unset 생략 / Null=1회 / Value=반복) — kotlinx-serialization에서 명시적으로 구분한다.
- 히스토리는 현 `GET /api/notification-logs` 계약을 그대로 소비한다: 기본 100·최대 200·offset 없음,
  success-only `sent_at DESC`, `condition/threshold`는 구 row에서 nullable이다. UI 문구도 iOS처럼
  **알림 히스토리 / 발송된 알림** 의미를 유지하며 조건-event나 단말 수신 기록으로 바꾸지 않는다.
  탭별 요청은 `currency` 필터를 최초 load·retry·pull-to-refresh 모두에 유지한다
  (`ios/FXi/Views/Components/AlertHistorySheet.swift:13-14,30,62,73`).
- 설정 GET 재시도는 iOS family별 소유권을 그대로 포트한다. S7은 공통 phase/controller interface와 bank 구현만
  연결하고, S8 source·S9 comparison이 각 family owner를 등록한다. **세 family 모두**
  `AlertRetryPolicy`·단일 wake-owner·중복 GET 병합(진행 중이면 합류)을 쓴다
  (`ComparisonAlertViewModel.swift:27,40,92-97,131-136`). **차이는 하나** — bank/source만 Retry-After hard floor(`notBefore`)를
  owner 경계 **밖**으로 보존하고, comparison은 owner 내부 sleep만 쓴다(별도 notBefore·manual cooldown 없음).
  세 history 화면은 on-demand 1회 load + 사용자 retry/pull-to-refresh이며 자동 wake-owner를 추가하지 않는다.
  이는 모두 **push delivery 재시도**가 아니다.
- **typed load phase(iOS 실재 계약)**: 3 family 섹션은 공통 `idle/loading/retrying/ready/terminalError`를 쓴다
  (`ios/FXi/ViewModels/AlertLoadPhase.swift:16-32`). `retrying`은 **사용자 비노출**(기존 목록 유지 또는 중립 로딩),
  오류 카드는 `terminalError`이면서 **표시할 목록이 비어 있을 때만** 그린다(`AlertSection.swift:178,181`).
  성공 snapshot(정상 빈 목록 포함)이 있으면 실패해도 snapshot 의미를 유지한다
  (현 `AlertViewModel.hadLoadedState:204,212-215,233-236` 승계).
  임시-오류 판정에 서버 문구 문자열을 쓰지 않는다(typed `AlertLoadFailure`).
  ⚠️ 현 Android `AlertState`(`AlertViewModel.kt:42-50`)에는 `Retrying`이 없고 최초 load 실패는 `AlertViewModel.kt:265-269`에서 즉시 `Error`로 확정된다.
  N1 완료 뒤 화면 연결 단위에서는 BankAlertSettingsOwner를 유일한 은행 설정 snapshot·GET owner로 유지하고, 후속 E5a2/E5b의 CRUD action도 그 owner가 조정한다. 새 은행 section holder는 state 투영과 action 요청 위임만 하며 독립 목록·CRUD·rollback을 소유하지 않는다. AlertViewModel은 변경·생성하지 않는다. typed phase 렌더와 빈 목록 오류 가드를 적용한다. push/tap의 단일 소비·권한/현재 신원 경계는 별도 확정 범위에서 닫고, 그 완료 전 사용자에게 노출하지 않는다. 첫 화면 단위(E5a1)는 읽기 전용 섹션이며 mutation이 없다. E5c는 foreground push 수신 및 OFF tap의 once 즉시 반영과 registry 단일 GET 요청 경로만 닫는다. ON custody 경로의 is_repeat 운반·읽기·제거와 새 bank 단일 소비는 B11에서 구현 및 debug 단위 시험 통과를 확인했다. D24 ON 공개 후보마다 production 공유 KrxContestSwitch.OFF, ON custody 경로 비도달과 우회 배선 부재를 검증하고 기존 잠금의 통과를 해당 후보에 결속한다(2026-11-20 사용자 결정). S6-2b-2β 최종 동일 후보의 측정용 켬을 포함한 KrxContestSwitch ON 전환은 U1 완료·검증 근거를 해당 후보에 결속한 뒤 진행한다. foreground/OFF 소비·권한/현재 신원 경계의 공개 전 조건, custody 보호, 기존 S6 의무, 나머지 출시 관문과 별도 공개 GO는 유지한다. N1 및 E5a/b/c 완료는 S7 전체 완료가 아니다.
- **lifecycle(iOS 실재 계약, family별 분리)**:
  - bank/source는 background에서 in-flight 응답을 generation guard로 폐기하고 대기 demand를 취소하되
    Retry-After hard floor·수동 쿨다운을 보존한다. 성공 snapshot은 유지하고 없으면 idle로 돌린다
    (`AlertSettingsViewModel.swift:415-431`, `SourceAlertSettingsViewModel.swift:167-183`). 일반 foreground는
    성공 snapshot + 마지막 load 30초 이내면 skip한다.
  - comparison은 background에서 generation/in-flight/pending refresh만 취소하고 alerts·phase를 그대로 보존한다
    (`ComparisonAlertViewModel.swift:166-173`). 별도 notBefore/manual cooldown이 없고, 일반 foreground의
    `loadIfNeeded()`는 snapshot이 있으면 경과 시간과 무관하게 skip하며 없으면 load한다(`:79-83`).
  - `sync_alerts` pending이면 **그 시점까지 registry에 등록된 family만** authoritative refetch한다. S9에서 세 family가 완성된다.
- S7에서 `AlertFamilyRefresherRegistry`와 family lifecycle adapter 계약을 정의하고 bank adapter를 등록한다.
  process/root-scoped lifecycle observer **한 곳만** background/foreground를 받아 등록된 adapter로 fan-out한다
  (iOS `FXiApp.swift:185-226` 대응). 탭·section·family별 별도 lifecycle observer는 금지한다.
- **알림 권한 진입점(iOS 실재 계약)**: permission helper는 권한 안내/banner·설정 row, 알림 **추가 진입**과
  bank/source 저장 시 방어 확인에서 호출한다(`NotificationPermissionManager.handleActionAsync` 10 call site).
  기존 row의 inline toggle은 helper를 호출하지 않는다(`AlertSection.swift:529-535`,
  `SourceAlertSection.swift:458-463`, `ComparisonAlertSection.swift:407-411`). premium이 아니면 요청하지 않고,
  notDetermined면 runtime 요청, denied면 앱 알림 설정 화면으로 유도, 이미 허용인데 미등록이면 **S1의 단일 push
  coordinator에 재평가 신호**를 보낸다. S7이 별도 token/register owner를 만들지 않으며 S8·S9도 같은 UI helper를 재사용한다.
- premium editor 전용 UID-scoped `lastSelectedBank`를 만들고 추가 성공 시에만 갱신한다.
  free preview는 읽기·쓰기 0이며, 새 store 배선 후 legacy `fxi_cache.last_bank_*`를 삭제한다.
- **공통 typed FCM parser/refresher**를 여기서 도입하고 S8·S9가 family를 추가한다.
  - `rate_alert|source_rate_alert|comparison_alert`는 서버의 현 `notification+data` visible payload를 사용한다.
    foreground는 `FXiMessagingService`가 단일 `rate_alerts` 채널로 표시하고 local state event를 보낸다.
    background/killed는 OS tray가 표시한다. 이 차이를 이중 표시하지 않도록 lifecycle fixture로 잠근다.
  - `sync_alerts`는 data-only silent이며 현재 등록된 family의 설정을 refetch한다. killed delivery를 보증하지
    않으므로 일반 foreground/screen load도 서버 GET을 정본으로 사용한다.
  - `setting_id`는 family scope 정수, `is_repeat`는 문자열 `"true"|"false"`가 권위다.
    once만 local triggered/disabled로 반영하고 repeat는 enabled를 유지한다. ID가 없거나 로컬 row가 없으면
    해당 family를 refetch하고, unknown type은 무시한다.
  - foreground 처리와 tap callback은 current auth/premium을 확인하고 KRX family면 `krx_visible`도 확인한다.
    통과 뒤 setting을 authoritative refetch해 local state를 수렴시킨다. 실패·삭제·malformed는 side effect 없이
    무시한다. tap은 앱을 여는 기본 동작까지만 하며 section deep-link/focus는 추가하지 않는다(iOS TODO parity).
    background OS 표시를 이 검사로 차단했다고 주장하지 않는다.
- 서버 `success_count>0` 뒤 once/repeat/history 전이가 정본이며 Android는 client receipt·pending overlay·
  delivery suspension을 새로 만들지 않는다. authoritative GET이 local optimistic state와 다르면 서버 값을 따른다.
- Citi 정책(D7), family soft cap 30(초과 기존 row 편집·삭제 허용), 무료 preview(D26)를 함께 적용한다.
- **DoD**: absent/null/value JSON / once·repeat 상태 전이 / 404·타 기기 변경 refetch /
  현 FCM 4-type golden / visible alert foreground·background·process-killed 표시 동작 /
  background에서 app callback 없이 표시되는 경우의 다음 정상 load 수렴 / sync silent refetch /
  string `is_repeat`, unknown type, malformed/missing id, tap 기본 launch+family refetch /
  current premium·KRX 실패 시 app-owned local update/refetch 0 /
  발송 히스토리의 nullable old row·기본 100/최대 200·**currency filter 전 경로 유지 및 타 통화 row 혼입 0** /
  **bank** inline toggle의 OS permission prompt 0·추가/저장 진입 permission flow /
  root lifecycle observer 1개·family별 중복 callback/GET 0 / 무료 preview side effect 0


### S8 — source 알림 (거래소 · KRX · `source_rate_alert`)
- 유효 조합: 거래소 5 × `usdt-krw`, `krx` × `usd-krw-futures`. 참조 소스는 400 + 안내
- **asset 파티셔닝**: 테더 탭 = `usdt-krw`, 달러 탭 = `usd-krw-futures` (iOS 이중 렌더 버그 전례)
- 히스토리 필드명 비대칭 주의: FX는 `rate`, source는 `triggered_rate`
- 탭별 source 히스토리는 `asset` 필터를 최초 load·retry·pull-to-refresh 모두에 유지한다
  (`ios/FXi/Views/Components/SourceAlertHistorySheet.swift:12-13,29,61,72`).
- KRX row 2차 필터(응답·cache·in-flight event·tap·analytics 이전) 재검증
- premium 테더 editor 전용 UID-scoped `lastSelectedSource`를 만들고 저장 성공 시에만 갱신한다. free preview 및
  USD/KRX 단일-source scope는 이 preference를 읽거나 쓰지 않는다
- family soft cap 30(초과 기존 row 편집·삭제 허용), `source_rate_alert` parser/refresher, 무료 preview는 D26 동반
- S7 `AlertFamilyRefresherRegistry`에 source refresher와 lifecycle adapter를 등록
- **DoD**: 거래소·KRX source alert CRUD/history/FCM end-to-end / 현 서버 payload와 once/repeat 발송 의미 정합 /
  SV-1에서 KRX 미승인 신규 FCM·setting 전이·history 0 / SV-2와 client filter로 설정·히스토리·picker·tap 0 /
  **asset filter 전 경로 유지 및 테더/KRX history row 혼입 0** /
  **source** inline toggle의 OS permission prompt 0·추가/저장 진입 permission flow /
  visible notification의 foreground·background·process-killed 동작 / 무료 preview side effect 0

### S9 — 비교 · 김프 (`comparison_alert` · `sync_alerts`)
- absolute = Tether와 USD/JPY/EUR 각 탭 내부(순서 무관, threshold ≥ 0, canonical 정렬 응답 수용),
  signed = Tether 전용(음수 = 역프)
- pair 편집 = **create 성공 후 old delete**(새 id). old delete 실패 시 **새 row는 유지**하고 '기존 알림 삭제 실패'를
  사용자에게 노출하고 편집 sheet를 닫지 않는다(404는 성공 취급). 로컬 목록에는 old+new가 모두 남으며 사용자가
  old를 수동 삭제한다 — iOS `ComparisonAlertViewModel.swift:219-239`, `ComparisonAlertAddSheet.swift:425-429` 계약이다.
  **보상 삭제·authoritative refetch·자동 reconciliation은 넣지 않는다**. 저장 전 중복 차단 UI
- family soft cap 30(김프+비교 합산, 초과 기존 row 편집·삭제 허용), `comparison_alert` parser/refresher,
  S7 registry에 comparison handler를 등록해 이 시점부터 `sync_alerts` pending 경로가 bank+source+comparison 3 family를
  authoritative refetch(일반 foreground 복귀는 S7의 family별 디바운스 규칙을 따른다), 무료 preview는 D26 동반
- 각 섹션 히스토리는 **`tab` + `diff_type`**(김프=`signed` / 비교=`absolute`)으로 서버 필터를 걸어 조회한다
  (iOS `ComparisonAlertHistorySheet.swift:32`; 재시도·pull-to-refresh도 같은 필터). 필터 없이 구현하면 김프 시트에
  일반 비교 발송 기록이 섞인다
- KRX가 어느 leg든 포함되면 현재 entitlement를 **event/store/tap/analytics 전에** 재검증한다
- **DoD**: absolute 4탭 + signed Tether / create 실패 시 old 보존+delete 미호출 /
  old delete 404는 성공 취급+local old 제거 / 그 외 delete 실패 시 old+new 유지+sheet 유지+수동 삭제 고지(자동 refetch 0) /
  **섹션 간 히스토리 row 혼입 0** / 현 evaluator spread·fallback 의미 정합 /
  SV-1에서 KRX 포함 pair 미승인 신규 FCM·setting 전이·history 0 / SV-2와 client filter로 설정·히스토리·tap 0 /
  visible FCM foreground·background·process-killed 동작 /
  `is_repeat` string golden / **comparison·김프** inline toggle의 OS permission prompt 0·추가 진입 permission flow
  (save-time defensive prompt는 요구하지 않음) / 무료 UI network·권한·FCM side effect 0 /
  테더 탭 최종 섹션 순서 **Graph → 시세 → 거래소 가격알림 → 김프 → 비교**

### S10 — 뉴스 · 설정 · 계정삭제 · preview polish
- 뉴스: 프리미엄 호스트 필터(`fx.kbstar.com`, `rreport.einfomax.co.kr`) + 2줄 배너, `report_pdf`는 외부 브라우저
- KB 기사는 v2.0.0에서 외부 브라우저로 연다(S10-3 설계 C, 2026-11-29). 앱에는 KB 전용 mixed-content·cleartext
  예외가 없고, 뉴스 탭에서 탭한 KB 링크와 상세에 직접 전달·복원된 KB URL은 인앱 상세 WebView에 로드하지 않는다.
  iOS(인앱 추출 표시)와의 차이는 v2.0.0의 알려진 차이다.
  인앱 KB 상세(native parser, 또는 문서 시작 주입 + 제어된 3xx 검증)는 별도 계획/GO다
- 설정 IA: 알림 권한 섹션, 비구독은 평가 메뉴 숨김
- 계정삭제 UI/E2E: S1 push coordinator `registration hold`로 신규 POST를 먼저 닫고 in-flight를 drain → **서버 요청 전에**
  backup 제외 `DeletionPending(uid,REQUESTING_SERVER)`를 persist해 Root와 모든 data-plane/topic/Graph/free fetch·mutation·FCM
  admission을 차단 → idempotent `DELETE /api/user/me` 실행. 204 뒤 phase를 `SERVER_DELETED`로 persist하고 user/KRX epoch
  rotate·local/RevenueCat/user cache purge → Firebase Auth 삭제 직전에 `FIREBASE_DELETE_IN_FLIGHT`을 persist하고, SDK 성공 뒤
  `FIREBASE_DELETED`를 persist한다. 이 purge는 active deletion record/request id/phase와 완료되지 않은 push/access purge journal을
  보존하며, **`DeletionFinalizer`만** `FIREBASE_DELETED` terminal local cleanup 뒤 deletion record를 마지막으로 clear한다. SV-4 protocol을 사용하면
  `X-Account-Deletion-Protocol: 2`와 network 전 persist한 `deletion_request_id`를 보내고
  `FirebaseAuthInvalidUserException/ERROR_USER_NOT_FOUND`는 이미 삭제된 성공으로 normalize한다
  (`ERROR_USER_DISABLED`는 삭제 완료가 아니므로 성공 처리하지 않는다). Firebase 삭제가 실패해 auth token이 살아 있어도 tombstone이 Root보다 먼저 복원되어 허용 작업은
  재인증/Firebase 삭제 재시도뿐이며 서버 row/device를 다시 만들지 않는다. 성공하면 sign-out 뒤 tombstone을 clear한다
- startup에서 phase가 **`FIREBASE_DELETE_IN_FLIGHT`**이고 phase owner가 last-auth UID와 맞으며 coordinator 밖의 explicit
  sign-out이 없었는데 `auth.currentUser==null`이면 현재 설치의 Firebase delete terminal success로 normalize해 멱등 local purge/sign-out
  후 tombstone을 clear한다. `SERVER_DELETED+currentUser null`은 아직 SDK delete 호출 전일 수 있으므로 성공이 아니다. 재인증해 delete를
  수행하거나 SV-4 receipt status가 `finalized`임을 증명할 때까지 tombstone을 유지한다. `pending`은 locked retry UI,
  `not_found`는 재인증·DELETE 재시도이며 token-expired/network/disabled도 success로 세탁하지 않는다
- startup phase가 `FIREBASE_DELETED`면 auth restore 상태와 무관하게 remote delete가 이미 성공한 정본이므로 local purge/sign-out을
  멱등 완료하고 tombstone을 clear한다. 이 phase persist 직후 crash가 locked UI로 영구 잔류하지 않는다
- 사용자가 서버 요청 **전** 취소했거나 bytes 미전송이 증명된 local 실패만 tombstone/hold를 해제한다. timeout/5xx처럼 commit
  여부가 모호하면 tombstone을 유지하고 동일 DELETE를 재시도한다(0-row 재삭제도 204). 확정 401은 재인증 뒤 재시도하거나,
  요청이 DB 삭제 전에 거부됐음을 typed contract로 확인한 경우에만 사용자 취소를 허용한다. 서버 성공 뒤 Firebase 실패는
  부분성공 안내 + Firebase 삭제 재시도 CTA를 제공하며 process death 뒤에도 같은 phase에서 복구한다
- SV-4를 후속 배포한 뒤에는 app-data clear/reinstall/다른 기기의 typed `410 account_deletion_pending`도 일반 오류나
  Free로 가지 않고 local `DeletionPending(SERVER_DELETED)`을 재구성한다. SV-4 전에는 S10 보증 범위가 **현재 설치의
  crash/process-death**까지이며 기존 cross-device 재생성 공백은 후속 위험으로 명시한다
- 무료 알림 preview polish
- **S10 준비 판정**: `news_cache.json`은 호환 fixture로 유지 여부를 확인하고 decode 실패 시 재조회한다. 삭제 phase·허가 생산자와 재시작 계약을 준비하되, 운영 purger가 placeholder인 동안 계정삭제 후 domain purge·journal 정산·finalizer 완료를 선언하지 않는다
- **최종 DoD(P3-i 활성화 뒤 실제 purger로 재검증)**: premium host 필터/free banner / KB WebView와 external fallback 실기기 smoke / deletion hold 중 token 회전 POST 0 /
  request 전 cancel은 admission 복원 / timeout·5xx·204 직후·Firebase 실패 각 process-death 지점에서
  API·WS·mutation·register-device 0 및 idempotent retry CTA만 노출 / Firebase remote success 직후 callback 전 crash에서
  `FIREBASE_DELETE_IN_FLIGHT+currentUser null`이 terminal local success / Firebase success 또는 user-not-found 뒤
  204→domain purge 각 crash 경계에서 deletion control record 보존 / `FIREBASE_DELETED` persist 직후 crash recovery /
  sign-out·finalizer-owned tombstone clear·UID-scoped domain store 0

### S11 — 릴리스
- versionCode = Play Console 실제 최대값 + 1 (업로드 직전 확정).
- **arming 검증(D24)**: v2-ON minified CI → internal/closed ON artifact → public ON AAB.
  AAB의 gate 값, artifact SHA, versionCode/name, applicationId, signing certificate를 evidence에 기록한다.
  arming·build·Play upload·rollout 확대는 각각 별도 GO다.
- **서버 evidence**: 정확한 SHA/config, SV-1의 모든 visible-alert call-site gate와 low-level tripwire,
  SV-2 filter-before-limit, D30 internal IPC 인증·worker/replica=1 inventory·**D30-CANARY 단일 게이트**,
  실제 scheduler/hana/woori subprocess FCM smoke, gated rollback rehearsal를 증명한다.
  deny 뒤 FCM/setting/history/token mutation 0과 allow+FCM success 뒤 현 once/repeat/history 전이를 함께 확인한다.
  D30 nginx runbook의 1차/2차 pre/post container ID·`StartedAt`, host/runtime config SHA-256,
  nginx 구조 검사, 외부 internal 404와 `internal_auth_nonloopback_total` 불변, 최종 `/health`·대표 API 결과를 같은 evidence에 봉인한다.
  multi-process `RotatingFileHandler`가 쓰는 `app.log`/admin reader만을 child evidence 정본으로 삼지 않고,
  세 spawn 경로의 child/cleanup 증거는 bounded Docker log와 PID/PGID inventory에서도 함께 수집한다.
- **관측 범위**: family·sender path별 authorization allow/deny/UNKNOWN, ungated attempt, FCM accepted/failure/latency,
  invalid-token, register-device 결과, enabled 설정+device 0 baseline을 저장한다. client ACK가 없으므로
  FCM accepted를 단말 표시나 impression으로 표현하지 않는다.
- 4상태(로그아웃/free/premium/premium+KRX) × v1 upgrade/backup restore/process death ×
  FCM foreground/background/process-killed 수신·표시·tap/refetch matrix를 통과한다.
  Android v1.2.2의 bank `rate_alert` 회귀와 새 source/comparison family의 구버전 제한도 별도 smoke/known risk로 기록한다.
- Graph 성능(v2.0.0): S5의 'v2.0.0 성능 조건'으로 얻은 측정과 사용자의 수용을 S11의 candidate 증거로 함께 쓴다. 같은
  source를 두 번 재는 비교가 되므로 별도의 재측정과 회귀 비교는 적용하지 않는다. 이 측정은 SV-1 관찰 및 Play
  Internal·Closed 단계와 병행할 수 있다. 공개 1% 진입 전까지 공개 후보와 일치하는 유효한 정식 측정, 사용자의 수용,
  기준값 봉인을 완료해야 하며, 하나라도 충족하지 못하면 공개를 보류한다. 그 밖의 단계별 진입 조건과 별도 승인은 유지한다.
- Graph 성능(다음 업데이트부터): S5와 같은 고정 실기기·fixture·세 독립 여정·3개 유효 run 중앙값으로 candidate를 재고,
  봉인된 기준값 `B95`·`B99`보다 승인된 여유값을 넘게 느려진 여정이 하나라도 있으면 출시를 막는다. 여유값과 판정 규칙은
  그 정식 측정 전에 사용자 승인으로 정해 판정기에 반영한다. 승인된 규칙이 없으면 출시를 막는다.
  candidate도 source commit SHA, target benchmark APK SHA, macrobenchmark test APK SHA,
  fixture payload SHA, parser SHA, harness dependency lock/resolved graph와 library version, target production
  dependency graph·R8 rules SHA, device/preflight, 결과 JSON·Perfetto trace를 같은 schema로 봉인한다.
  **macrobenchmark test APK·fixture payload·parser·harness dependency lock/resolved graph·library version과
  device/preflight 측정 계약은 기준값과 byte-identical**해야 한다. 하나라도 바뀌면 기존 기준값을 비교에 쓰거나
  단순 재시도하지 않고, 새 기준값을 만든 뒤 별도 승인하여 교체한다. 승인된 회귀 규칙을 넣느라 parser만 바뀐 때에는
  보존한 원시 결과를 새 parser로 다시 계산해 같은 `B95`·`B99`가 나오는지 확인하고 교체를 승인받는다. candidate의
  source commit과 target benchmark APK SHA가 기준값과 다른 것은 정상이며 그 차이를 기록한다.
- public AAB의 검증(candidate는 위에서 측정한 출시 후보다):
  public AAB는 candidate와 **같은 source commit·version catalog/lock·production dependency graph·R8 rules 입력**에서
  산출하고 AAB SHA를 기록한다. 차이는 승인된 signing/variant 설정과 benchmark-only fixture overlay뿐임을
  build provenance와 public artifact source scan으로 증명하며, public AAB에 fixture action·payload·우회 branch가 있으면 fail한다.
  (S6-4b-2에서 이관, 2026-11-03 사용자 결정) 위 입력 일치·provenance·source scan과 fixture action·payload(fixture 자산 포함)·우회
  branch 검사를 그대로 유지하고, 실제 public AAB의 **모든 module 최종 dex**에서 S5 fixture 전체(`com.jay.fxi.s5fixture.`·
  `okhttp3.mockwebserver.`)·D17 probe(`Lcom/jay/fxi/s5fixture/S5PurityProbe;`)·journal(`S5PurityJournal`) 유출 0을 직접 검사한다.
  현 `tools/performance/verify_s5_benchmark_artifacts.py`의 `dex_dump()`는 APK 루트 `classes*.dex`만 읽으므로 AAB에 그대로 쓰지
  않는다. AAB를 읽는 검사 경로를 S11에서 만들고, 그 검사 자체의 양성(정상 AAB 통과)·음성(유출 주입 AAB fail) 검증도 S11 책임이다.
  이 검사가 미실행이거나 실패하면 public 배포 관문을 통과하지 않는다. S6-4b-2의 `ciMinified` 결과는 OFF 준비 단계의 완료
  근거일 뿐 release와의 동등성 증명이 아니며 이 검사를 대신하지 않는다.
- 종전의 `B99 + 2.0ms` 상한은 적용하지 않는다. 다음 업데이트의 여유값도 결과 관측 전에 고정하며, 수치·원인 기록만으로
  통과를 대체하지 않는다. v2.0.0의 사용자 수용 말고 다른 기준 완화가 필요하면 릴리스 현장에서 묵시적으로
  처리하지 않고 이 계획의 명시적 개정으로 되돌린다.
- legacy REST 호출·WS `rates` 소비 0을 proxy/network assertion과 source scan으로 증명한다.
- USDT source evaluator owner는 source별 단일이어야 한다. 정상 v2는
  `USDT_LEGACY_REST_POLLING_ENABLED=false`이고 enabled WS/fallback owner만 발화한다.
- Internal 단계에 들어가기 전에 S7 premium Home·복귀 관찰 O1을 완료한다. U3a-1 뒤 U3a-2 전에 저부하로 시작한 API 32 온라인 fixture에서 FCM 주입 없이 같은 PID로 최대 20회 관찰한다. 대상 MainActivity의 포커스 상실 input-dispatch timeout이 한 번이라도 확인되면 원인을 조사·시정하고 같은 조건에서 20회 미재현을 확인할 때까지 Internal을 포함한 rollout을 보류한다. 유효한 20회 미재현이면 O1을 닫고 단계 확대에는 기존 ANR 품질 중단 기준을 적용한다. 무효·미확인은 재관찰하고, 연속 2회면 멈추고 사용자에게 보고한다. 정의와 증거는 `R4c/S7/s7u3a/`의 O1 결정·실행 기록에 둔다(2026-11-20 사용자 위임에 따른 Claude·Codex 합의).
- rollout 순서: Debug contract/integration → ON-minified R8 → Internal 24h → Closed 48h →
  staged 1%/24h → 5%/24h → 20%/48h → 50%/48h → 100%.
  각 확대는 dashboard snapshot과 별도 GO를 요구한다.
- **즉시 중단**: SV-1 authorization 없이 시작된 신규 KRX FCM RPC 1건, SV-2의 무권한 KRX settings/history 1건,
  ungated sender 1건, D30 worker/replica 2 이상·외부 probe의 FastAPI internal handler 도달·구 token 허용 또는
  D30-CANARY `infrastructure zero` 위반 1건,
  legacy data 소비 1건, auth account-crossing app-owned state 1건.
  revoke 전에 이미 broker가 수락한 stale tray는 v2 hard-zero gate가 아니라 incident로 기록하고 후속 문서의 재검토 trigger로 삼는다.
- 품질 중단: Play bad-behavior threshold 초과, v1 baseline 대비 crash-free users 0.2%p 이상 하락,
  ANR 0.2%p 이상 상승, server-confirmed premium의 잘못된 `premium_required` 1건.
- **DoD**: 위 evidence(v2.0.0은 유효한 Graph 성능 측정과 사용자의 수용 포함) + SV-1/SV-2 production 검증 +
  arming GO + Play upload GO. 미기입 SHA/config/threshold가 있으면 release blocked다. v2.0.0의 회귀 한도는 미기입이
  아니라 '적용 제외'로 적는다.

---

## 8. 교차 검증 매트릭스 · rollback 원칙

> 슬라이스별 완료 조건은 §6 · §7 각 항목에 **인라인**으로 둔다(같은 내용을 두 곳에 적으면 반드시 어긋난다 —
> 이 리포의 반복 실패 사례). 이 절은 **슬라이스를 가로지르는** 검증만 다룬다.

### 8.1 접근 상태 4종 × 표면

| 표면 | 로그아웃 | 무료(로그인) | Premium 일반 | Premium + KRX 승인 |
| --- | --- | --- | --- | --- |
| 화면 | Login only | 5탭(무료) | 5탭(프리미엄) | 5탭 + KRX |
| 데이터 | 없음 | `/api/v2/free/snapshot` | topic WS + bootstrap + Graph V2 | + `krx:*` |
| WS | 0 | **0** | 연결 | 연결 |
| FCM 등록 | 0 | **0** | 등록 | 등록 |
| 알림 mutation | 0 | **0** | 전체 | 전체 |
| app-owned KRX 데이터·UI 흔적 | 0 | **0** | **0** | 노출 |

### 8.2 교차 테스트
- **계약 fixture**: 전 topic, ACK/error/lease, DXY, 무료 4탭×4기간, Graph, 알림 3 family, FCM 4 type
- **premium state**: 새 UID resolving, 200 pending, stable false/true, 판정 불가 last-good, purchase propagation probe,
  HTTP 403, WS `premium_required`, fresh recovery, `.forceEntitlements`/`.forcePremium` query 분리,
  **판정 불가 반복 후에도 기존 grant 유지**(시간 만료 없음), **200+pending에 실린 `krx_visible=false` 즉시 적용**,
  code 없는/미지 403의 선제 KRX purge 0, pending/실패 단일 retry owner·hard floor·취소/late-generation fence,
  반복 pending false의 KRX teardown 1회, late-response `userAccessEpoch`/`krxCapabilityEpoch` fence
  - sequence A: fresh ACTIVE + KRX true + `mayContainKrxData=true`를 먼저 만든 뒤 pending(false) 적용 → premium은
    `PremiumConfirmed` 유지 / KRX false / capability epoch rotate+purge 정확히 1회 / 동일 pending 반복 시 추가 rotate·purge 0
  - sequence B: fresh ACTIVE + KRX true를 먼저 만든 뒤 503·최종 401·code 없는/미지 403·decode/protocol 오류를 각각 주입 →
    premium/KRX true와 user/KRX epoch 불변, affected operation만 중단, 재확인 예약만 1 owner
- **merger**: stale / equal / newer, missing ≠ delete, wrong asset, KRX 오염
- **topic**: bootstrap↔WS 경합, reconnect, lease 0·same-id hard-expiry, absolute delivery deadline, whole/per-topic 오류표,
  body retry-after, UID/`userAccessEpoch`/`krxCapabilityEpoch` 전환
- **무료**: 4탭 × 4기간 조합, rate/series/provenance KRX 오염 (스케줄러·expiry 세부는 S2 DoD 소관 — 여기서 재기술하지 않는다)
- **알림**: tri-state JSON, signed/absolute, pair 변경, once/repeat, 발송 히스토리 3종,
  nullable old row, 기본 100/최대 200, SV-1 allow/deny 뒤 현 setting/history 전이, SV-2 filter-before-limit,
  D30 동일 UID single-flight·runtime budget·IPC down/timeout deny/no-mutation
- **FCM**: 현 `notification+data` visible 3 type + data-only silent `sync_alerts` golden,
  foreground/background/process-killed 표시 차이, foreground local state·tap family refetch, force-stop 뒤 정상 load,
  unknown type, string `is_repeat`, missing/malformed id, legacy Android v1 bank alert 회귀
- **보안**: `krx_visible=false`에서 app-owned UI·cache·settings/history·tap·접근성·analytics 0,
  SV-1 철회 관측 뒤 신규 KRX RPC 0. 철회 전 broker-accepted tray는 별도 known risk
- **migration**: 1.2.2 → 2.0.0, process death, 계정 교체, 백업 복원
- **release**: R8 serialization, API 26/33/36, FCM cold start, RevenueCat 복원
- **production E2E**: 무료 / premium 일반 / premium KRX 승인 3계정(+로그아웃)
- **network assertion**: legacy REST 호출 0, WS `rates` 소비 0

### 8.3 rollback 원칙
- v2 내부에 legacy fallback 스위치를 **두지 않는다**(D22)
- 배포 전 슬라이스 rollback = 기록된 commit set의 승인된 revert 또는 follow-up patch(수정·commit·push GO 각각 필요)
- 출시 후 = Play staged rollout 중단 + forward-fix. 이미 설치된 cohort는 rollout 중단으로 회수되지 않는다
- 서버 sender rollback = SV-1 `enforce`를 유지한 gated legacy 또는 SV-1 `pause`만 허용. ungated mode 전환 금지,
  SV-0 canary/central을 실제 배포한 경우에만 central drain/backlog 처리를 포함한 rehearsal을 production rollout 전에 증명

---

## 9. 마이그레이션 · legacy 제거 증명

### 9.1 v1 → v2 로컬 상태
v1 store는 소유권 또는 shape가 v2 계약과 맞지 않으므로 **이관보다 안전한 reset/purge**가 기본이다. 삭제는 새 소비자로
전환된 슬라이스가 소유하며 S1에서 선행 삭제하지 않는다.

| 대상 | 처리 | 소유 슬라이스 |
| --- | --- | --- |
| DataStore `fxi_cache`의 `rates`, `rates_timestamp` | decode/이관 없이 key 삭제 | **S3**, legacy rate consumer cutover와 원자적 |
| DataStore `fxi_cache`의 `last_bank_*` | v1 값은 UID 소유권 불명이라 이관하지 않음; v2 UID-scoped alert selection store 배선 후 삭제 | **S7** |
| 파일 `graph_cache_*.json` | v1 shape decode 없이 삭제 | **S4**, Graph V2 cutover와 원자적 |
| DataStore `fxi_graph_preferences` (`selected_sources`, `dxy_visible`) | v2 series id와 달라 reset | **S4** |
| DataStore `fxi_bank_preferences` (`ordered_banks`) | UID 소유권을 증명할 수 없어 변환 이관 금지; v2 UID 기본값 생성 후 legacy 삭제 | **S1.5** |
| `news_cache.json` | 모델 호환 fixture가 통과하면 유지; 실패/손상은 기존 decode-fail→refetch. 무조건 삭제하지 않음 | **S10** 확인 |
| Android Auto Backup | 아래 명시 allowlist/exclude 계약 적용 | **S1** |

- v1 OS tray와 FCM broker queue는 로컬 DataStore migration 대상이 아니다. 이미 보이는 tray는 update에서는 안드로이드가,
  logout에서는 앱의 `cancelAll()`이 best-effort로 정리하지만(동결 후 23번) 아직 전달되지 않은 broker message의 회수는 보증하지 않는다
- `PackageInfo.firstInstallTime < lastUpdateTime`은 v1 backup restore와 실제 in-place upgrade를 구분하지 못하므로 migration
  provenance로 사용하지 않는다. 소유권을 증명할 수 없는 v1 bank order/visibility와 `last_bank_*`를 현재 UID에 귀속하지 않는다
- migration journal은 대상별 `detected → consumer_cutover → legacy_deleted`를 기록한다. 각 target의 새 저장소 commit과
  소비자 전환이 성공한 뒤에만 legacy를 삭제하며, crash 후 재실행은 delete/commit을 멱등하게 반복한다.
  journal·legacy cache·token·capability는 backup에서 제외해 marker만/legacy만 복원되는 조합을 만들지 않는다
  - **예외 — `fxi_bank_preferences` 이 한 target에 한해 journal 전이를 요구하지 않는다.** 소비자 전환이 이미
    끝났고(v2 row preference store), commit할 새 상태가 없으며(:814가 변환 이관을 금지하므로 "저장된 선호 없음"
    이라는 부재 자체가 v2 기본값이라 쓰기가 0), 삭제는 파일 제거라 재실행이 멱등하고 거부는 성공으로 보고되지
    않는다. `detected → consumer_cutover → legacy_deleted`가 순서 지을 것이 남아 있지 않다. `RetiredStores`가
    이 경로를 맡는다. **이 예외는 여기서 끝난다** — "변환 없이 삭제"라는 성질만으로는 예외가 되지 않는다.
    S3의 `rates`·`rates_timestamp`도 decode/이관 없이 지우지만 그쪽은 소비자 준비를 확인한 뒤 journal을 거쳐
    지운다(`RatesCacheCutover`). 그 target을 포함해 다른 모든 target의 journal·cutover 계약은 그대로다
- backup **allowlist 후보**는 UID-scoped last tab, bank/source order·visibility, free/premium graph visible+initialized,
  premium alert last-selected bank/source, 순수 UI section expansion으로 한정한다. 각 설정은 UID별 key나 그 설정의 소유
  UID를 갖고, 읽을 때 현재 UID와 같은지 확인해야 한다(XML은 파일 안의 UID를 검사하지 못한다). 이 조건과 아래 제외
  상태와의 물리적 분리를 함께 충족하는 순수 설정 DataStore 파일만 허용 목록에 넣는다
- v2.0.0에서 실제로 허용하는 파일은 `fxi_user_intent`·`fxi_free_graph`·`fxi_free_tab` 셋이다. 구독자 그래프 선택을 담는
  `fxi_backupable_user_intent`는 UID별 입장 검증을 마치고 허용 목록을 따로 개정하기 전까지 제외한다(동결 후 22번)
- **exclude 파일**(목록에 없으면 제외된다): Firebase/FCM token, Firebase 로그인 정보와 설치 번호 파일, `PendingPushTeardown`/`pushTransitionEpoch`,
  permission-prompt/push admission 상태, server premium/KRX capability, `userAccessEpoch`/`krxCapabilityEpoch`와
  `mayContain*Data`, topic/free/graph/news/settings/history cache, pending tap/sync, deletion tombstone, migration/purge journal.
  한 DataStore 안 key 선택 backup은 불가능하므로
  allowlist 값과 이 상태를 같은 `.preferences_pb` 파일에 섞지 않는다
- 동일 file allowlist를 API 31+ `data_extraction_rules.xml`의 **`cloud-backup`과 `device-transfer` 둘 다**에 명시하고,
  API ≤30 `backup_rules.xml`의 `full-backup-content`에도 동일하게 명시한다. S1 fixture는 API 30 full backup과 API 36
  cloud+D2D payload/restore에서 allowlisted 파일만 돌아오고 token·epoch·cache·journal은 생성되지 않음을 검증한다
- logout/계정 전환/계정삭제의 domain data는 `UserScopePurger`, KRX 철회는 `CapabilityScopePurger`를 사용한다(§7 S1).
  active deletion/access/push/purge control journal은 해당 finalizer 완료 전 `UserScopePurger`가 지우지 않는다
  capability purge는 KRX server-derived cache/live/settings-history response/pending tap만 지우고 source raw preference는 보존한다

### 9.2 legacy 제거 증명
- 삭제 대상: `SampleData`, `SamplePreviewViewModel`, `SampleAlertAddSheet`, `SampleAlertSection`, `SampleAlertTriggerBanner`, `SampleAlertSetting`(6) + `LockedPreviewScreen` 재작성 + `RootScreen`의 SignedOut preview 분기 + legacy rate/graph DTO·repository·VM
- **소비자 0을 먼저 만들고 그 슬라이스 안에서 삭제**한다(반쪽 삭제 금지)
- 증명: 네트워크 assertion 테스트(legacy 경로 호출 0) + 소스 스캔 trip-wire
- 별건 정리(v2 무관, 별도 커밋): repo 루트 `com/revenuecat/purchases/*.kt` tracked 사본

---

## 10. 공개 rollout 게이트 · 후속 트랙

### 10.1 공개 rollout 게이트
> **SV-1·SV-2는 Android 구현의 직렬 선행조건은 아니다.** 서버와 병렬로 진행할 수 있지만 production
> 배포·운영 검증 전에는 Android v2 공개 rollout을 시작하지 않는다. 두 gate는 iOS v2에도 공통이다.

- 허용: Android 개발, 내부 테스트, Play 비공개/폐쇄 테스트.
- 차단: 최초 production rollout.
- SV-1 완료는 subprocess를 포함한 **모든** visible-alert sender가 enforce이고 low-level ungated call이 0인 상태다.
  D30 worker=1/replica=1, nginx direct external 404 + FastAPI handler 미도달, nginx 2단 재생성 evidence,
  세 child spawn token 상속과 **D30-CANARY 단일 게이트 전 항목**도
  포함한다(별도 ‘3개 지표 0’ 사본을 만들지 않는다).
- SV-2 완료는 KRX settings/history가 SQL ORDER BY/LIMIT 전에 필터되고 G1/G2/G3 각 OFF에서 0건인 상태다.
- SV-0·deferred SV-3·SV-4는 공개 차단 조건이 아니다.
- 이유: visible notification은 background/killed에서 OS가 먼저 표시하므로 client만으로 무권한 신규 push를 막을 수 없다.
- 이미 broker가 수락한 message의 사후 회수, TTL/age tier, delivery ACK는 이번 gate에 포함하지 않는다.
  이는 양 플랫폼 공통 known risk이며 후속 문서의 사건 기반 범위다.

### 10.2 rollout 전 최종 확인 (문서 신뢰 금지, 운영 실측)
아래는 **public 기대값**이며 mismatch는 즉시 block이다.

| config / owner | public 기대값 |
| --- | --- |
| `TOPIC_DISPATCHER_ENABLED`, `FX_TOPIC_ENABLED` | `true`, `true` |
| `WS_TOPIC_AUTH_STAGE` | `enforce_authenticated_premium` (exact string; 정규화·fallback 금지) |
| `KRX_FUTURES_ENABLED`, `KRX_CLIENT_DISTRIBUTION_ENABLED` | 둘 다 `true` |
| `COMPARISON_ALERT_ENABLED`, `KRX_ALERT_EVALUATOR_ENABLED` | 둘 다 `true` |
| SV-1 alert authorization mode | `enforce`, selector=`all`; old binary/orphan sender 0 |
| `USDT_LEGACY_REST_POLLING_ENABLED` | `false` |
| USDT WS 5종 + supervisor | 전부 `true` |
| `TETHER_TOPIC_TRIGGER_MODE`, `BANK_INVESTING_TOPIC_TRIGGER_MODE` | 둘 다 `direct_coalesced` |
| visible alert transport | 3 family 모두 현 `notification+data`; `sync_alerts`만 data-only silent |
| delivery ACK / event ledger / Android delivery profile | **없음** — v2.0에서 요구하거나 green 신호로 사용 금지 |

- 배포된 server SHA·migration·환경 snapshot과 S11 evidence가 일치해야 한다.
- D30 nginx deny는 route보다 먼저 로드됐고 FastAPI 재생성 뒤 nginx가 다시 재생성됐음을 container identity로 확인한다.
  최종 host/runtime config SHA-256 일치, 외부 internal 404·handler counter 불변, `/health`·대표 API green이 모두 필요하다.
- SV-1이 bank/source/comparison의 실제 in-process·subprocess 경로에서 동작하고,
  deny 뒤 FCM·setting 전이·history·token mutation이 0인지 확인한다.
- SV-2가 KRX row를 ORDER BY/LIMIT 전에 거르고 응답 `total_count`도 필터 후 페이지 길이인지 확인한다.
- 로그아웃/free/premium/premium+KRX **4계정** read-only access matrix와 실제 FCM
  foreground/background/process-killed smoke를 수행한다.
- 위 4계정 확인의 premium 계정으로 실기기에서 출시형 빌드를 사용해 premium 화면의 Home → 앱 복귀를 1회 수행하고, premium 화면·상태 복귀 여부와 대상 앱의 크래시·ANR 건수를 단말·빌드와 함께 기록한다.
- allow+FCM success 뒤 once/repeat/발송 히스토리가 현 iOS/server 의미와 맞는지 확인한다.
- gated sender 유지 또는 alert pause rollback rehearsal를 완료한다.


### 10.3 후속 트랙 (Android 출시 **비차단**)
- iOS 비교알림 KRX 필터 누락 — `ComparisonAlertViewModel.swift` / `ComparisonAlertSection.swift`에 `krxVisible` 참조 0건
- iOS ▲▼ cue 타이머가 latest-wins 아님 + Reduce Motion에서 `previousRate` 미갱신 (`SourceRateBarView.swift:169,185-191`)
- iOS source 목록 effective 투영이 비는 경우(저장값이 KRX 단독일 때) 처리 부재
- iOS `TetherTopicData.allEntries`가 `usd_krw_futures`를 병합(`TopicMessage.swift:71`)
- iOS Graph V2는 UI에는 `gated(response)`를 쓰지만 disk에는 raw `response`를 저장하고 revoke 시 raw cache를
  삭제·재저장하지 않아 KRX series가 남는다(`GraphV2ViewModel.swift:286-299,454-458`)
- 알림 tap의 tab/section/setting deep-link는 iOS가 현재 TODO이므로 양 플랫폼 공통 route 계약을 정할 때 함께 추가
- 알림 전달 지연·오래된 값·FCM 수락 후 미표시·계정 전환 뒤 broker 잔존 message의 후속 설계는
  `ANDROID_NOTIFICATION_RELIABILITY_FOLLOWUP.md`에서 통합 추적한다. v2.0 release gate가 아니다
- (해소됨) iOS·Android last-good 정책은 **정렬 완료** — O5 회수로 양 플랫폼 모두 클라이언트 시간 상한 없음. 실제 철회 지연·오래된 KRX 잔상 또는 `premium_pending` false로 인한 오강등 사건이 관측되면 **양 플랫폼 공통 후속**으로 연다
- 서버 `RotatingFileHandler`의 multi-process/cron writer 경합과 base-file-only admin reader를 단일 writer 또는
  rotation-aware reader로 정리. v2.0에서는 Docker log를 child evidence의 독립 보조 사본으로 쓰되 근본 해결로 표현하지 않음
- Android 전체 다국어화 / multi-module 분리
- 서버 Stage B(legacy 종료): 양 플랫폼 구버전 활성 사용자 <1% + grace(ADR-039 S4 미결)

---

## 부록 A — 본 계획이 코드로 확인한 사실 (감사용)

| 사실 | 위치 |
| --- | --- |
| 은행 알림이 크롤러 저장 경로에서 인라인 발송 | `exchange-rate/app/crud.py:686,744,660` |
| shinhan·ibk·nh·sc는 항상 subprocess | `app/scheduler.py:308`, `app/crawlers/runner.py:37-40` |
| bridge는 IPC 아님(동일 프로세스 main loop 마샬링) | `app/topic_trigger_bridge.py:31,40` |
| 발송 경로에 premium 재확인 없음 | `app/crud.py:2234`, `alert_storage_backend.py`, `comparison_evaluator.py` |
| webhook은 캐시 무효화만 — 그나마 **FastAPI 프로세스의 `_cache`에만** 미친다 | `app/webhooks.py:90` → `app/subscription.py:130-140` |
| premium 캐시는 **process-local in-memory** — subprocess는 매 실행 첫 관측이 cold이고 cross-run cache·webhook 무효화를 공유하지 않지만, 같은 runner 안 후속 호출에는 로컬 cache가 적용될 수 있음 | `app/subscription.py:42,93`, `app/crawlers/runner.py:49-85` |
| 캐시 miss + 확정 비구독은 INACTIVE가 아니라 **PENDING**으로 접힌다(회귀 잠금 있음) | `app/subscription.py:443-452`, `tests/test_subscription_clock.py:352-356` |
| typed premium 분류는 이미 존재 | `app/subscription.py:195,201,202`, `app/topic_authorization.py:179` |
| `Determined`에 `expires_at` 없음 | `app/subscription.py:150` |
| premium 캐시에 `expires_at` 없음 | `app/subscription.py:75` (`CACHE_TTL=5m`, `CACHE_STALE_TTL=1h`) |
| 현 `EntitlementCache`·`PendingCache`에는 lock/single-flight 없음 | `app/subscription.py:38-117` |
| 히스토리 LIMIT이 SQL, entitlement 필터 없음 | `app/crud.py:3590-3593` |
| KRX entitlement 게이트는 mutation 4곳뿐 | `app/main.py:4099,4222,4478,4570` |
| 향후 register-device에 gate를 넣을 경우 현재 try 내부 HTTPException은 500으로 덮일 위험 | `app/main.py:3701,3727-3729` |
| nginx 429에 Retry-After 없음 | `nginx/conf.d/default.conf:19,25,88-90,116-119` |
| Redis 연결은 FastAPI lifespan에서만 수행되고 crawler runner에는 connect/close가 없음 | `app/main.py:599-611`, `app/crawlers/runner.py:49-85` |
| Redis wrapper는 miss와 오류를 모두 `None`으로 접고 atomic lease/NX 결과/Lua CAS가 없음 | `app/cache.py:114-134,251-269` |
| 운영 Redis는 `100mb allkeys-lru`라 observation eviction이 정상적으로 가능 | `docker-compose.yml:27-44` |
| crawler subprocess timeout은 crawl 시작부터 runner 종료까지 총 45초이며 rate commit 뒤 alert auth 중에도 kill 가능 | `app/scheduler.py:301-315`, `app/crud.py:641-664` |
| 서버 pong은 JSON | `app/topic_dispatcher.py:496-497` |
| `supported_periods`에 1d 없음 | `app/graph_v2.py:32` |
| 탭 순서·초기 선택 | `ios/FXi/ContentView.swift:21-22,52`, `Models/FreeSnapshotRouting.swift:16` |
| 알림 상한은 클라 family별 30 | `ios/Utils/Constants.swift:294` + 3 VM |
| Citi = displayCases 제외, 편집은 range nil skip | `ios/Utils/Constants.swift:175`, `AlertAddSheet.swift:124-136` |
| 막대 0.5s linear, 펄스 제거 | `ios/RateBarAnimation.swift:9`, iOS `d29df48` |
| Android는 pulse·1초 animation 잔존 | `android/ui/components/RateBarView.kt:83-139` |
| source pref는 원본 보존 / Graph는 쌍 재설정 | `ios/SourcePreferenceManager.swift:47-50` vs `GraphV2ViewModel.swift:281-286` |
| Android JSON이 `coerceInputValues=true` | `android/di/NetworkModule.kt:31-33` |
| Android topic 계층에 dxy 없음 | `android/data/remote/TopicFrameDecoder.kt` |
| Android 등록 실패 시 재시도 없음 | `android/service/PushNotificationManager.kt:71-77` |
| Android visible FCM helper 3곳은 notification block을 쓰고 TTL 없음 | `app/notifications/fcm.py:258-283,429-452,552-575` |
| Android v1.2.2 data handler는 `rate_alert`·`sync_alerts`만 지원 | `android/service/FXiMessagingService.kt:37-57` |
| Android SignedOut에서 preview 진입 가능 | `android/ui/screen/RootScreen.kt:133-144` |
| `user_devices`에 client version·delivery profile 컬럼이 없음 — v2.0은 새 profile routing을 도입하지 않음 | `app/models.py:73-80`, `app/schemas.py:85-88`, `app/crud.py:1748-1753` |
| 알림 fanout 기기 조회가 **platform 무필터**(user_id 단독) — iOS발 source/comparison·KRX가 같은 UID의 Android token으로 나가는 유일한 경로 | `app/crud.py:2270-2271,3270-3271`, `alert_storage_backend.py:88-89,275-276`, `comparison_evaluator.py:263-264` |
| 현 source evaluator의 send/persist 끝단은 observation 시각을 전달하지 않음 | `app/notifications/alert_evaluator.py:756-771` |
| 현 comparison은 Redis miss/stale에서 마지막 DB 값을 fallback하고 stale gate가 없음 | `app/notifications/comparison_evaluator.py:141-193` |
| 현 source registry도 timestamp가 수집 성공이 아니라 값 변경 시각이라고 명시 | `app/source_registry.py:21-26` |
| 현 bank/source once 전이와 **사용자 가시 success history**는 FCM success 뒤에만 기록(source all-fail 운영 row는 기본 GET에서 숨김) | `app/crud.py:2551-2567,3676-3720` |
| 현 iOS history는 required `sentAt`과 “발송된 알림” 의미 | `ios/FXi/Models/AlertHistoryItem.swift:22`, `SourceAlertHistoryItem.swift:23`, `ComparisonAlertSetting.swift:193`; `AlertHistorySheet.swift:48`, `SourceAlertHistorySheet.swift:47` |
| 현 entitlements response에는 client deadline 보정용 `server_now_ms`가 없음 | `app/schemas.py:379-387`, `app/main.py:4617-4650` |
