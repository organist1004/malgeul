#!/bin/bash
# =============================================================================
# 말글(Malgeul) 서버 설치 스크립트 — macOS 전용
# =============================================================================
#
# 이 스크립트 하나로 설치가 끝납니다:
#   0. 중요 알림 확인 + 사전 점검 (macOS, Tailscale, Homebrew, 절전 설정)
#      — Tailscale이 전제조건이라 큰 설치(Homebrew 등)보다 먼저 확인합니다
#   1. 래퍼(라우팅·자가복구 프록시) 설치 — 이 스크립트 안에 포함돼 있습니다
#   2. 모델 선택 + 디스크 여유 확인 → 전사 엔진/실행 환경 설치
#      (Whisper 모델은 whisper-server(Homebrew), Cohere 모델은 전용
#       Python 실행 환경(venv)에 torch·transformers·soundfile·soxr)
#   3. 모델 다운로드 → 용량·SHA-256 검증
#   4. LaunchAgent 등록 (로그인하면 자동 실행)
#   5. 동작 확인 (health + 실제 전사 시험) 후, 폰 앱에 입력할
#      서버 주소와 QR 코드 출력
#
# 전제: 폰 앱만으로는 전사가 안 됩니다. 전사는 이 컴퓨터(서버)가 합니다.
#
# 모델 파일 정보(파일명·용량·SHA-256)는 공식 Hugging Face 저장소의
# 실제 파일 값입니다 (Whisper: ggerganov/whisper.cpp,
# Cohere: CohereLabs/cohere-transcribe-2.0, 라이선스 Apache-2.0).
#
# =============================================================================

set -euo pipefail

# ---------------------------------------------------------------------------
# 상수 (확정 근거: 현재 운용 중인 말글 서버 구성)
# ---------------------------------------------------------------------------
WRAPPER_PORT=8000            # 래퍼가 Tailscale 주소에 바인드하는 포트
TURBO_PORT=8001              # whisper-server (Turbo, 상시) — 래퍼 내부용
REGULAR_PORT=8002            # whisper-server (Large-v3, 온디맨드) — 래퍼 내부용
COHERE_PORT=8003             # Cohere 전사 서비스 (온디맨드) — 래퍼 내부용

INSTALL_DIR="$HOME/Library/Application Support/MalgeulServer"
MODEL_DIR="$INSTALL_DIR/models"
BIN_DIR="$INSTALL_DIR/bin"
COHERE_VENV_DIR="$INSTALL_DIR/cohere-venv"
LOG_DIR="$HOME/Library/Logs"
LAUNCH_AGENTS_DIR="$HOME/Library/LaunchAgents"

LABEL_WRAPPER="com.malgeul.whisper-wrapper"
LABEL_TURBO="com.malgeul.whisper-server"
LABEL_REGULAR="com.malgeul.whisper-server-regular"
LABEL_COHERE="com.malgeul.cohere-server"

HF_BASE="https://huggingface.co/ggerganov/whisper.cpp/resolve/main"
HF_COHERE_BASE="https://huggingface.co/CohereLabs/cohere-transcribe-2.0/resolve/main"
BREW_INSTALL_URL="https://raw.githubusercontent.com/Homebrew/install/HEAD/install.sh"

say()  { printf '%s\n' "$*"; }
warn() { printf '⚠️  %s\n' "$*" >&2; }
die()  { printf '❌ %s\n' "$*" >&2; exit 1; }

# =============================================================================
# 0. 중요 알림 — 설치를 시작하기 전에 반드시 확인
# =============================================================================
print_important_notices() {
  cat <<'EOF'

====================================================================
  ⚠️  중요 알림 — 설치 전에 꼭 읽어 주세요
====================================================================

  1) 서버는 macOS 전용입니다.
     말글의 서버는 Mac에서만 동작합니다.
     Windows·Linux는 아직 지원하지 않으며(후속 지원 예정),
     Windows PC에서는 이 설치를 진행할 수 없습니다.

  2) 서버 컴퓨터는 "계속 켜 놓는" 장비여야 합니다.
     폰은 혼자서 음성을 글자로 바꾸지 못합니다. 받아쓰기를 하면
     폰이 음성을 이 컴퓨터로 보내고, 이 컴퓨터가 전사해서 돌려줍니다.
     그래서 받아쓰기를 쓰는 동안은 이 컴퓨터가 켜져 있어야 하고,
     절전(잠자기) 상태로 꺼져 있어도 전사가 되지 않습니다.
     자주 쓰는 시간대에는 잠자지 않도록 설정해 두는 것을 권합니다.
     (이 설치 스크립트가 중간 단계에서 절전 설정을 확인하고
      바꿀 수 있게 안내해 드립니다.)

====================================================================

EOF
  read -r -p "위 내용을 확인했고, 이 컴퓨터를 서버로 계속 켜 두는 데 동의하면 Enter를 눌러 계속하세요. (중단: Ctrl+C) " _
}

# =============================================================================
# 0-1. 사전 점검: macOS / 아키텍처
# =============================================================================
check_macos() {
  if [ "$(uname -s)" != "Darwin" ]; then
    die "이 스크립트는 macOS 전용입니다. Windows·Linux는 말글 서버를 지원하지 않습니다."
  fi
  local arch
  arch="$(uname -m)"
  if [ "$arch" != "arm64" ]; then
    warn "Apple Silicon(arm64)이 아닌 환경($arch)입니다. 전사 속도가 느릴 수 있습니다."
  fi
  say "✓ macOS 확인 ($(sw_vers -productVersion 2>/dev/null || echo '버전 미상'), $arch)"
}

# =============================================================================
# 0-3. 사전 점검: Homebrew — 엔진 설치에 필요합니다.
#      없으면 공식 설치 스크립트로 지금 설치할지 한 번만 묻습니다.
# =============================================================================
find_brew() {
  if command -v brew >/dev/null 2>&1; then
    BREW_BIN="$(command -v brew)"
  elif [ -x /opt/homebrew/bin/brew ]; then
    BREW_BIN=/opt/homebrew/bin/brew
  elif [ -x /usr/local/bin/brew ]; then
    BREW_BIN=/usr/local/bin/brew
  else
    return 1
  fi
  return 0
}

check_homebrew() {
  if ! find_brew; then
    say ""
    say "── Homebrew 확인 ──────────────────────────────"
    say "전사 엔진(whisper-server)을 설치하려면 Homebrew가 필요합니다."
    say "Homebrew는 macOS용 패키지 관리자이며, 설치 중에 관리자 비밀번호를"
    say "물어볼 수 있습니다 (Homebrew 설치 프로그램이 직접 묻습니다)."
    local ans=""
    read -r -p "지금 Homebrew를 설치할까요? [y/N] " ans
    case "$ans" in
      y|Y)
        /bin/bash -c "$(curl -fsSL "$BREW_INSTALL_URL")" \
          || die "Homebrew 설치가 끝나지 않았습니다. 위 메시지를 확인한 뒤 이 스크립트를 다시 실행해 주세요."
        find_brew || die "Homebrew 설치를 확인하지 못했습니다. 터미널을 새로 열고 이 스크립트를 다시 실행해 주세요."
        say "※ 위에 Homebrew가 출력한 'Next steps'(PATH 설정 등)는 지금 따라 하지 않아도 됩니다 — 이 스크립트가 Homebrew를 직접 찾아 계속 설치합니다."
        ;;
      *)
        die "Homebrew를 먼저 설치한 뒤 다시 실행해 주세요. 설치 안내: https://brew.sh"
        ;;
    esac
  fi
  # 이 스크립트 세션에서 brew와 그 설치 경로를 바로 쓸 수 있게 한다.
  eval "$("$BREW_BIN" shellenv)"
  # Homebrew 6+는 'brew install' 때마다 영어 확인("Do you want to proceed
  # with the installation? [y/n]")을 묻는다. 이 스크립트 안에서 설치하는
  # 것은 이미 사용자가 동의한 구성요소뿐이라, 공식 환경변수로 그 확인만
  # 끈다 (Homebrew 자체 설치기의 비밀번호·RETURN 확인과는 무관하고,
  # 옛 Homebrew는 모르는 환경변수를 그냥 무시한다).
  export HOMEBREW_NO_ASK=1
  say "✓ Homebrew 확인 ($BREW_BIN)"
}

# =============================================================================
# 0-2. 사전 점검: Tailscale — 설치·로그인·조인은 사용자가 직접 해야 하는 단계
#      (우리가 대신 넣어 줄 수 없습니다)
# =============================================================================
check_tailscale() {
  # 전제조건이므로 Homebrew·명령줄 도구 같은 큰 설치보다 먼저 확인한다.
  # (이 단계에서는 python3가 아직 없을 수 있어 MagicDNS 이름은 나중에
  #  resolve_tailscale_dns에서 읽는다 — IP 확인까지만 여기서 한다.)
  TAILSCALE_BIN=""
  if command -v tailscale >/dev/null 2>&1; then
    TAILSCALE_BIN="tailscale"
  elif [ -x "/Applications/Tailscale.app/Contents/MacOS/Tailscale" ]; then
    TAILSCALE_BIN="/Applications/Tailscale.app/Contents/MacOS/Tailscale"
  fi
  local ts="$TAILSCALE_BIN"

  if [ -z "$ts" ]; then
    cat <<'EOF'
❌ Tailscale이 설치돼 있지 않습니다.

   말글은 폰과 이 컴퓨터가 Tailscale(개인 전용 암호화 네트워크)로
   연결돼 있을 때만 동작합니다. 아래 순서로 먼저 준비해 주세요.

   1. 이 컴퓨터: https://tailscale.com/download 에서 Tailscale을
      설치하고, 본인 계정으로 로그인하세요.
   2. 폰: 앱스토어/Play스토어에서 Tailscale 앱을 설치하고,
      "같은 계정"으로 로그인하세요.
   3. 양쪽 모두 Tailscale이 켜진(연결된) 상태인지 확인한 뒤
      이 스크립트를 다시 실행하세요.

   ※ Tailscale 계정 만들기와 기기 연결은 본인이 직접 해야 하며,
     이 스크립트가 대신할 수 없습니다.
EOF
    exit 1
  fi

  if ! "$ts" status >/dev/null 2>&1; then
    die "Tailscale이 실행 중이 아니거나 로그인돼 있지 않습니다. Tailscale 앱에서 로그인·연결한 뒤 다시 실행해 주세요."
  fi

  TAILSCALE_IP="$("$ts" ip -4 | head -n 1)"
  [ -n "$TAILSCALE_IP" ] || die "Tailscale IP를 얻지 못했습니다. Tailscale 연결 상태를 확인해 주세요."

  TAILSCALE_DNS=""
  say "✓ Tailscale 확인 (IP: $TAILSCALE_IP)"
}

