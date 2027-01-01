# Malgeul (말글) iOS / iPadOS v1.1.4 (Build 10)

- **Series:** 설희 시리즈 (Sulhee Series) · `sulhee` · `sulhwa`
- **License:** Donationware · MIT / 도네이션웨어 · MIT
- **Bundle IDs:** `com.sulhee.malgeul` (App), `com.sulhee.malgeul.keyboard` (Keyboard Extension), `com.sulhee.malgeul.controls` (ControlWidget Extension, iOS/iPadOS 18+)
- **App Group:** `group.com.sulhee.malgeul`
- **Version:** `1.1.4` (Build `10`)
- **Deployment Target:** iOS / iPadOS 16.0+ (`Malgeul`, `MalgeulKeyboard`), iOS / iPadOS 18.0+ (`MalgeulControls`)

## 1. v1.1.4 변경 사항 (Board Row 147 Phase 1)

- **App Shortcuts (`Malgeul/Intents/MalgeulAppIntents.swift`, iOS 16+):**
  - `MalgeulShortcuts` (`AppShortcutsProvider`): 별도 단축어 생성 없이 iPhone 동작 버튼, Siri, 단축어 앱에 즉시 노출되도록 한/영 발화 구문 보강.
  - `StartMalgeulDictationIntent`: `openAppWhenRun = true`, `isDiscoverable = true`.
  - `CopyLatestTranscriptIntent`: 최근 전사 결과를 `PasteboardHelper`를 통해 `localOnly: true` + 2분 만료로 복사.
- **Control Center 버튼 확장 (`MalgeulControls`, iOS/iPadOS 18+):**
  - `MalgeulDictationControl` (`ControlWidget`) 및 `LaunchMalgeulControlIntent` 추가.
  - 타깃 배포 버전 `18.0` 및 `@available(iOS 18.0, *)` + `#if canImport(...)` 가드로 기존 iOS 16~17 타깃(`Malgeul`, `MalgeulKeyboard`) 빌드 호환성 유지.
- **전사 완료 시 자동 임시 복사 (`Malgeul/Services/PasteboardHelper.swift`):**
  - 전사 완료 시 `UIPasteboard.general.setItems(...)`를 `localOnly: true`, `expirationDate: +120s` 옵션으로 자동 호출해 추가 탭 없이 즉시 붙여넣기 가능.
  - 설정 화면에서 자동 복사 On/Off 토글 가능(기본값: 켜짐).
- **키보드 확장 (`MalgeulKeyboard`):**
  - Board Row 147 기준에 따라 기능 변경 없이 유지(실기기 Guideline 4.4.1 검증 이후 후속 검토 예정).
- **기존 표준 유지:**
  - Row 49: KO `"말글"` / EN `"Malgeul"` 및 `Localizable.strings` 1:1 키 정합성 유지.
  - Row 136: `DiagnosticsLogStore` 백그라운드 전용 보관, 보내기 버튼으로만 외부 전송.
  - Row 148: `ServerUrlPolicy` 원본 유지.
  - 하드코딩 시크릿 및 `TEAM_ID` 없음 (`DEVELOPMENT_TEAM = ""`).

## 2. Mac mini Xcode 빌드 및 서명 안내

1. `Malgeul_iOS_v1.1.4_src.zip` 압축을 풀고 `Malgeul_iOS_v1.1.4/Malgeul.xcodeproj`를 Xcode로 엽니다.
2. **`Malgeul`, `MalgeulKeyboard`, `MalgeulControls` 세 타깃 모두** **Signing & Capabilities**에서 본인 Apple Developer **Team**을 선택합니다.
3. 세 타깃 모두 **App Groups**에 `group.com.sulhee.malgeul`이 활성화되어 있는지 확인합니다.
   - `MalgeulControls` (`com.sulhee.malgeul.controls`)는 신규 WidgetKit 확장 타깃이므로 Apple Developer Portal / Xcode 자동 서명에서 프로비저닝 프로파일이 새로 생성됩니다.
   - Xcode 15 이하 환경 또는 iOS 16~17 기기 전용 빌드 시에는 `Malgeul` 타깃의 `Embed Foundation Extensions`에서 `MalgeulControls.appex`를 제외하면 기존 2타깃으로 그대로 빌드할 수 있습니다.
4. 연결된 iPhone/iPad를 선택해 `Cmd + R`로 빌드·실행합니다.
5. **제어 센터(iOS 18+)**: 제어 센터 편집 -> 제어 항목 추가 -> `말글 받아쓰기` 추가.
6. **동작 버튼 / 뒷면 탭(iOS 16+)**: 단축어에서 `Start Malgeul Dictation` 지정.
