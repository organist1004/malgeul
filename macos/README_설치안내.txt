말글 (Malgeul) macOS v1.0.0 (Build 19) 설치 및 테스트 안내
=========================================================

1. 빌드 방법 (macOS 14.0+ / Xcode Command Line Tools 필요)
   - 압축 해제 후 터미널에서 폴더로 이동하여 실행합니다:
       chmod +x build_app.command
       ./build_app.command
   - Keychain에 Developer ID Application 인증서가 없으면 로컬 테스트용으로 실행하세요:
       ALLOW_ADHOC=1 ./build_app.command
   - 유니버설 바이너리(arm64 + x86_64)가 필요하면 UNIVERSAL=1을 붙여 실행하세요.
   - 기본 출력 경로는 ~/Desktop/Malgeul.app (쓰기 불가 시 ~/Downloads/Malgeul 또는 ./build)입니다.

2. 권한 설정 (최초 실행 시)
   - 마이크 권한: 받아쓰기 시작 시 자동으로 요청됩니다.
   - 손쉬운 사용 권한 (선택): 자동 붙여넣기(Cmd+V)를 쓰려면
     설정 > 손쉬운 사용 설정 열기 에서 Malgeul(말글)을 허용하세요.
     허용하지 않아도 전사 결과는 클립보드에 복사되며 HUD에 "복사됨"으로 표시됩니다.
   - 전역 단축키: Carbon RegisterEventHotKey 사용으로 입력 모니터링 권한 없이 동작합니다.

3. 단축키 및 Push-to-Talk 안내
   - 기본 단축키: Control + Shift + Space (⌃⇧Space) (토글 모드)
   - 설정 창에서 단축키를 바꾸거나 Push-to-Talk 모드로 전환할 수 있습니다.
   - 일부 시스템 예약 조합은 macOS가 key-up 이벤트를 가로챌 수 있으므로
     Push-to-Talk 동작이 불안정하면 토글 모드를 권장합니다.

4. 공통 표준 준수
   - Row 47 / 49 한영 앱 이름: 한국어 "말글", 영어 "Malgeul" (언어 변경 즉시 툴팁·메뉴 반영)
   - Row 126 업데이트 확인: https://organist.kr/updates/malgeul.json (platforms.macos, 24시간 주기)
   - Row 136 진단 로그 표준: 화면에 진단 로그 미노출, 백그라운드 파일 저장 + 로그 보내기(공유 / @sulhee_log_bot / 이메일)

5. 보안
   - 소스 아카이브에는 서명 키, Team ID, API 토큰, 비밀번호가 포함되어 있지 않습니다.
   - API 토큰은 macOS Keychain에만 저장됩니다.

6. v0.9.8 (Build 9) 소스 동기화 메모
   - G143 스테이징 빌드 수정사항 반영: LogExportHelper.swift의 handleClose 셀렉터를 dismissPanel로 변경(4곳).

7. v0.9.9 (Build 10) 손쉬운 사용 권한 등록 핫픽스 메모
   - AutoPasteService.swift에 AXIsProcessTrustedWithOptions(kAXTrustedCheckOptionPrompt: true) 기반
     ensureAccessibilityPermission(prompt:), requestAccessibilityAccess(), promptAccessibilityIfNeededOnce() 추가.
   - 자동 붙여넣기 첫 시도 시(세션당 1회) 시스템 권한 프롬프트 호출 및 비모달 안내 패널(손쉬운 사용 설정 열기) 표시.
   - 메뉴바 우클릭(권한 미허용 시 "손쉬운 사용 권한 요청…") 및 설정 창 버튼/토글 연동.
   - v0.9.8 dismissPanel, Hardened Runtime 마이크 .entitlements, NonModalNoticePanel, /tmp 스테이징 모두 유지.
   - macOS 27+ 분기(Board Rows 55/56/58): macOS 27 이상에서는 손쉬운 사용 앱 목록 및 + 버튼이 없으므로
     시스템 및 앱 보호 기능 오버라이드(전체 Mac 및 모든 앱 제어) 경로로 안내하며,
     백그라운드 진단 로그에 os_major, trusted, prompt_requested를 기록합니다.

8. v0.10.0 (Build 11) 변경 사항 (Board Rows 150 / 151)
   - Row 150 (선제적 AX 온보딩): 자동 붙여넣기 ON + 권한 미허용 시 앱 실행 직후 비모달 온보딩 패널 표시.
     macOS 27+ 단계별 안내(1. 시스템 설정 열기 -> 2. 시스템 및 앱 보호 기능 오버라이드 -> 3. +로 말글.app 추가 -> 4. 복귀) 및
     macOS < 27 손쉬운 사용 안내 분기 유지. NSApplication.didBecomeActiveNotification 감지로 권한 전환(false->true) 시
     자동으로 상태 갱신 및 '자동 붙여넣기 준비 완료' 비모달 알림 표시([ax] became_active trusted=... transitioned=...).
   - Row 151 (무음/무발화 환각 차단): AudioSilenceDetector.swift 추가. 업로드 전 duration/RMS dBFS/peak/active_ratio 검사로
     무음·초단시간 탭 녹음은 서버 업로드·붙여넣기·재전송 없이 폐기하고 HUD에 '음성이 감지되지 않음' 표시
     ([record] silence_skipped ...). 서버 응답의 no_speech_prob >= 0.85 및 빈 텍스트도 방어적으로 차단.