resolve_tailscale_dns() {
  # MagicDNS 이름이 있으면 그쪽을 주소로 권장 (IP는 기기 재설치 시 바뀔 수
  # 있음). JSON 파싱에 실제 python3가 필요해서, 명령줄 도구/Homebrew 설치가
  # 끝난 뒤(install_tools 다음)에 읽는다. 이름이 없거나 못 읽으면 빈 값으로
  # 두고 마지막 안내는 IP 주소만 보여준다.
  TAILSCALE_DNS="$("$TAILSCALE_BIN" status --json 2>/dev/null \
    | "$PYTHON_BIN" -c 'import json,sys; print(json.load(sys.stdin).get("Self",{}).get("DNSName","").rstrip("."))' \
    2>/dev/null || echo "")"
  if [ -n "$TAILSCALE_DNS" ]; then
    say "✓ Tailscale 이름 확인 ($TAILSCALE_DNS)"
  fi
}

# =============================================================================
# 0-4. 사전 점검: 절전(잠자기) 설정 — 서버가 자면 전사가 안 됨
# =============================================================================
check_sleep_settings() {
  say ""
  say "── 절전 설정 확인 ─────────────────────────────"
  # pmset -g custom 의 sleep 항목을 읽는다.
  local sleep_min
  sleep_min="$(pmset -g custom 2>/dev/null | awk '/ sleep /{print $2}' | head -n 1 || echo "")"
  if [ -n "$sleep_min" ] && [ "$sleep_min" != "0" ]; then
    warn "현재 이 컴퓨터는 ${sleep_min}분 동안 사용하지 않으면 잠자기 상태가 됩니다."
    warn "잠자는 동안에는 폰에서 받아쓰기 전사가 되지 않습니다."
    say "  권장: 시스템 설정 > 에너지 절약(또는 배터리)에서 잠자기를 끄거나,"
    say "        받아쓰기를 자주 쓰는 시간대를 피해서 설정해 두세요."
    say "        (이 스크립트는 절전 설정을 임의로 바꾸지 않습니다.)"
    read -r -p "  절전 설정을 확인했으면 Enter를 눌러 계속하세요. " _
  else
    say "✓ 절전으로 자동 잠자기가 꺼져 있어 서버로 쓰기 좋은 상태입니다."
  fi
}

# =============================================================================
# 1. 엔진(whisper-server) + 도구 설치
# =============================================================================
install_engine() {
  say ""
  say "── 전사 엔진 설치 ─────────────────────────────"
  if command -v whisper-server >/dev/null 2>&1; then
    say "✓ whisper-server가 이미 설치돼 있습니다."
  else
    # Homebrew 포뮬러의 현재 이름은 whisper.cpp (구 이름 whisper-cpp도
    # 자동으로 연결됩니다). 둘 중 되는 쪽으로 설치합니다.
    "$BREW_BIN" install whisper.cpp || "$BREW_BIN" install whisper-cpp \
      || die "whisper-server 설치에 실패했습니다. 위 Homebrew 메시지를 확인한 뒤 다시 실행해 주세요."
    command -v whisper-server >/dev/null 2>&1 \
      || die "whisper-server 설치를 확인하지 못했습니다. 터미널을 새로 열고 이 스크립트를 다시 실행해 주세요."
    say "✓ whisper-server 설치 완료"
  fi
  WHISPER_SERVER_BIN="$(command -v whisper-server)"
}

install_tools() {
  # 래퍼 실행용 python3: macOS 기본 /usr/bin/python3 우선, 없으면 PATH에서.
  if [ -x /usr/bin/python3 ]; then
    PYTHON_BIN=/usr/bin/python3
  elif command -v python3 >/dev/null 2>&1; then
    PYTHON_BIN="$(command -v python3)"
  else
    die "python3를 찾지 못했습니다. Xcode 명령줄 도구(xcode-select --install)를 설치한 뒤 다시 실행해 주세요."
  fi
  # QR 출력용 qrencode (없으면 주소만 텍스트로 표시하고 넘어간다)
  if ! command -v qrencode >/dev/null 2>&1; then
    "$BREW_BIN" install qrencode >/dev/null 2>&1 \
      || warn "qrencode 설치에 실패했습니다 — 마지막 단계에서 QR 없이 주소만 표시합니다."
  fi
  command -v curl >/dev/null 2>&1 || die "curl이 필요합니다 (macOS 기본 포함돼 있어야 합니다)."
  command -v shasum >/dev/null 2>&1 || die "shasum이 필요합니다 (macOS 기본 포함돼 있어야 합니다)."
}

