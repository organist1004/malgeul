# 말글 (Malgeul)

[English README](README.md)

어느 앱에서든 말하면 글로 바뀝니다 — 전사는 클라우드가 아니라 **본인 컴퓨터**가 합니다.

말글은 받아쓰기 앱과 본인이 직접 세우는 전사 서버로 이뤄져 있습니다. 앱에서 말하면 녹음이 본인의 [Tailscale](https://tailscale.com) 개인 네트워크를 통해 본인 컴퓨터의 말글 서버로 전송되고, 전사된 텍스트가 돌아와 입력 중이던 자리에 붙여 넣어집니다. 개발자 서버도, 계정도, 분석 도구도 없습니다.

**플랫폼:** Android · iOS · iPadOS · macOS

**이 저장소:** Android 앱입니다. 말글의 나머지 구성은 각자 저장소에 있습니다 — [서버](https://github.com/organist1004/malgeul-server) · [iOS · iPadOS](https://github.com/organist1004/malgeul-ios) · [macOS](https://github.com/organist1004/malgeul-macos).

## 동작 방식

1. 앱에서 받아쓰기를 시작합니다 — Android에서는 입력 중인 앱 위에 마이크 버튼이 떠 있습니다. 버튼을 한 번 탭하면 녹음이 시작되고 손을 떼도 계속됩니다. 다시 탭하면 녹음이 끝나고 전송됩니다. (녹음 중 길게 누르면 전송 없이 취소됩니다.)
2. 녹음은 본인의 Tailscale 개인 네트워크를 통해 본인 컴퓨터에서 도는 전사 서버로 전송됩니다. 서버는 포트 **8000**을 사용합니다.
3. 서버가 음성을 그 자리에서 전사해 텍스트를 돌려줍니다.
4. 텍스트가 입력 중이던 입력창에 붙여 넣어집니다.

음성은 본인 기기 밖으로 나가지 않습니다: 앱 → 본인 Tailscale 네트워크 → 본인 컴퓨터.

## 플랫폼과 상태

| 플랫폼 | 상태 |
| --- | --- |
| Android 앱 | **정식 출시** — [Releases 페이지](https://github.com/organist1004/malgeul/releases/latest)의 v1.0.0 (이 저장소) |
| iOS · iPadOS 앱 | 소스 공개 — [malgeul-ios](https://github.com/organist1004/malgeul-ios)의 v1.1.4; 앱스토어 등록 준비 중 |
| macOS 앱 | **정식 출시** — [malgeul-macos](https://github.com/organist1004/malgeul-macos)의 v1.0.0, 서명·공증 완료 |
| 전사 서버 | 소스와 인스톨러는 [malgeul-server](https://github.com/organist1004/malgeul-server) — 현재 macOS에서 동작; Windows·Linux 버전은 준비 중 |

macOS 앱은 메뉴바에 상주합니다: 어디서든 전역 단축키를 눌러 말하면 전사된 텍스트가 커서 위치에 붙여 넣어집니다(손쉬운 사용 권한이 있을 때. 없으면 클립보드에 복사돼 직접 붙여 넣을 수 있습니다).

## 필요 환경

- 위 앱 중 하나
- 받아쓰기 동안 계속 켜져 있고 말글 서버가 도는 컴퓨터 — 앱 혼자서는 전사하지 못합니다. 서버는 현재 macOS 전용입니다.
- 기기와 서버 컴퓨터 양쪽에 Tailscale 설치 + 같은 계정 로그인
- Android 앱: 안드로이드 8.0(API 26) 이상

## 빠른 시작

1. **양쪽 기기를 Tailscale로 연결합니다.** 기기와 서버 컴퓨터에 Tailscale을 설치하고 양쪽 다 같은 계정으로 로그인합니다.
2. **서버를 설치합니다.** [malgeul-server 저장소](https://github.com/organist1004/malgeul-server)에서 서버 설치 스크립트(`install_malgeul_server.sh`)를 받아 서버 컴퓨터에서 실행합니다. 스크립트가 사전 조건을 확인하고, 전사 모델을 고르게 한 뒤, 모델을 내려받아 검증하고, 로그인 시 자동 실행되도록 등록하고, 마지막으로 자체 테스트를 거쳐 서버 주소를 알려 줍니다.
3. **앱에 서버 주소를 입력합니다.** Mac의 Tailscale IP(`100.x.x.x`) 또는 MagicDNS 이름(`your-mac.tail-xxxx.ts.net`)을 입력하세요. 호스트/IP만 입력해도 되며, `host:port`, `http://host:8000`, 설치 스크립트가 출력하는 `/api/v1/transcribe` 포함 전체 URL도 모두 사용할 수 있습니다. http://나 포트를 생략하면 자동으로 http://와 기본 포트 8000을 적용하고, `/api/v1/transcribe`·`/api/v1/health`·`/api/v1`·`/api` 접미사는 자동으로 정리합니다. 기본 설정에서는 Tailscale 주소(`100.64.0.0/10` 또는 `*.ts.net`)만 허용됩니다.
4. **앱이 요청하는 권한을 허용합니다** (마이크. Android에서는 플로팅 버튼을 띄우고 결과를 붙여 넣는 접근성 서비스).
5. **받아쓰기.** 아무 입력창이나 눌러 녹음을 시작하고, 말한 뒤 전송해 보세요.

단계별 전체 안내는 [organist.kr의 서버 설정 안내](https://organist.kr/malgeul/server-setup-ko.html)나 [이 저장소의 가이드](docs/server-setup.md)를 봐 주세요.

## 다운로드

- **Android:** [Releases 페이지](https://github.com/organist1004/malgeul/releases/latest)에서 최신 APK를 받으세요. 말글은 Play 스토어가 아니라 GitHub에서 직접 배포됩니다. APK를 열면 "이 출처의 앱 설치 허용" 안내가 뜰 수 있고, Play 스토어에서 받은 앱이 아니라는 Play 프로텍트 경고가 표시될 수 있습니다. 공식 Releases 페이지에서 받은 파일인지 확인하고 설치하세요.
- **iOS · iPadOS:** 앱스토어 등록 준비 중. 소스 코드: [malgeul-ios](https://github.com/organist1004/malgeul-ios).
- **macOS:** [malgeul-macos 릴리스](https://github.com/organist1004/malgeul-macos/releases/tag/v1.0.0-macos)의 v1.0.0 — Developer ID 서명과 Apple 공증을 마쳤습니다.
- **서버:** [malgeul-server](https://github.com/organist1004/malgeul-server).

## 주요 기능

- 입력창을 따라다니고 키보드가 내려가면 숨는 플로팅 받아쓰기 버튼 (Android)
- 전사 큐 — 앞 문장 전사가 끝나기 전에 다음 문장을 녹음해도 사라지지 않음
- 앱 안에 남는 전사 히스토리
- 전사 중 파형 상태 표시
- 내 단어 힌트: 자주 쓰는 이름·용어를 등록하면 전사 요청마다 함께 보내져 표기가 맞아집니다
- 설정에서 전사 모델 선택 (기본 Turbo)
- 문제가 생기면 앱에서 로그 보내기 ([문의](#문의) 참고)

> **참고:** 앱에서 전사 모델을 고를 수 있지만, 서버 설치 때 선택해 내려받은 모델만 작동합니다.

## 개인정보

- 음성은 입력한 서버 주소로만, 본인 Tailscale 네트워크 안에서만 전송됩니다.
- 계정 없음, 분석 도구 없음, 외부 전사 서비스 없음.
- 전사 히스토리는 기기에만 남습니다.

## 문제가 생기면

- **빠른 설정 타일을 ON 했는데 플로팅 메뉴가 뜨지 않고 말글 설정창으로 넘어갈 경우** → 접근성 서비스가 꺼진 상태입니다. 설정 → 접근성 → 말글을 확인해 다시 켜 주세요.
- **전사가 실패하거나 시간 초과가 날 경우** → 서버 컴퓨터가 잠자지 않는지, 양쪽 Tailscale이 같은 계정으로 연결돼 있는지, 말글에 입력한 주소가 컴퓨터의 현재 Tailscale 주소와 맞는지 확인하세요.
- **버튼이 화면을 가릴 경우** → 끌어서 옮기면 위치 차이를 기억합니다.
- **이름 표기가 틀리게 나올 경우** → 설정의 단어 힌트에 등록해 주세요. 힌트는 전사 요청마다 함께 보내집니다.

## 스크린샷

<p><img src="docs/screenshots/malgeul_dictation_public.png" width="32%" alt="받아쓰기"> <img src="docs/screenshots/malgeul_history_public.jpg" width="32%" alt="기록"> <img src="docs/screenshots/malgeul_settings_0811_public.jpg" width="32%" alt="설정"></p>

## 후원

말글은 무료입니다. 시간을 아껴 줬다면 PayPal QR 코드로 자발적 후원을 하실 수 있습니다.

<img src="assets/paypal-qr.png" width="180" alt="PayPal 후원 QR">

## 라이선스

MIT · Donationware. 말글은 무료로 쓸 수 있고 후원은 자발적입니다. [LICENSE](LICENSE)를 봐 주세요.

## 문의

로그나 문제를 보내는 방법은 두 가지입니다.

1. **텔레그램 로그봇 (가장 빠름)** — [@sulhee_log_bot](https://t.me/sulhee_log_bot) 대화를 열어 **Start**를 누른 뒤, 앱에서 로그를 공유해 주세요(기록 탭 → 로그 보내기). 텔레그램 로그봇으로 보내면 개발자에게 직접 도착해 빠른 확인이 가능합니다.
2. **GitHub Issues** — [이슈로도 보낼 수 있습니다](https://github.com/organist1004/malgeul/issues). 가능하면 앱의 로그(기록 탭 → 로그 보내기)를 첨부해 주세요 — 설명만보다 훨씬 도움이 됩니다.