9. v0.10.1 (Build 12) 변경 사항 (재원씨 피드백 반영)
   - HUD 캡슐 원탭 재녹음 (Android 말글 동일 흐름):
     * FloatingHUDPanel.swift에 cancelAutoHide() 추가.
     * AppDelegate.swift(hud.onCapsuleClick)에서 captureState == .idle(입력됨/복사됨/무음/오류) 클릭 시
       hud.hideNow() 대신 cancelAutoHide() + click_start 로그 + toggleRecording() 호출로 즉시 재녹음 시작.
     * .processing 상태는 중복 요청 방지를 위해 기존대로 무시.
   - 메뉴바 아이콘 리디자인 (Core Graphics 18x18pt 벡터):
     * 평상시(idle): 말글 앱 아이콘 모티프(좌측 세로 파형 바 5개 + 우측 가로 텍스트 줄 3개) 단색 템플릿(isTemplate=true).
     * 녹음 중(recording): 말글 Android 플로팅 버튼 스타일(인디고 #3F51B5 원 + 흰색 외곽선 + 틸/시안 #26C6BA 마이크,
       R/M 텍스트 없음, isTemplate=false).
     * 처리 중/전사 중(processing): 남색 원형(#3F51B5) + 흰색 테두리 + 움직이는 흰색 5개 파형 바(비템플릿, isTemplate=false, 0.10초 간격 Timer 애니메이션 / 상태 벗어나면 즉시 invalidate).
   - v0.10.0의 모든 불변 조건(dismissPanel 4곳/handleClose 0곳, AudioSilenceDetector, no_speech_prob 가드,
     didBecomeActiveNotification AX 재검사, macOS 27+ 4단계 안내, audio-input entitlement, /tmp 스테이징) 유지.

10. v0.10.2 (Build 13) 변경 사항 (HUD 캡슐 숨김 제스처 3종 추가)
   - 전역 Esc 가로채기 없이 다른 앱과 충돌 없는 숨김 경로 3종 추가:
     1) 캡슐 호버 시 우측 × 닫기 버튼 노출(기본 숨김, NSTrackingArea 호버 시 페이드 인, .processing 제외): 클릭 시 자동 숨김 취소 및 hud.hideNow() 호출(click_hide 로그), 나머지 영역 클릭은 기존 원탭 재녹음/중지 유지.
     2) 캡슐 우클릭 컨텍스트 메뉴 "캡슐 숨기기" / "Hide Capsule" (context_hide 로그).
     3) 메뉴바 드롭다운에 캡슐 표시 중(hud.isVisible)일 때만 동적으로 "캡슐 숨기기" / "Hide Capsule" 항목 노출(menu_hide 로그).
   - v0.10.1의 3상태 메뉴바 아이콘(움직이는 전사 중 파형 포함)과 원탭 재녹음, 기존 보안·권한 규칙 모두 유지.

11. v0.10.3 (Build 14) 변경 사항 (로그 포맷·무음 게이트 통과 로그·로그 복사)
   - macOS 로그 내보내기 파일명·헤더 수정:
     * malgeul_ios_log_ -> malgeul_macos_log_
     * Malgeul iOS Diagnostic Log -> Malgeul macOS Diagnostic Log
     * Device: Apple Device -> macOS <major>.<minor>.<patch> (ProcessInfo.processInfo.operatingSystemVersion)
   - 무음 게이트 통과 시 백그라운드 진단 로그 추가(Row 136, 화면 미노출):
     * [record] silence_passed duration=… rms=… peak=… active_ratio=… (기존 silence_skipped 유지)
   - '로그 보내기' 메뉴에 "④ 로그 내용 복사" / "4. Copy Log Text" 항목 추가(메뉴바 및 설정 창 공통):
     * 전체 진단 로그 평문 텍스트를 NSPasteboard.general에 복사하고 비모달 안내(NonModalNoticePanel) 표시.

12. v0.10.4 (Build 15) 변경 사항 (메뉴바 아이콘 마우스오버 툴팁 현지화, Board Row 49)
   - Localizable.strings(KO/EN)에 "menubar.tooltip" 키 추가:
     * 한국어: "말글" / 영어: "Malgeul" (1:1 키 일치 유지)
   - AppDelegate.swift에서 statusItem.button?.toolTip 및 setAccessibilityLabel을 setupStatusItem(), updateStatusIcon(), handleLanguageChanged()에서 모두 현지화 문자열로 갱신.
   - v0.10.3의 모든 기능(로그 파일명·헤더 수정, silence_passed 로그, ④ 로그 내용 복사, HUD 숨김 3종, 3상태 메뉴바 아이콘 및 전사 중 0.10s 파형 애니메이션, 원탭 재녹음) 및 보안 불변식 유지.