# =============================================================================
# 2. 래퍼 설치
#    래퍼의 역할: 폰 앱의 POST /api/v1/transcribe 를 받아 모델 값으로
#    whisper-server(8001/8002)·Cohere 서비스(8003)에 라우팅,
#    Large-v3·Cohere 온디맨드 기동, upstream 실패 시 LaunchAgent
#    kickstart 자가복구, m4a→WAV 트랜스코딩, GET /api/v1/health 응답.
#    래퍼 본문은 이 스크립트 안에 들어 있어 따로 내려받을 필요가
#    없습니다.
# =============================================================================
install_wrapper() {
  say ""
  say "── 래퍼 설치 ─────────────────────────────────"
  mkdir -p "$BIN_DIR" "$MODEL_DIR"

  cat > "$BIN_DIR/transcribe_wrapper.py" <<'MALGEUL_WRAPPER_PY_EOF'
#!/usr/bin/env python3
"""Thin proxy: POST /api/v1/transcribe (multipart WAV) -> whisper-server /inference.
Binds only to the Mac Tailscale address. Python stdlib only.

Model routing (added 2026-11-12): the multipart "model" field selects the
upstream whisper-server instance. Values containing "regular" or "large-v3"
go to the large-v3 (Regular) server on port 8002; anything else, including a
missing or unparseable field, goes to the Turbo server on port 8001 as before.

On-demand Regular (added 2026-11-12): the Regular server is NOT kept resident.
Its LaunchAgent (the "regular" whisper-server label) is registered without
RunAtLoad/KeepAlive. When a Regular request arrives, the wrapper starts it via
launchctl kickstart, waits for port 8002 to answer, then proxies. A reaper
thread stops the Regular server after IDLE_UNLOAD_SECONDS of no Regular use
so its ~1.1 GB model leaves memory. The Turbo path never touches this logic.

Cohere routing: a model value containing "cohere" goes to the Cohere
Transcribe 2.0 service on port 8003 (cohere_server.py, transformers on
MPS, model loaded on demand). Like Regular, the Cohere service is
started via its LaunchAgent (the "cohere" label) when a Cohere request
arrives and is unloaded by the same idle reaper. The reaper never
unloads the on-demand server (Regular or Cohere) of the model family
most recently transcribed with: the selected model stays resident and
only becomes eligible for unload after the selection moves to another
family and its idle window then expires. Cohere has no prompt input,
so the prompt hint only affects the Whisper paths.

Self-heal (added 2026-11-13): a whisper-server process can stay alive with
its Metal backend wedged in an error state after a GPU out-of-memory failure
(seen 2026-11-13: every encode failed, wrapper returned 502, process never
recovered on its own; KeepAlive cannot help because the process never exits).
When an upstream call fails, the wrapper now kickstarts that server's
LaunchAgent (bootstrapping it first if it is not loaded), waits for the port
to serve, and retries the request once. A per-server cooldown prevents
restart loops when a failure has another cause.

Prompt hint: when the client body carries no "prompt" field, the wrapper
can inject a server-side default initial prompt. The public build ships
with an EMPTY default (DEFAULT_PROMPT = ""), so nothing is injected —
word hints are a per-user setting that the phone app sends with each
request. A client-supplied prompt is always respected, never overwritten.

Public build (Malgeul server 1.0): this is the release variant of the
wrapper. Differences from the original single-user build:
- Bind host/port and the LaunchAgent labels come from the environment
  (MALGEUL_BIND_HOST, MALGEUL_PORT, MALGEUL_TURBO_LABEL,
  MALGEUL_REGULAR_LABEL), set by the install script's LaunchAgent —
  nothing user-specific is hardcoded, and the LaunchAgent plist paths
  are derived from the current user's home directory.
- GET /api/v1/health is implemented (see the health endpoint spec):
  a light liveness answer for the app's connection test.
- A request for the "cohere" model is routed to the Cohere
  Transcribe 2.0 service (port 8003) when that model was installed,
  instead of silently falling back to the Turbo server.

Model parsing fix (2026-11-15): the old strict regex
(name="model"\\r\\n\\r\\n<value>) never matched real app requests, because
OkHttp inserts extra header lines (Content-Type, Content-Length) between
a part's Content-Disposition line and the blank line before its value, so
every app request arrived as model='' and silently went to Turbo. The
model field is now read by boundary-based per-part parsing: split the
body on the multipart boundary, read each part's headers up to the blank
line, and take the body of the part whose name is exactly "model". The
value must look like a model name (short token); a missing or malformed
value keeps the previous behaviour (Turbo default).

Compressed audio (2026-11-15): the phone app now uploads AAC in an .m4a
container instead of raw WAV to cut outdoor upload time. whisper-server
only decodes WAV, so when the "file" part is compressed audio (.m4a /
.mp4 / .aac) the wrapper transcodes it to 16 kHz mono WAV with macOS
afconvert and forwards a rebuilt multipart body. WAV uploads pass
through untouched, exactly as before.
"""
import json
import os
import re
import socket
import subprocess
import sys
import threading
import time
import urllib.error
import urllib.request
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

BIND_HOST = os.environ.get("MALGEUL_BIND_HOST", "127.0.0.1")
BIND_PORT = int(os.environ.get("MALGEUL_PORT", "8000"))
WRAPPER_VERSION = "1.0.0"
# Model keys the installer registered on this server (for /api/v1/health).
INSTALLED_MODELS = [m.strip() for m in
                    os.environ.get("MALGEUL_MODELS", "turbo").split(",")
                    if m.strip()]
UPSTREAM_TURBO = "http://127.0.0.1:8001/inference"
UPSTREAM_REGULAR = "http://127.0.0.1:8002/inference"
UPSTREAM_COHERE = "http://127.0.0.1:8003/inference"
UPSTREAM_TIMEOUT = 180  # seconds

REGULAR_HOST = "127.0.0.1"
REGULAR_PORT = 8002
REGULAR_LABEL = os.environ.get("MALGEUL_REGULAR_LABEL",
                               "com.malgeul.whisper-server-regular")
IDLE_UNLOAD_SECONDS = 600
REGULAR_READY_TIMEOUT = 120  # seconds to wait for a cold Regular start (slow Macs)
REAPER_INTERVAL = 30  # seconds between idle checks

COHERE_HOST = "127.0.0.1"
COHERE_PORT = 8003
COHERE_LABEL = os.environ.get("MALGEUL_COHERE_LABEL",
                              "com.malgeul.cohere-server")
COHERE_READY_TIMEOUT = 240  # cold start loads a 4.3 GB model onto MPS

_MODEL_VALUE_RE = re.compile(r'^[a-z0-9][a-z0-9._-]{0,63}$')

_PROMPT_FIELD_RE = re.compile(rb'name="?prompt"?')

# File-part extensions / content types the wrapper treats as compressed
# audio that whisper-server cannot decode directly (see docstring).
_COMPRESSED_SUFFIXES = (".m4a", ".mp4", ".aac")
_COMPRESSED_TYPES = ("audio/mp4", "audio/aac", "audio/x-m4a")

# Public build: no server-side default prompt. Word hints belong to the
# app's per-user settings and arrive as the client's own "prompt" field.
DEFAULT_PROMPT = ""


def inject_prompt(body, content_type):
    """Insert a "prompt" form field into a multipart body when none is present.

    whisper-server /inference accepts an initial "prompt" field; hinting the
    regular names and topics keeps the decoder from mangling proper nouns.
    A client-supplied prompt wins: the body is returned unchanged. Any parse
    problem also returns the body untouched, so the hint can never break a
    request. With the public build's empty DEFAULT_PROMPT this is a no-op.
    """
    if not DEFAULT_PROMPT:
        return body
    if _PROMPT_FIELD_RE.search(body):
        return body
    m = re.search(r'boundary=(?:"([^"]+)"|([^;]+))', content_type)
    if not m:
        return body
    boundary = (m.group(1) or m.group(2)).strip().encode("utf-8", "replace")
    closing = b"--" + boundary + b"--"
    idx = body.rfind(closing)
    if idx < 0:
        return body
    part = (b"--" + boundary + b"\r\n"
            b"Content-Disposition: form-data; name=\"prompt\"\r\n\r\n"
            + DEFAULT_PROMPT.encode("utf-8") + b"\r\n")
    log("prompt injected (%d chars)" % len(DEFAULT_PROMPT))
    return body[:idx] + part + body[idx:]

_regular_start_lock = threading.Lock()
_regular_use_lock = threading.Lock()
_last_regular_use = 0.0  # time.monotonic() of the last successful Regular use


def _extract_boundary(content_type):
    """Return the multipart boundary (bytes) from a Content-Type header."""
    m = re.search(r'boundary=(?:"([^"]+)"|([^;]+))', content_type or "")
    if not m:
        return None
    return (m.group(1) or m.group(2)).strip().encode("utf-8", "replace")


def parse_multipart_parts(body, content_type):
    """Split a multipart/form-data body into its parts, boundary-first.

    Returns a list of dicts {name, filename, content_type, content}, or
    None when the body cannot be parsed (no boundary). Each part's
    headers are read up to the first blank line, however many header
    lines a client (curl, OkHttp, ...) put there; the part body is
    everything after that blank line, minus the single framing CRLF
    that precedes the next boundary. Binary part content is never
    scanned for field names, so audio bytes that happen to contain
    e.g. name="model" cannot be mistaken for a field.
    """
    boundary = _extract_boundary(content_type)
    if boundary is None:
        return None
    delimiter = b"--" + boundary
    parts = []
    for chunk in body.split(delimiter):
        if not chunk or chunk.startswith(b"--"):
            # Preamble (empty) or the closing delimiter's remainder.
            continue
        if chunk.startswith(b"\r\n"):
            chunk = chunk[2:]
        if chunk.endswith(b"\r\n"):
            chunk = chunk[:-2]
        head, sep, content = chunk.partition(b"\r\n\r\n")
        if not sep:
            continue
        headers = {}
        for line in head.split(b"\r\n"):
            key, _, value = line.partition(b":")
            headers[key.strip().lower().decode("utf-8", "replace")] = \
                value.strip().decode("utf-8", "replace")
        disposition = headers.get("content-disposition", "")
        # The closing quote anchors the name: name="model" must not
        # match a longer name such as name="model2".
        name_m = re.search(r'(?:^|;)\s*name="([^"]+)"', disposition)
        file_m = re.search(r'(?:^|;)\s*filename="([^"]*)"', disposition)
        parts.append({
            "name": name_m.group(1) if name_m else None,
            "filename": file_m.group(1) if file_m else None,
            "content_type": headers.get("content-type", ""),
            "content": content,
        })
    return parts


def multipart_field_value(parts, field_name):
    """Text value of a plain form field, or "" when absent/malformed.

    The value is validated as a short model-name-like token; anything
    else (empty, whitespace, path separators, overlong, binary junk) is
    treated as absent so routing falls back to the Turbo default
    instead of sliding into a neighbouring part's content.
    """
    if not parts:
        return ""
    for part in parts:
        if part["name"] == field_name and part["filename"] is None:
            value = part["content"].decode("utf-8", "replace").strip().lower()
            if _MODEL_VALUE_RE.match(value):
                return value
            return ""
    return ""


def pick_upstream(body, content_type=""):
    """Return (upstream_url, model_value) for a multipart request body."""
    parts = parse_multipart_parts(body, content_type)
    value = multipart_field_value(parts, "model")
    if "cohere" in value:
        return UPSTREAM_COHERE, value
    if "regular" in value or "large-v3" in value:
        return UPSTREAM_REGULAR, value
    return UPSTREAM_TURBO, value


def _is_compressed_audio(part):
    filename = (part.get("filename") or "").lower()
    ctype = (part.get("content_type") or "").lower().split(";")[0].strip()
    return filename.endswith(_COMPRESSED_SUFFIXES) or ctype in _COMPRESSED_TYPES


def _transcode_to_wav(data, suffix):
    """Decode compressed audio bytes to 16 kHz mono WAV via afconvert.

    Returns the WAV bytes, or None on any failure (the caller reports
    an error rather than forwarding undecodable audio upstream).
    """
    import tempfile
    src_path = None
    dst_path = None
    try:
        with tempfile.NamedTemporaryFile(
                suffix=suffix, prefix="wrapper_audio_", delete=False) as f:
            f.write(data)
            src_path = f.name
        dst_path = src_path + ".wav"
        proc = subprocess.run(
            ["/usr/bin/afconvert", "-f", "WAVE", "-d", "LEI16@16000",
             "-c", "1", src_path, dst_path],
            capture_output=True, timeout=120)
        if proc.returncode != 0 or not os.path.exists(dst_path):
            log("afconvert failed rc=%d: %s" % (
                proc.returncode,
                proc.stderr.decode("utf-8", "replace")[:200]))
            return None
        with open(dst_path, "rb") as f:
            return f.read()
    except Exception as e:
        log("afconvert exception: %s" % e)
        return None
    finally:
        for path in (src_path, dst_path):
            if path:
                try:
                    os.unlink(path)
                except OSError:
                    pass


def _rebuild_multipart_with_wav(parts, wav_bytes):
    """Rebuild a multipart body with the file part replaced by WAV.

    Plain text fields (model, prompt, ...) are carried over unchanged;
    any additional file parts are dropped (the transcribe API takes
    exactly one audio file).
    """
    boundary = "----WhisperWrapperBoundary4f8c2a91"
    out = bytearray()
    for part in parts:
        if part["name"] is None:
            continue
        out += b"--" + boundary.encode("ascii") + b"\r\n"
        if part["name"] == "file":
            out += (b'Content-Disposition: form-data; name="file"; '
                    b'filename="audio.wav"\r\n'
                    b"Content-Type: audio/wav\r\n\r\n")
            out += wav_bytes + b"\r\n"
        elif part["filename"] is None:
            out += ('Content-Disposition: form-data; name="%s"\r\n\r\n'
                    % part["name"]).encode("utf-8")
            out += part["content"] + b"\r\n"
    out += b"--" + boundary.encode("ascii") + b"--\r\n"
    return bytes(out), "multipart/form-data; boundary=" + boundary


def prepare_upstream_body(body, content_type):
    """Transcode a compressed audio upload to WAV before forwarding.

    Returns (body, content_type, error). WAV (and anything unparseable)
    passes through unchanged with error=None; a compressed file that
    afconvert cannot decode yields an error message instead of a body
    the upstream server would reject opaquely.
    """
    parts = parse_multipart_parts(body, content_type)
    if not parts:
        return body, content_type, None
    file_part = None
    for part in parts:
        if part["name"] == "file":
            file_part = part
            break
    if file_part is None or not _is_compressed_audio(file_part):
        return body, content_type, None
    filename = file_part.get("filename") or ""
    suffix = os.path.splitext(filename)[1].lower() or ".m4a"
    wav_bytes = _transcode_to_wav(file_part["content"], suffix)
    if wav_bytes is None:
        return body, content_type, \
            "server could not decode the compressed audio upload"
    log("compressed audio %s (%d bytes) transcoded to WAV (%d bytes)"
        % (filename, len(file_part["content"]), len(wav_bytes)))
    new_body, new_type = _rebuild_multipart_with_wav(parts, wav_bytes)
    return new_body, new_type, None


def log(msg):
    sys.stderr.write("[wrapper %s] %s\n" % (time.strftime("%Y-%m-%d %H:%M:%S"), msg))
    sys.stderr.flush()


def _launchctl(*args):
    """Run launchctl; return (returncode, stdout+stderr trimmed)."""
    try:
        proc = subprocess.run(
            ["/bin/launchctl"] + list(args),
            capture_output=True, text=True, timeout=30,
        )
        out = (proc.stdout + proc.stderr).strip()
        return proc.returncode, out
    except Exception as e:
        return -1, str(e)


def _launchd_target():
    return "gui/%d/%s" % (os.getuid(), REGULAR_LABEL)


def _regular_port_open():
    try:
        with socket.create_connection((REGULAR_HOST, REGULAR_PORT), timeout=1):
            return True
    except OSError:
        return False


def _note_regular_use():
    global _last_regular_use
    with _regular_use_lock:
        _last_regular_use = time.monotonic()


def ensure_regular_ready():
    """Start the Regular server if needed and wait until port 8002 answers.

    Serialized with a lock so concurrent Regular requests share one cold
    start. Returns True when the server is reachable.
    """
    with _regular_start_lock:
        if _regular_port_open():
            _note_regular_use()
            return True
        log("regular server is down; kickstarting %s" % REGULAR_LABEL)
        rc, out = _launchctl("kickstart", _launchd_target())
        log("kickstart rc=%d %s" % (rc, out[:200]))
        deadline = time.time() + REGULAR_READY_TIMEOUT
        while time.time() < deadline:
            if _regular_port_open():
                # Any HTTP response (even an error page) means it is serving.
                try:
                    urllib.request.urlopen(
                        "http://%s:%d/" % (REGULAR_HOST, REGULAR_PORT), timeout=2)
                except urllib.error.HTTPError:
                    pass
                except Exception:
                    time.sleep(1)
                    continue
                log("regular server is up")
                _note_regular_use()
                return True
            time.sleep(1)
        log("regular server did not come up within %ds" % REGULAR_READY_TIMEOUT)
        return False


_cohere_start_lock = threading.Lock()
_cohere_use_lock = threading.Lock()
_last_cohere_use = 0.0  # time.monotonic() of the last successful Cohere use

# The model family of the most recent successful transcription. Per the
# agreed design the selected model stays resident: the idle reaper never
# unloads the on-demand server of the currently selected family.
_selected_lock = threading.Lock()
_selected_family = None


def _note_selected_family(family):
    global _selected_family
    with _selected_lock:
        _selected_family = family


def _get_selected_family():
    with _selected_lock:
        return _selected_family


def _note_cohere_use():
    global _last_cohere_use
    with _cohere_use_lock:
        _last_cohere_use = time.monotonic()


def _cohere_target():
    return "gui/%d/%s" % (os.getuid(), COHERE_LABEL)


def ensure_cohere_ready():
    """Start the Cohere service if needed and wait until port 8003 answers.

    Mirrors ensure_regular_ready, plus a bootstrap fallback: a fresh
    install may not have the agent loaded yet, and kickstart alone
    fails in that state. Serialized so concurrent Cohere requests
    share one cold start.
    """
    with _cohere_start_lock:
        if _port_open(COHERE_HOST, COHERE_PORT):
            _note_cohere_use()
            return True
        log("cohere server is down; kickstarting %s" % COHERE_LABEL)
        rc, out = _launchctl("kickstart", _cohere_target())
        log("cohere kickstart rc=%d %s" % (rc, out[:200]))
        if rc != 0:
            rc, out = _launchctl("bootstrap", "gui/%d" % os.getuid(), COHERE_PLIST)
            log("cohere bootstrap rc=%d %s" % (rc, out[:200]))
            rc, out = _launchctl("kickstart", _cohere_target())
            log("cohere kickstart(2) rc=%d %s" % (rc, out[:200]))
        if _wait_serving(COHERE_HOST, COHERE_PORT, COHERE_READY_TIMEOUT):
            log("cohere server is up")
            _note_cohere_use()
            return True
        log("cohere server did not come up within %ds" % COHERE_READY_TIMEOUT)
        return False


def _idle_reaper():
    """Stop the Regular and Cohere servers after IDLE_UNLOAD_SECONDS idle.

    Each server is checked independently on every pass: a server that
    was never used, or is still inside its idle window, is left alone.
    Exception: the server of the currently selected model family (see
    _selected_family) is kept resident; it becomes eligible for unload
    only after the selection moves to another family and its idle
    window then expires.
    """
    global _last_regular_use, _last_cohere_use
    while True:
        time.sleep(REAPER_INTERVAL)
        with _regular_use_lock:
            last = _last_regular_use
        if last > 0 and _get_selected_family() != "regular":
            idle = time.monotonic() - last
            if idle >= IDLE_UNLOAD_SECONDS:
                if not _regular_port_open():
                    with _regular_use_lock:
                        _last_regular_use = 0.0
                else:
                    rc, out = _launchctl("kill", "SIGTERM", _launchd_target())
                    log("idle unload: regular server stopped after %ds idle (kill rc=%d %s)"
                        % (int(idle), rc, out[:200]))
                    with _regular_use_lock:
                        _last_regular_use = 0.0
        with _cohere_use_lock:
            clast = _last_cohere_use
        if clast > 0 and _get_selected_family() != "cohere":
            cidle = time.monotonic() - clast
            if cidle >= IDLE_UNLOAD_SECONDS:
                if not _port_open(COHERE_HOST, COHERE_PORT):
                    with _cohere_use_lock:
                        _last_cohere_use = 0.0
                else:
                    rc, out = _launchctl("kill", "SIGTERM", _cohere_target())
                    log("idle unload: cohere server stopped after %ds idle (kill rc=%d %s)"
                        % (int(cidle), rc, out[:200]))
                    with _cohere_use_lock:
                        _last_cohere_use = 0.0


TURBO_HOST = "127.0.0.1"
TURBO_PORT = 8001
TURBO_LABEL = os.environ.get("MALGEUL_TURBO_LABEL",
                             "com.malgeul.whisper-server")
_LAUNCH_AGENTS_DIR = os.path.expanduser("~/Library/LaunchAgents")
TURBO_PLIST = os.path.join(_LAUNCH_AGENTS_DIR, TURBO_LABEL + ".plist")
REGULAR_PLIST = os.path.join(_LAUNCH_AGENTS_DIR, REGULAR_LABEL + ".plist")
COHERE_PLIST = os.path.join(_LAUNCH_AGENTS_DIR, COHERE_LABEL + ".plist")
HEAL_COOLDOWN_SECONDS = 60
# Seconds to wait for a restarted server, per model. A single short wait
# (30s) called a healthy server dead: a Cohere cold load alone takes
# ~35s on a fast Mac (model ready plus startup), more on a slow one.
# Cohere therefore gets its full cold-start allowance.
HEAL_READY_TIMEOUTS = {"turbo": 90, "regular": REGULAR_READY_TIMEOUT,
                       "cohere": COHERE_READY_TIMEOUT}

_heal_lock = threading.Lock()
# Init to -cooldown so the first heal after a wrapper start is never blocked,
# whatever the monotonic clock happens to read at that moment.
_last_heal = {"turbo": -HEAL_COOLDOWN_SECONDS, "regular": -HEAL_COOLDOWN_SECONDS,
              "cohere": -HEAL_COOLDOWN_SECONDS}


def _port_open(host, port):
    try:
        with socket.create_connection((host, port), timeout=1):
            return True
    except OSError:
        return False


def _wait_serving(host, port, timeout):
    """Wait until the server on host:port answers HTTP (any status counts)."""
    deadline = time.time() + timeout
    while time.time() < deadline:
        if _port_open(host, port):
            try:
                urllib.request.urlopen("http://%s:%d/" % (host, port), timeout=2)
            except urllib.error.HTTPError:
                return True
            except Exception:
                pass
            else:
                return True
        time.sleep(1)
    return False


def heal_upstream(kind, host, port, label, plist):
    """Restart one whisper-server and wait until it serves again.

    Used when an upstream call fails: the process may be wedged (Metal
    backend in an error state) or not loaded at all. A cooldown keeps a
    persistent failure from turning into a restart loop.
    """
    with _heal_lock:
        now = time.monotonic()
        if now - _last_heal[kind] < HEAL_COOLDOWN_SECONDS:
            log("heal %s: skipped (cooldown, last=%.1f now=%.1f)"
                % (kind, _last_heal[kind], now))
            return False
        _last_heal[kind] = now
    target = "gui/%d/%s" % (os.getuid(), label)
    rc, out = _launchctl("kickstart", "-k", target)
    if rc != 0:
        log("heal %s: kickstart rc=%d (%s); bootstrapping %s"
            % (kind, rc, out[:160], plist))
        rc, out = _launchctl("bootstrap", "gui/%d" % os.getuid(), plist)
        log("heal %s: bootstrap rc=%d %s" % (kind, rc, out[:160]))
        rc, out = _launchctl("kickstart", "-k", target)
    log("heal %s: kickstart(%s) rc=%d %s" % (kind, label, rc, out[:160]))
    timeout = HEAL_READY_TIMEOUTS.get(kind, 90)
    if _wait_serving(host, port, timeout):
        log("heal %s: server is up" % kind)
        return True
    log("heal %s: server did not come up within %ds" % (kind, timeout))
    return False


def _fetch_upstream(upstream, body, content_type):
    """POST the request body to a whisper-server.

    Returns (True, response_bytes) or (False, error_message).
    """
    req = urllib.request.Request(upstream, data=body, method="POST")
    req.add_header("Content-Type", content_type)
    try:
        with urllib.request.urlopen(req, timeout=UPSTREAM_TIMEOUT) as resp:
            return True, resp.read()
    except urllib.error.HTTPError as e:
        detail = e.read().decode("utf-8", "replace")[:300]
        return False, "upstream HTTP %d: %s" % (e.code, detail)
    except Exception as e:  # connection refused, timeout, etc.
        return False, "upstream unreachable: %s" % e


class Handler(BaseHTTPRequestHandler):
    server_version = "MalgeulWrapper/1.0"

    def log_message(self, fmt, *args):
        log(fmt % args)

    def _send_json(self, code, obj):
        payload = json.dumps(obj, ensure_ascii=False).encode("utf-8")
        self.send_response(code)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(payload)))
        self.end_headers()
        self.wfile.write(payload)

    def _error(self, code, message):
        self._send_json(code, {"status": "error", "message": message})

    def do_POST(self):
        path = self.path.split("?", 1)[0]
        if path != "/api/v1/transcribe":
            self._error(404, "not found: " + path)
            return
        raw_len = self.headers.get("Content-Length")
        if raw_len is None:
            self._error(400, "missing Content-Length")
            return
        try:
            length = int(raw_len)
        except ValueError:
            self._error(400, "invalid Content-Length")
            return
        body = self.rfile.read(length)
        content_type = self.headers.get("Content-Type", "")
        if "multipart/form-data" not in content_type:
            self._error(400, "expected multipart/form-data")
            return
        body = inject_prompt(body, content_type)
        upstream, model_value = pick_upstream(body, content_type)
        log("model=%r -> upstream %s" % (model_value, upstream))
        body, content_type, prep_error = prepare_upstream_body(body, content_type)
        if prep_error:
            self._error(502, prep_error)
            return
        is_regular = upstream == UPSTREAM_REGULAR
        is_cohere = upstream == UPSTREAM_COHERE
        if is_regular and not ensure_regular_ready():
            self._error(502, "regular server failed to start")
            return
        if is_cohere and not ensure_cohere_ready():
            self._error(502, "cohere server failed to start")
            return
        start = time.time()
        ok, data = _fetch_upstream(upstream, body, content_type)
        if not ok:
            log("upstream call failed (%s); attempting self-heal" % data)
            if is_regular:
                healed = heal_upstream("regular", REGULAR_HOST, REGULAR_PORT,
                                        REGULAR_LABEL, REGULAR_PLIST)
            elif is_cohere:
                healed = heal_upstream("cohere", COHERE_HOST, COHERE_PORT,
                                        COHERE_LABEL, COHERE_PLIST)
            else:
                healed = heal_upstream("turbo", TURBO_HOST, TURBO_PORT,
                                        TURBO_LABEL, TURBO_PLIST)
            if healed:
                ok, data = _fetch_upstream(upstream, body, content_type)
        if not ok:
            self._error(502, data)
            return
        elapsed_ms = int(round((time.time() - start) * 1000))
        try:
            parsed = json.loads(data.decode("utf-8"))
            text = str(parsed.get("text", "")).strip()
        except Exception as e:
            self._error(502, "bad upstream response: %s" % e)
            return
        if is_regular:
            _note_regular_use()
        if is_cohere:
            _note_cohere_use()
        _note_selected_family(
            "cohere" if is_cohere else "regular" if is_regular else "turbo")
        self._send_json(200, {
            "status": "success",
            "text": text,
            "processing_time_ms": elapsed_ms,
        })

    def do_GET(self):
        path = self.path.split("?", 1)[0]
        if path == "/api/v1/health":
            # Light liveness answer for the app's connection test: no
            # model loading, no self-heal — just whether an upstream
            # port answers, reported in the body.
            upstream_ok = (_port_open(TURBO_HOST, TURBO_PORT)
                           or _port_open(REGULAR_HOST, REGULAR_PORT)
                           or _port_open(COHERE_HOST, COHERE_PORT))
            self._send_json(200, {
                "status": "ok",
                "service": "malgeul-wrapper",
                "version": WRAPPER_VERSION,
                "upstream": "ok" if upstream_ok else "down",
                "models": INSTALLED_MODELS,
            })
            return
        self._error(404, "not found: " + path)


if __name__ == "__main__":
    threading.Thread(target=_idle_reaper, daemon=True).start()
    server = ThreadingHTTPServer((BIND_HOST, BIND_PORT), Handler)
    log("listening on %s:%d, turbo %s, regular %s, cohere %s (on-demand, idle unload %ds)"
        % (BIND_HOST, BIND_PORT, UPSTREAM_TURBO, UPSTREAM_REGULAR, UPSTREAM_COHERE, IDLE_UNLOAD_SECONDS))
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass
MALGEUL_WRAPPER_PY_EOF

  chmod +x "$BIN_DIR/transcribe_wrapper.py"
  "$PYTHON_BIN" -m py_compile "$BIN_DIR/transcribe_wrapper.py" \
    || die "래퍼 파일 검사에 실패했습니다. 설치 파일이 손상됐을 수 있으니 설치 스크립트를 새로 받아 다시 실행해 주세요."
  say "✓ 래퍼 설치 완료 ($BIN_DIR/transcribe_wrapper.py)"
}

# =============================================================================
# 2-1. Cohere 전사 서비스 설치 (Cohere 모델을 고른 경우만 실행)
#    cohere_server.py는 Cohere Transcribe 2.0을 127.0.0.1:8003에서
#    whisper-server와 같은 모양의 /inference로 제공하는 서비스입니다.
#    래퍼와 마찬가지로 본문이 이 스크립트 안에 들어 있습니다.
#    실행에는 아래 3-1 단계가 만드는 전용 venv(cohere-venv)를 씁니다.
# =============================================================================
install_cohere_server() {
  say ""
  say "── Cohere 전사 서비스 설치 ────────────────────"
  mkdir -p "$BIN_DIR"

  cat > "$BIN_DIR/cohere_server.py" <<'MALGEUL_COHERE_PY_EOF'
#!/usr/bin/env python3
"""Cohere Transcribe 2.0 inference service for the Malgeul wrapper.

Binds 127.0.0.1:8003 and exposes a whisper-server-shaped endpoint:
  POST /inference  (multipart: file=<wav>, optional language field)
    -> {"text": ..., "language": ...}
  GET  /           -> 200 (the wrapper's readiness probe)

The model loads once at startup and stays resident. The wrapper starts
this service on demand through its LaunchAgent and unloads it after an
idle period, the same pattern as the Regular whisper-server: the
selected model stays loaded while it is the selected one and only
becomes eligible for unload after the selection changes.

Transcription uses transcript_mode="clean", the model card's dictation
mode (fillers and repetitions removed). Language: an explicit request
language wins; otherwise the model auto-detects. Auto-detection emits
no language label, so the response language is the request language or
a script-based guess (Hangul -> ko, otherwise en).

The Whisper "prompt" hint field is accepted and ignored: Cohere
Transcribe has no prompt input.

Runs on the dedicated Cohere virtualenv the install script creates
(torch + transformers + soundfile/soxr, which transformers' audio
loading needs to decode and resample the WAV). The model directory comes from the
MALGEUL_COHERE_MODEL_DIR environment variable when set, and otherwise
defaults to the "models/cohere-transcribe-2.0" folder next to this
file's install location.
"""
import json
import os
import re
import sys
import tempfile
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

os.environ.setdefault("HF_HUB_OFFLINE", "1")
os.environ.setdefault("TOKENIZERS_PARALLELISM", "false")

import torch
from transformers import AutoModelForSpeechSeq2Seq, AutoProcessor

MODEL_DIR = os.environ.get(
    "MALGEUL_COHERE_MODEL_DIR",
    os.path.normpath(os.path.join(
        os.path.dirname(os.path.abspath(__file__)),
        "..", "models", "cohere-transcribe-2.0")))
BIND_HOST = "127.0.0.1"
BIND_PORT = 8003
TRANSCRIPT_MODE = "clean"
SUPPORTED_LANGUAGES = (
    "ar", "de", "el", "en", "es", "fr", "it", "ja", "ko",
    "nl", "pl", "pt", "vi", "zh",
)


def log(msg):
    sys.stderr.write("[cohere %s] %s\n" % (time.strftime("%Y-%m-%d %H:%M:%S"), msg))
    sys.stderr.flush()


def _extract_boundary(content_type):
    m = re.search(r'boundary=(?:"([^"]+)"|([^;]+))', content_type or "")
    if not m:
        return None
    return (m.group(1) or m.group(2)).strip().encode("utf-8", "replace")


def parse_multipart_parts(body, content_type):
    """Boundary-based multipart split (same logic as the wrapper's)."""
    boundary = _extract_boundary(content_type)
    if boundary is None:
        return None
    delimiter = b"--" + boundary
    parts = []
    for chunk in body.split(delimiter):
        if not chunk or chunk.startswith(b"--"):
            continue
        if chunk.startswith(b"\r\n"):
            chunk = chunk[2:]
        if chunk.endswith(b"\r\n"):
            chunk = chunk[:-2]
        head, sep, content = chunk.partition(b"\r\n\r\n")
        if not sep:
            continue
        headers = {}
        for line in head.split(b"\r\n"):
            key, _, value = line.partition(b":")
            headers[key.strip().lower().decode("utf-8", "replace")] = \
                value.strip().decode("utf-8", "replace")
        disposition = headers.get("content-disposition", "")
        name_m = re.search(r'(?:^|;)\s*name="([^"]+)"', disposition)
        file_m = re.search(r'(?:^|;)\s*filename="([^"]*)"', disposition)
        parts.append({
            "name": name_m.group(1) if name_m else None,
            "filename": file_m.group(1) if file_m else None,
            "content_type": headers.get("content-type", ""),
            "content": content,
        })
    return parts


def _field(parts, name):
    for part in parts or []:
        if part["name"] == name and part["filename"] is None:
            return part["content"].decode("utf-8", "replace").strip()
    return ""


def _guess_language(text):
    hangul = sum(1 for ch in text if "\uac00" <= ch <= "\ud7a3")
    return "ko" if hangul > 0 else "en"


log("loading processor and model from %s" % MODEL_DIR)
_t0 = time.time()
PROCESSOR = AutoProcessor.from_pretrained(MODEL_DIR)
if torch.backends.mps.is_available():
    DEVICE = torch.device("mps")
elif torch.cuda.is_available():
    DEVICE = torch.device("cuda")
else:
    DEVICE = torch.device("cpu")
MODEL = AutoModelForSpeechSeq2Seq.from_pretrained(MODEL_DIR, dtype=torch.bfloat16)
MODEL = MODEL.to(DEVICE)
MODEL.eval()
log("model ready on %s (dtype %s) in %.1fs" % (DEVICE, MODEL.dtype, time.time() - _t0))

_GENERATE_LOCK = threading.Lock()


def transcribe(wav_bytes, language):
    """Run one transcription; returns (text, response_language)."""
    lang = language if language in SUPPORTED_LANGUAGES else None
    suffix = ".wav"
    fd, path = tempfile.mkstemp(suffix=suffix, prefix="cohere_audio_")
    try:
        with os.fdopen(fd, "wb") as f:
            f.write(wav_bytes)
        inputs = PROCESSOR.apply_transcription_request(
            path, language=lang, transcript_mode=TRANSCRIPT_MODE)
        inputs = inputs.to(DEVICE, dtype=MODEL.dtype)
        chunk_index = inputs.get("audio_chunk_index") if hasattr(inputs, "get") else None
        with _GENERATE_LOCK:
            with torch.inference_mode():
                outputs = MODEL.generate(**inputs)
        texts = PROCESSOR.decode(
            outputs, skip_special_tokens=True, audio_chunk_index=chunk_index)
        text = (texts[0] if texts else "").strip()
    finally:
        try:
            os.unlink(path)
        except OSError:
            pass
    return text, (lang or _guess_language(text))


class Handler(BaseHTTPRequestHandler):
    server_version = "CohereServer/1.0"

    def log_message(self, fmt, *args):
        log(fmt % args)

    def _send_json(self, code, obj):
        payload = json.dumps(obj, ensure_ascii=False).encode("utf-8")
        self.send_response(code)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(payload)))
        self.end_headers()
        self.wfile.write(payload)

    def do_GET(self):
        self._send_json(200, {"status": "ok", "model": "cohere-transcribe-2.0"})

    def do_POST(self):
        path = self.path.split("?", 1)[0]
        if path != "/inference":
            self._send_json(404, {"error": "not found: " + path})
            return
        raw_len = self.headers.get("Content-Length")
        if raw_len is None:
            self._send_json(400, {"error": "missing Content-Length"})
            return
        try:
            length = int(raw_len)
        except ValueError:
            self._send_json(400, {"error": "invalid Content-Length"})
            return
        body = self.rfile.read(length)
        content_type = self.headers.get("Content-Type", "")
        parts = parse_multipart_parts(body, content_type)
        if not parts:
            self._send_json(400, {"error": "could not parse multipart body"})
            return
        file_part = None
        for part in parts:
            if part["name"] == "file":
                file_part = part
                break
        if file_part is None:
            self._send_json(400, {"error": "no file part"})
            return
        language = _field(parts, "language").lower()
        start = time.time()
        try:
            text, resp_lang = transcribe(file_part["content"], language)
        except Exception as e:
            log("transcription failed: %s" % e)
            self._send_json(500, {"error": "transcription failed: %s" % e})
            return
        log("transcribed %d bytes in %.1fs -> %d chars (language %s)"
            % (len(file_part["content"]), time.time() - start, len(text), resp_lang))
        self._send_json(200, {"text": text, "language": resp_lang})