13. v0.10.5 (Build 16) 변경 사항 (Board Row 156, Row 154 후속 반영)
   - Row 156 (Row 130 규칙): 메뉴바 드롭다운 최상단에 비활성 앱 이름·버전 헤더 추가("말글 0.10.5" / "Malgeul 0.10.5", isEnabled=false) + 구분선. 기존 마우스오버 툴팁("말글" / "Malgeul") 유지.
   - Row 154 후속: 평상시(idle) 메뉴바 아이콘을 단색 템플릿에서 말글 앱 아이콘 컬러(Brand Lavender/남색~청록 그라디언트 5막대 파형 + 3 가로 텍스트 줄, isTemplate=false, 18x18pt 벡터)로 교체. 녹음 중(남색 원 + 흰 테두리 + 청록 마이크) 및 전사 중(남색 원 + 흰 테두리 + 0.10s 애니메이션 흰색 파형)과 명확히 구분.
   - v0.10.4의 모든 기능 및 보안 불변식 유지.

12. v0.10.6 (Build 17) 변경 사항 (Board Rows 166 / 167)
   - Row 167 (CustomWords /api/v1/words 동기화 재이식, 정본 0.10.5 기반):
     * 신규 파일 4종 추가: CustomWords.swift, CustomWordsClient.swift, CustomWordsStore.swift, CustomWordsWindowController.swift
     * ServerUrlPolicy 검증 및 /api/v1/words 접미사 정규화 유지, TranscriptionAPIConfig.wordsURL(baseURL:) 추가
     * 서버가 모든 교정·힌트 처리의 단일 정본(Single Source of Truth)이며 클라이언트는 조회·등록·삭제·동기화 표시만 담당
     * 메뉴바 우클릭 '단어 리스트…' 및 설정 창 '단어 리스트 관리…'에서 접근 가능
   - Row 166 (실기 결함 4건 전수 수정):
     1) 메뉴바 아이콘 첫 우클릭 무반응 수정: sendAction(on: [.leftMouseUp, .rightMouseDown]) 전환 및 native statusItem.menu + performClick(nil) + NSMenuDelegate 정리
     2) 전사 중 우클릭 시 자동 붙여넣기·발송 실패 수정: 메뉴 추적 중(isStatusMenuOpen) 완료 시 클립보드 선복사 후 pendingDelivery 보관, menuDidClose 후 0.12s 포커스 복귀 대기 뒤 Cmd+V·Enter 발송 (히스토리 복사/종료 시 취소)
     3) 긴 녹음 중 HUD 자동 숨김 수정: collectionBehavior를 .stationary로 교체(.transient 제거), showGeneration 세대 가드 및 .recording/.processing 자동 숨김 차단, 0.08s 타이머용 경량 updateRecording(elapsed:level:settings:) 추가
     4) 대기 중 HUD 캡슐 클릭 재녹음 시 HUD 소실 수정: 마이크 권한 .authorized 시 동기식 즉시 녹음 시작(beginRecordingSession)으로 비동기 틈새·pendingStopAfterPermission 오작동 제거, onCapsuleClick 상태 분기 정리

13. v0.10.6 (Build 18 / fix1) 수정 사항 (초기 실행 메뉴바 아이콘 빈 공간 결함)
   - 원인: setupStatusItem()에서 statusItem 프로퍼티 할당 전에 updateStatusIcon(state: .idle)이 호출되어,
     statusItem?.button?.image 대입이 무시되고 초기 실행 시 대기 아이콘이 비어 보이던 문제.
   - 수정: statusItem 할당 직후 명시적으로 대기 아이콘을 적용하고(imagePosition, imageScaling, needsDisplay),
     권한 거부 심볼 폴백에도 대기 아이콘을 사용해 시작 시 image가 nil이 되지 않도록 보장.
     실행 직후 메인 런루프에서 대기 아이콘을 1회 재적용.
   - 부수 정리: LogExportHelper.swift, UpdateChecker.swift의 잔존 버전 폴백 문자열 "0.10.5"를 "0.10.6"으로 통일하고 빌드 번호를 18로 상향.

14. v1.0.0 (Build 19) 최종 승격 (2026-12-31 재원씨 선언)
   - v0.10.6 fix1 (Build 18) 소스 그대로, 버전 표기만 1.0.0 (Build 19)으로 상향한 최종 릴리스.
     코드 동작 변경 없음. 재검수 통과 + 재원씨 실기 확인(HUD 유지·녹음 상태 표시) 완료 후 마감.
   - 155행 신규 앱 아이콘(v2 파형 모티프, Malgeul_macOS_AppIcon_v2_assets.zip — 설희 PREVIEW 적용 승인본) 에셋 교체 포함.
     Resources/AppIcon.iconset PNG 10종 전량을 v2로 교체했고 해시 대조로 확인함 (코드 변경 아님).