if __name__ == "__main__":
    server = ThreadingHTTPServer((BIND_HOST, BIND_PORT), Handler)
    log("listening on %s:%d" % (BIND_HOST, BIND_PORT))
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass
MALGEUL_COHERE_PY_EOF

  "$PYTHON_BIN" -m py_compile "$BIN_DIR/cohere_server.py" \
    || die "Cohere 전사 서비스 파일 검사에 실패했습니다. 설치 파일이 손상됐을 수 있으니 설치 스크립트를 새로 받아 다시 실행해 주세요."
  say "✓ Cohere 전사 서비스 설치 완료 ($BIN_DIR/cohere_server.py)"
}

# =============================================================================
# 3. 모델 선택 + 다운로드 + 검증
#    모델은 설치 파일에 넣지 않습니다. 사용자가 고른 모델 하나를
#    이 컴퓨터가 공식 저장소에서 직접 내려받고, 용량과 SHA-256으로
#    무결성을 검증합니다.
#
#    앱의 전사 모델 선택지는 셋(Turbo / Large-v3 / Cohere)입니다.
#    Whisper 모델 둘은 whisper-server가 전사하고, Cohere는 전용
#    Python 서비스(cohere_server.py + torch/transformers)가 전사합니다.
# =============================================================================
# 카탈로그 형식: 키|표시명|파일명|예상 바이트|표시 용량|SHA256
MODEL_CATALOG=(
  "turbo|large-v3-turbo (Q5_0) ★기본·추천 — 빠름, 일상 받아쓰기에 충분|ggml-large-v3-turbo-q5_0.bin|574041195|약 574MB|394221709cd5ad1f40c46e6031ca61bce88931e6e088c188294c6d5a55ffa7e2"
  "large-v3|large-v3 (Q5_0) — 느리지만 가장 정확|ggml-large-v3-q5_0.bin|1081140203|약 1.1GB|d75795ecff3f83b5faa89d1900604ad8c780abd5739fae406de19f23ecd98ad1"
)

# Cohere는 파일 여러 개로 된 저장소 스냅샷이라 파일별 카탈로그를 씁니다.
# 카탈로그 형식: 모델 폴더 기준 상대 경로|예상 바이트|SHA256
# (값은 CohereLabs/cohere-transcribe-2.0 공식 저장소의 실제 파일 값)
COHERE_MODEL_SUBDIR="cohere-transcribe-2.0"
COHERE_FILE_CATALOG=(
  "model.safetensors|4294823566|fa297096a0ca09110b7d21c89a8987ed5e8bfbd377809221dd45f0da11319e30"
  "config.json|1938|ef82fbeab78cb16d616784ca68a0b718c1fefde75bb22de1703fb7a9fa006a68"
  "generation_config.json|250|66f1c7bee7c16a0ec29b660a9c178693aa3aebc527b5b49491eae5485f947bf4"
  "processor_config.json|1187|c6b8badb39b4621af0348edf9c2fca088ff178d8b6e664933c5023ced493b773"
  "tokenizer.json|1816684|e1d0e811976d86979b8d4320d26b52c626b45588b1d9bb39846613bdb054fee5"
  "tokenizer_config.json|4238|9acb489676f6933e83f121cb0974d1f055b283dca5b7bf7c99cc647c7942abc3"
  "special_tokens_map.json|4086|d385b32b139031cd70ae6d5010b6ad47803e4e5e672418a8e2a10353eddb09bf"
  "chat_template.jinja|1921|54a355aeca36937a3152140f93316847497717c68bdcbd534ec0db154812746c"
  "fp8_scales.safetensors|37400|26f02a1ba8e685b6323d0baeaa712b15e2ae6630ed3c3ede747b74d77f10aa26"
  "alignment_tokenizer/tokenizer.json|1639617|f8cc0473d6eddf38289a2084c3a12bbf211911ff95819fe5f3ee43c113bb1587"
  "alignment_tokenizer/tokenizer_config.json|269|0c661b8af99274bf302673793b8e85ae90050d330a8be42cf121f61c64c75f68"
)

verify_model_file() {
  # $1=파일 경로, $2=예상 SHA-256. 맞으면 0.
  local actual
  actual="$(shasum -a 256 "$1" | awk '{print $1}')"
  [ "$actual" = "$2" ]
}

# 이어받기 다운로드: $1=URL, $2=목적지(.part 제외), $3=예상 바이트, $4=표시 이름
# .part가 이미 예상 용량과 같으면(직전 실행이 다운로드 완료 직후 중단된 경우)
# curl 이어받기가 416 오류로 끝나 다시 실행해도 계속 막히므로 건너뛴다.
# 예상보다 크면 손상된 것으로 보고 지우고 처음부터 받는다.
download_resume() {
  local url="$1" dest="$2" bytes="$3" label="$4" part_size=0
  if [ -f "$dest.part" ]; then
    part_size="$(stat -f%z "$dest.part")"
    if [ "$part_size" = "$bytes" ]; then
      say "✓ 이미 다 받아 둔 파일이 있습니다: $label"
      return 0
    fi
    if [ "$part_size" -gt "$bytes" ]; then
      warn "이어받기 파일이 예상보다 커서 지우고 처음부터 받습니다: $label"
      rm -f "$dest.part"
    fi
  fi
  if ! curl -fL -C - --progress-bar "$url" -o "$dest.part"; then
    # 서버가 416(범위 초과)을 줬어도 파일이 다 받아져 있으면 계속 진행한다.
    if [ -f "$dest.part" ] && [ "$(stat -f%z "$dest.part")" = "$bytes" ]; then
      return 0
    fi
    die "모델 내려받기가 중단됐습니다 ($label). 네트워크를 확인한 뒤 다시 실행하면 이어서 내려받습니다."
  fi
}

download_cohere_model() {
  # Cohere 모델 폴더(COHERE_FILE_CATALOG의 파일들)를 통째로 내려받고
  # 파일마다 용량·SHA-256을 검증한다. 이미 있고 온전한 파일은 건너뛰고,
  # 중단된 다운로드는 .part 파일에서 이어받는다 (Whisper 흐름과 동일).
  SELECTED_MODEL_PATH="$MODEL_DIR/$COHERE_MODEL_SUBDIR"
  mkdir -p "$SELECTED_MODEL_PATH/alignment_tokenizer"
  local entry rel bytes sha dest actual_bytes
  for entry in "${COHERE_FILE_CATALOG[@]}"; do
    IFS='|' read -r rel bytes sha <<< "$entry"
    dest="$SELECTED_MODEL_PATH/$rel"
    if [ -f "$dest" ] && [ "$(stat -f%z "$dest")" = "$bytes" ] \
       && verify_model_file "$dest" "$sha"; then
      say "✓ 이미 있고 무결성도 확인됐습니다: $rel"
      continue
    fi
    if [ -f "$dest" ]; then
      warn "기존 파일의 무결성이 맞지 않아 지우고 다시 내려받습니다: $rel"
      rm -f "$dest"
    fi
    say "내려받는 중: cohere-transcribe-2.0/$rel"
    download_resume "$HF_COHERE_BASE/$rel" "$dest" "$bytes" "$rel"
    actual_bytes="$(stat -f%z "$dest.part")"
    if [ "$actual_bytes" != "$bytes" ]; then
      rm -f "$dest.part"
      die "내려받은 파일의 용량이 예상과 다릅니다 ($rel: 예상 ${bytes}바이트, 실제 ${actual_bytes}바이트). 파일이 손상된 것으로 보고 지웠습니다. 다시 실행해 주세요."
    fi
    mv "$dest.part" "$dest"
    if ! verify_model_file "$dest" "$sha"; then
      rm -f "$dest"
      die "파일의 SHA-256이 기준값과 다릅니다 ($rel). 파일이 손상된 것으로 보고 지웠습니다. 다시 실행해 주세요."
    fi
    say "✓ 검증 통과: $rel"
  done
  say "✓ Cohere 모델 준비 완료: $SELECTED_MODEL_PATH"
}

# 디스크 여유 공간 확인: $1=필요 KB, $2=표시 용량, $3부터=이미 받아 둔
# 것이 있으면 그만큼 필요량에서 뺄 경로들.
# 모델(최대 약 4.3GB)과 패키지(약 2~3GB)를 받기 전에 먼저 확인해,
# 한참 내려받다가 공간 부족으로 죽는 일을 막는다. 이미 설치된 모델·
# 실행 환경은 다시 받지 않으므로, 재실행·수리가 이 검사에 막히면 안 된다.
check_disk_space() {
  local need_kb="$1" label="$2" avail_kb existing_kb path
  shift 2
  for path in "$@"; do
    if [ -e "$path" ]; then
      existing_kb="$(du -sk "$path" 2>/dev/null | awk '{print $1}')"
      case "$existing_kb" in
        ''|*[!0-9]*) ;;
        *) need_kb=$((need_kb - existing_kb)) ;;
      esac
    fi
  done
  # 전부 받아 둔 재실행이어도 로그·임시 파일 몫의 최소 여유는 남긴다.
  [ "$need_kb" -lt 300000 ] && need_kb=300000
  avail_kb="$(df -k "$HOME" 2>/dev/null | awk 'NR==2 {print $4}')"
  if [ -n "$avail_kb" ] && [ "$avail_kb" -lt "$need_kb" ]; then
    die "디스크 여유 공간이 부족합니다. 이 모델 설치에는 ${label} 정도가 필요한데(이미 받아 둔 것은 제외), 현재 여유 공간은 약 $((avail_kb / 1024))MB입니다. 공간을 확보한 뒤 다시 실행해 주세요."
  fi
}

choose_model() {
  say ""
  say "── 전사 모델 선택 ─────────────────────────────"
  say "받아쓰기 품질을 정하는 모델을 고르세요. 설치되는 모델은 하나입니다."
  say ""
  say "  Note: The app lets you choose a transcription model, but only the"
  say "        model you select and download during server installation"
  say "        will work."
  say "  참고: 앱에서 전사 모델을 고를 수 있지만, 서버 설치 때 선택해"
  say "        내려받은 모델만 작동합니다."
  say ""
  local i=1 entry
  for entry in "${MODEL_CATALOG[@]}"; do
    IFS='|' read -r _key name _file _bytes size _sha <<< "$entry"
    printf "  %d) %s · %s\n" "$i" "$name" "$size"
    i=$((i+1))
  done
  printf "  3) Cohere Transcribe 2.0 — 모델 약 4.3GB + Python 패키지 약 2~3GB (합계 약 7GB)\n"
  say ""
  local choice=""
  read -r -p "번호를 입력하세요 (그냥 Enter = 1번 Turbo): " choice
  choice="${choice:-1}"

  # 숫자가 아닌 입력(예: abc, 08)이 산술식에서 변수·8진수로 해석돼
  # 알아보기 힘든 오류로 죽지 않도록, 허용 번호만 먼저 가린다.
  case "$choice" in
    1|2|3) ;;
    *) die "잘못된 번호입니다: $choice (1, 2, 3 중 하나를 입력해 주세요)" ;;
  esac

  if [ "$choice" = "3" ]; then
    SELECTED_KEY="cohere"
    check_disk_space 9000000 "약 9GB" "$MODEL_DIR/$COHERE_MODEL_SUBDIR" "$COHERE_VENV_DIR"
    return
  fi
  local idx=$((choice-1))

  IFS='|' read -r SELECTED_KEY _name SELECTED_FILE SELECTED_BYTES _size SELECTED_SHA <<< "${MODEL_CATALOG[$idx]}"
  SELECTED_MODEL_PATH="$MODEL_DIR/$SELECTED_FILE"
  if [ "$SELECTED_KEY" = "large-v3" ]; then
    check_disk_space 2500000 "약 2.5GB" "$SELECTED_MODEL_PATH" "$SELECTED_MODEL_PATH.part"
  else
    check_disk_space 1500000 "약 1.5GB" "$SELECTED_MODEL_PATH" "$SELECTED_MODEL_PATH.part"
  fi
}

download_selected_model() {
  if [ "$SELECTED_KEY" = "cohere" ]; then
    download_cohere_model
    return
  fi
  local url="$HF_BASE/$SELECTED_FILE"

  if [ -f "$SELECTED_MODEL_PATH" ] && verify_model_file "$SELECTED_MODEL_PATH" "$SELECTED_SHA"; then
    say "✓ 모델 파일이 이미 있고 무결성도 확인됐습니다: $SELECTED_MODEL_PATH"
    return
  fi
  if [ -f "$SELECTED_MODEL_PATH" ]; then
    warn "기존 모델 파일의 무결성이 맞지 않아 지우고 다시 내려받습니다."
    rm -f "$SELECTED_MODEL_PATH"
  fi

  say "모델을 내려받습니다: $SELECTED_FILE"
  download_resume "$url" "$SELECTED_MODEL_PATH" "$SELECTED_BYTES" "$SELECTED_FILE"
  local actual_bytes
  actual_bytes="$(stat -f%z "$SELECTED_MODEL_PATH.part")"
  if [ "$actual_bytes" != "$SELECTED_BYTES" ]; then
    rm -f "$SELECTED_MODEL_PATH.part"
    die "내려받은 모델의 용량이 예상과 다릅니다 (예상 ${SELECTED_BYTES}바이트, 실제 ${actual_bytes}바이트). 파일이 손상된 것으로 보고 지웠습니다. 다시 실행해 주세요."
  fi
  mv "$SELECTED_MODEL_PATH.part" "$SELECTED_MODEL_PATH"
  if ! verify_model_file "$SELECTED_MODEL_PATH" "$SELECTED_SHA"; then
    rm -f "$SELECTED_MODEL_PATH"
    die "모델 파일의 SHA-256이 기준값과 다릅니다. 파일이 손상된 것으로 보고 지웠습니다. 다시 실행해 주세요."
  fi
  say "✓ 모델 준비 완료 (용량·SHA-256 검증 통과): $SELECTED_MODEL_PATH"
}

# =============================================================================
# 3-1. Cohere 실행 환경(Python) 설치 (Cohere 모델을 고른 경우만 실행)
#    Cohere 전사는 whisper-server가 아니라 Python(torch + transformers)
#    으로 돕니다. Python 3.11 이상이 필요하며, 패키지는 서버 폴더 안의
#    전용 venv(cohere-venv)에만 넣어 시스템 Python과 섞지 않습니다.
#    이미 설치돼 있고 버전이 맞으면 건너뜁니다.
# =============================================================================
COHERE_TORCH_PIN="2.16.0"
COHERE_TRANSFORMERS_PIN="5.27.1"

find_cohere_python() {
  # Python 3.11 이상인 python3를 찾는다. Homebrew python@3.15를 우선.
  local cand
  for cand in \
    "$(dirname "$BREW_BIN")/python3.15" \
    python3.15 python3.14 python3.13 python3.12 python3.11 python3; do
    if command -v "$cand" >/dev/null 2>&1; then
      if "$(command -v "$cand")" -c 'import sys; sys.exit(0 if sys.version_info >= (3, 11) else 1)' 2>/dev/null; then
        COHERE_PYTHON="$(command -v "$cand")"
        return 0
      fi
    fi
  done
  return 1
}

install_cohere_runtime() {
  say ""
  say "── Cohere 실행 환경 설치 (Python) ──────────────"
  if ! find_cohere_python; then
    say "Python 3.11 이상이 없어 Homebrew로 python@3.15를 설치합니다."
    "$BREW_BIN" install python@3.15 \
      || die "Python 설치에 실패했습니다. 위 Homebrew 메시지를 확인한 뒤 다시 실행해 주세요."
    find_cohere_python \
      || die "Python 3.11 이상을 확인하지 못했습니다. 터미널을 새로 열고 이 스크립트를 다시 실행해 주세요."
  fi
  say "✓ Python 확인 ($COHERE_PYTHON)"

  if [ ! -x "$COHERE_VENV_DIR/bin/python" ]; then
    "$COHERE_PYTHON" -m venv "$COHERE_VENV_DIR" \
      || die "Cohere 전용 Python 환경(venv) 만들기에 실패했습니다."
    say "✓ Cohere 전용 Python 환경(venv) 생성: $COHERE_VENV_DIR"
  fi

  # soundfile·soxr도 함께 확인한다: transformers의 오디오 로딩(load_audio)이
  # WAV 디코딩(soundfile)과 리샘플링(soxr)에 이 둘을 요구하는데, 예전
  # 설치본에는 빠져 있어 깨끗한 맥에서는 전사 시험이 반드시 실패했다.
  # 여기서 같이 검사해야 그 상태로 설치된 맥도 다시 실행하면 고쳐진다.
  if "$COHERE_VENV_DIR/bin/python" -c "
import torch, transformers, soundfile, soxr, sys
sys.exit(0 if (torch.__version__.startswith('2.16.') and transformers.__version__ == '5.27.1') else 1)
" 2>/dev/null; then
    say "✓ Cohere 패키지가 이미 설치돼 있습니다 (torch $COHERE_TORCH_PIN, transformers $COHERE_TRANSFORMERS_PIN, soundfile, soxr)"
    return
  fi
  say "Cohere 패키지를 설치합니다 (torch + transformers + soundfile/soxr, 약 2~3GB — 시간이 걸릴 수 있습니다)…"
  # soundfile/soxr 버전 하한은 transformers $COHERE_TRANSFORMERS_PIN의
  # [audio] extras 메타데이터와 같다. [audio]를 통째로 설치하지 않는 이유:
  # 거기 함께 든 torchaudio는 이 서버가 쓰지 않는 단어 타임스탬프 정렬
  # (align_word_timestamps)용이라, 크고 torch 버전에 묶인 패키지를
  # 불필요하게 끌어오지 않는다. 전사 경로(apply_transcription_request →
  # load_audio → decode → generate)에 필요한 오디오 의존성은 둘뿐이다.
  "$COHERE_VENV_DIR/bin/python" -m pip install \
      "torch==$COHERE_TORCH_PIN" "transformers==$COHERE_TRANSFORMERS_PIN" \
      "soundfile>=0.13.0" "soxr>=0.5.0" \
    || die "Cohere 패키지 설치에 실패했습니다. 네트워크를 확인한 뒤 다시 실행하면 이어서 진행됩니다."
  "$COHERE_VENV_DIR/bin/python" -c 'import torch, transformers, soundfile, soxr' \
    || die "Cohere 패키지를 설치했지만 불러오지 못했습니다 (torch/transformers/soundfile/soxr). 위 메시지와 함께 문의해 주세요."
  say "✓ Cohere 실행 환경 준비 완료"
}

# =============================================================================
# 4. LaunchAgent 등록
#    - 래퍼(8000): 상시 (RunAtLoad + KeepAlive)
#    - Turbo(8001): 상시 (RunAtLoad + KeepAlive) — Turbo를 고른 경우만
#    - Large-v3(8002): 온디맨드 — RunAtLoad/KeepAlive 없이 등록만 하고,
#      래퍼가 요청이 올 때 깨우고 10분간 안 쓰면 다시 재웁니다.
#    - Cohere(8003): 온디맨드 — Large-v3와 같은 방식. 단, 마지막으로
#      전사에 쓴 모델의 서비스는 래퍼가 재우지 않고 계속 띄워 둡니다
#      (선택한 모델 상주 — 래퍼의 _selected_family 규칙).
# =============================================================================
wait_for_bootout() {
  # $1=uid, $2=라벨. bootout은 비동기라, 직후에 같은 라벨을 bootstrap하면
  # 간헐적으로 "Bootstrap failed: 5: Input/output error"로 죽는다
  # (재설치·모델 교체 때 실측). 라벨이 실제로 내려갈 때까지 기다린다.
  local uid="$1" label="$2" i
  for i in $(seq 1 15); do
    launchctl print "gui/$uid/$label" >/dev/null 2>&1 || return 0
    sleep 1
  done
  return 0  # 오래 걸려도 bootstrap 재시도 쪽에서 마지막으로 판단한다
}

bootstrap_agent() {
  # $1=uid, $2=plist 경로, $3=라벨. 경합으로 실패하면 잠깐 기다렸다가
  # 몇 번 다시 시도하고, 그래도 안 되면 무엇을 해야 하는지 안내한다.
  local uid="$1" plist="$2" label="$3" attempt err=""
  for attempt in 1 2 3 4 5; do
    if err="$(launchctl bootstrap "gui/$uid" "$plist" 2>&1)"; then
      return 0
    fi
    if [ "$attempt" -lt 5 ]; then
      say "  자동 실행 등록이 잠시 겹쳐서 다시 시도합니다 ($label, ${attempt}/5)…"
      sleep 2
    fi
  done
  die "자동 실행 등록(LaunchAgent)에 실패했습니다: $label${err:+ — $err} 잠시 뒤 이 스크립트를 다시 실행해 보시고, 그래도 같은 오류가 나면 맥을 재시작한 뒤 다시 실행해 주세요. (launchctl이 root로 다시 실행하라고 해도 sudo로 실행하지 마세요 — 이 서비스는 로그인 사용자용입니다.)"
}

register_launch_agents() {
  say ""
  say "── 자동 실행 등록 (LaunchAgent) ───────────────"
  local uid
  uid="$(id -u)"

  # 이전 설치가 있으면 먼저 내린다 (모델을 바꿔 다시 설치하는 경우 포함).
  launchctl bootout "gui/$uid/$LABEL_WRAPPER" 2>/dev/null || true
  launchctl bootout "gui/$uid/$LABEL_TURBO" 2>/dev/null || true
  launchctl bootout "gui/$uid/$LABEL_REGULAR" 2>/dev/null || true
  launchctl bootout "gui/$uid/$LABEL_COHERE" 2>/dev/null || true
  wait_for_bootout "$uid" "$LABEL_WRAPPER"
  wait_for_bootout "$uid" "$LABEL_TURBO"
  wait_for_bootout "$uid" "$LABEL_REGULAR"
  wait_for_bootout "$uid" "$LABEL_COHERE"
  rm -f "$LAUNCH_AGENTS_DIR/$LABEL_TURBO.plist" "$LAUNCH_AGENTS_DIR/$LABEL_REGULAR.plist" \
        "$LAUNCH_AGENTS_DIR/$LABEL_COHERE.plist"
  mkdir -p "$LAUNCH_AGENTS_DIR"

  # --- 선택한 모델의 전사 서비스 ---
  if [ "$SELECTED_KEY" = "turbo" ]; then
    cat > "$LAUNCH_AGENTS_DIR/$LABEL_TURBO.plist" <<EOF
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
  <key>Label</key><string>$LABEL_TURBO</string>
  <key>ProgramArguments</key>
  <array>
    <string>$WHISPER_SERVER_BIN</string>
    <string>-m</string><string>$SELECTED_MODEL_PATH</string>
    <string>--host</string><string>127.0.0.1</string>
    <string>--port</string><string>$TURBO_PORT</string>
  </array>
  <key>RunAtLoad</key><true/>
  <key>KeepAlive</key><true/>
  <key>StandardOutPath</key><string>$LOG_DIR/malgeul-whisper-server.log</string>
  <key>StandardErrorPath</key><string>$LOG_DIR/malgeul-whisper-server.log</string>
</dict>
</plist>
EOF
    bootstrap_agent "$uid" "$LAUNCH_AGENTS_DIR/$LABEL_TURBO.plist" "$LABEL_TURBO"
  elif [ "$SELECTED_KEY" = "large-v3" ]; then
    cat > "$LAUNCH_AGENTS_DIR/$LABEL_REGULAR.plist" <<EOF
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
  <key>Label</key><string>$LABEL_REGULAR</string>
  <key>ProgramArguments</key>
  <array>
    <string>$WHISPER_SERVER_BIN</string>
    <string>-m</string><string>$SELECTED_MODEL_PATH</string>
    <string>--host</string><string>127.0.0.1</string>
    <string>--port</string><string>$REGULAR_PORT</string>
  </array>
  <key>StandardOutPath</key><string>$LOG_DIR/malgeul-whisper-server-regular.log</string>
  <key>StandardErrorPath</key><string>$LOG_DIR/malgeul-whisper-server-regular.log</string>
</dict>
</plist>
EOF
    bootstrap_agent "$uid" "$LAUNCH_AGENTS_DIR/$LABEL_REGULAR.plist" "$LABEL_REGULAR"
  else
    # Cohere: 온디맨드 (래퍼가 Cohere 요청이 올 때 kickstart로 깨웁니다)
    cat > "$LAUNCH_AGENTS_DIR/$LABEL_COHERE.plist" <<EOF
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
  <key>Label</key><string>$LABEL_COHERE</string>
  <key>ProgramArguments</key>
  <array>
    <string>$COHERE_VENV_DIR/bin/python</string>
    <string>$BIN_DIR/cohere_server.py</string>
  </array>
  <key>EnvironmentVariables</key>
  <dict>
    <key>MALGEUL_COHERE_MODEL_DIR</key><string>$SELECTED_MODEL_PATH</string>
  </dict>
  <key>StandardOutPath</key><string>$LOG_DIR/malgeul-cohere-server.log</string>
  <key>StandardErrorPath</key><string>$LOG_DIR/malgeul-cohere-server.log</string>
</dict>
</plist>
EOF
    bootstrap_agent "$uid" "$LAUNCH_AGENTS_DIR/$LABEL_COHERE.plist" "$LABEL_COHERE"
  fi

  # --- 래퍼 (8000, 상시) — 바인드는 이 컴퓨터의 Tailscale 주소에만 ---
  cat > "$LAUNCH_AGENTS_DIR/$LABEL_WRAPPER.plist" <<EOF
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
  <key>Label</key><string>$LABEL_WRAPPER</string>
  <key>ProgramArguments</key>
  <array>
    <string>$PYTHON_BIN</string>
    <string>$BIN_DIR/transcribe_wrapper.py</string>
  </array>
  <key>EnvironmentVariables</key>
  <dict>
    <key>MALGEUL_BIND_HOST</key><string>$TAILSCALE_IP</string>
    <key>MALGEUL_TURBO_LABEL</key><string>$LABEL_TURBO</string>
    <key>MALGEUL_REGULAR_LABEL</key><string>$LABEL_REGULAR</string>
    <key>MALGEUL_COHERE_LABEL</key><string>$LABEL_COHERE</string>
    <key>MALGEUL_MODELS</key><string>$SELECTED_KEY</string>
  </dict>
  <key>RunAtLoad</key><true/>
  <key>KeepAlive</key><true/>
  <key>StandardOutPath</key><string>$LOG_DIR/malgeul-wrapper.log</string>
  <key>StandardErrorPath</key><string>$LOG_DIR/malgeul-wrapper.log</string>
</dict>
</plist>
EOF
  bootstrap_agent "$uid" "$LAUNCH_AGENTS_DIR/$LABEL_WRAPPER.plist" "$LABEL_WRAPPER"
  say "✓ LaunchAgent 등록 완료 (로그인하면 자동 실행됩니다)"
}

# =============================================================================
# 5. 동작 확인 — health 응답 + 실제 전사 시험까지 통과해야 설치 완료
# =============================================================================
wait_for_health() {
  # 래퍼 health 엔드포인트 (GET /api/v1/health) — 앱의 연결 테스트와 같은 경로
  local url="http://$TAILSCALE_IP:$WRAPPER_PORT/api/v1/health"
  local i body
  HEALTH_UPSTREAM="down"
  for i in $(seq 1 45); do
    body="$(curl -fsS --max-time 3 "$url" 2>/dev/null || echo "")"
    if printf '%s' "$body" | grep -q '"status": "ok"'; then
      # 래퍼가 응답해도 전사 서비스(upstream)는 아직 안 떠 있을 수 있다
      # (온디맨드 모델은 전사 시험에서 깨워진다). 실제 상태를 그대로
      # 기록해 두고, 완료 문구도 그에 맞게 쓴다.
      if printf '%s' "$body" | grep -q '"upstream": "ok"'; then
        HEALTH_UPSTREAM="ok"
      fi
      return 0
    fi
    sleep 2
  done
  return 1
}

smoke_test_transcribe() {
  # 1초 무음 WAV를 실제로 전사시켜 전 구간(래퍼→전사 서비스→응답)이
  # 도는지 확인한다. Large-v3·Cohere는 이 시험이 온디맨드 기동(콜드
  # 스타트)까지 함께 검증하고, Cohere는 이 시험으로 모델이 미리
  # 로딩돼 첫 받아쓰기가 빨라진다.
  local wav="$INSTALL_DIR/smoke_test.wav"
  "$PYTHON_BIN" - "$wav" <<'PYEOF'
import sys, wave
with wave.open(sys.argv[1], "wb") as w:
    w.setnchannels(1)
    w.setsampwidth(2)
    w.setframerate(16000)
    w.writeframes(b"\x00\x00" * 16000)
PYEOF
  # 시험 제한 시간은 모델에 맞춘다: Cohere는 콜드 로드만으로 느린 맥에서
  # 수 분이 걸릴 수 있고, 실패 시 래퍼 자가복구 재기동까지 같은 요청
  # 안에서 일어나므로, 짧게 잡으면 정상 서버가 실패로 보인다.
  local smoke_timeout=240
  case "$SELECTED_KEY" in
    cohere)   smoke_timeout=600 ;;
    large-v3) smoke_timeout=360 ;;
  esac
  local resp
  resp="$(curl -sS --max-time "$smoke_timeout" \
      -F "file=@$wav;type=audio/wav" \
      -F "model=$SELECTED_KEY" \
      "http://$TAILSCALE_IP:$WRAPPER_PORT/api/v1/transcribe" 2>/dev/null || echo "")"
  rm -f "$wav"
  printf '%s' "$resp" | grep -q '"status": "success"'
}

print_final_instructions() {
  local host="${TAILSCALE_DNS:-$TAILSCALE_IP}"
  local server_url="http://$host:$WRAPPER_PORT/api/v1/transcribe"

  cat <<EOF

====================================================================
  ✅ 말글 서버 설치가 끝났습니다
====================================================================

  폰의 말글 앱 > 설정 > 서버 주소에 아래 주소를 그대로 입력하세요.

      $server_url

EOF

  if [ "$SELECTED_KEY" = "large-v3" ]; then
    cat <<'EOF'
  ※ 앱 설정 > 전사 모델에서 'Large-v3'를 골라 주세요.
     이 서버에는 Large-v3만 설치돼 있어, 모델이 Turbo로 돼 있으면
     전사가 되지 않습니다.

EOF
  elif [ "$SELECTED_KEY" = "cohere" ]; then
    cat <<'EOF'
  ※ 앱 설정 > 전사 모델에서 'Cohere'를 골라 주세요.
     이 서버에는 Cohere만 설치돼 있어, 모델이 Turbo로 돼 있으면
     전사가 되지 않습니다.

  ※ Cohere는 모델을 메모리에 올려 두는 방식이라, 설치 직후나
     컴퓨터를 재시작한 뒤의 첫 받아쓰기는 모델 로딩에 약 45초가
     걸려 앱에서 실패로 보일 수 있습니다. 그럴 때는 앱의 전사
     기록에서 같은 녹음을 다시 전사하면 됩니다 (녹음은 지워지지
     않고 남아 있습니다). 한 번 성공한 뒤로는 선택돼 있는 동안
     모델이 계속 떠 있어 바로 전사됩니다.

EOF
  else
    cat <<'EOF'
  ※ 앱 설정의 전사 모델은 기본값(Turbo) 그대로 두면 됩니다.

EOF
  fi

  if [ -n "$TAILSCALE_DNS" ]; then
    cat <<EOF
  ※ IP 주소($TAILSCALE_IP)로도 같은 서버에 닿습니다:
      http://$TAILSCALE_IP:$WRAPPER_PORT/api/v1/transcribe
     다만 IP는 기기 재설치 등으로 바뀔 수 있어, 위의 이름 주소를 권합니다.

EOF
  else
    cat <<'EOF'
  ※ 이 컴퓨터에는 MagicDNS 이름이 없어 위의 IP 주소로 안내합니다.
     기기 재설치 등으로 IP가 바뀌면 Tailscale 앱에서 새 주소를 확인해
     앱 설정을 고쳐 주세요.

EOF
  fi

  cat <<'EOF'
  주의: 이 컴퓨터가 꺼져 있거나 잠자기 상태이면 전사가 안 됩니다.
        Tailscale이 이 컴퓨터와 폰 양쪽에서 켜져 있어야 합니다.

====================================================================
EOF

  if command -v qrencode >/dev/null 2>&1; then
    say "  아래 QR 코드는 위 서버 주소(전체 URL)를 담고 있습니다:"
    say ""
    qrencode -t ANSIUTF8 "$server_url" | sed 's/^/  /'
    say ""
  fi
}

main() {
  print_important_notices
  check_macos
  check_tailscale
  check_homebrew
  check_sleep_settings
  install_tools
  resolve_tailscale_dns
  install_wrapper
  choose_model
  # 엔진·실행 환경을 먼저 설치하고 모델은 그다음에 내려받는다.
  # 순서가 반대면, 엔진 설치가 안 되는 컴퓨터(오래된 macOS 등)에서
  # 수 GB 모델을 다 받은 뒤에야 실패를 알게 된다.
  if [ "$SELECTED_KEY" = "cohere" ]; then
    # Cohere는 whisper-server를 쓰지 않고 전용 Python 환경으로 돕니다.
    install_cohere_runtime
    install_cohere_server
    ENGINE_LOG="$LOG_DIR/malgeul-cohere-server.log"
  else
    install_engine
    ENGINE_LOG="$LOG_DIR/malgeul-whisper-server.log"
  fi
  download_selected_model
  register_launch_agents

  say ""
  say "서버가 응답하는지 확인하고 있습니다 (모델 로딩에 시간이 걸릴 수 있습니다)…"
  if ! wait_for_health; then
    die "서버가 응답하지 않습니다. 로그를 확인해 주세요: $LOG_DIR/malgeul-wrapper.log (래퍼), $ENGINE_LOG (전사 서비스). 컴퓨터를 재시작하면 등록된 서비스가 다시 뜨니, 재시작 후에도 안 되면 로그와 함께 문의해 주세요."
  fi
  if [ "$HEALTH_UPSTREAM" = "ok" ]; then
    say "✓ 서버 응답 확인 완료 (래퍼와 전사 서비스 모두 응답)"
  else
    say "✓ 래퍼 응답 확인 완료 (전사 서비스는 아직 안 떠 있습니다 — 아래 전사 시험에서 깨워서 확인합니다)"
  fi

  say "전사 시험 중입니다 (모델을 처음 불러와 시간이 걸릴 수 있습니다)…"
  if ! smoke_test_transcribe; then
    die "서버는 떴지만 전사 시험에 실패했습니다. 로그를 확인해 주세요: $LOG_DIR/malgeul-wrapper.log (래퍼), $ENGINE_LOG (전사 서비스). 로그와 함께 문의해 주시면 확인해 드립니다."
  fi
  say "✓ 전사 시험 통과 — 이제 폰에서 받아쓰기를 쓸 수 있습니다"

  print_final_instructions
}

main "$@"
