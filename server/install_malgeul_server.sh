#!/bin/bash
# =============================================================================
# 말글(Malgeul) 서버 설치 스크립트 — macOS 전용
# =============================================================================
#
# 이 스크립트 하나로 설치가 끝납니다:
#   0. 중요 알림 확인 + 사전 점검 (macOS, Homebrew, Tailscale, 절전 설정)
#   1. 전사 엔진(whisper-server) 설치 — Homebrew
#   2. 래퍼(라우팅·자가복구 프록시) 설치 — 이 스크립트 안에 포함돼 있습니다
#   3. 모델 선택 → 다운로드 → 용량·SHA-256 검증
#   4. LaunchAgent 등록 (로그인하면 자동 실행)
#   5. 동작 확인 (health + 실제 전사 시험) 후, 폰 앱에 입력할
#      서버 주소와 QR 코드 출력
#
# 전제: 폰 앱만으로는 전사가 안 됩니다. 전사는 이 컴퓨터(서버)가 합니다.
#
# 모델 파일 정보(파일명·용량·SHA-256)는 whisper.cpp 공식 Hugging Face
# 저장소(ggerganov/whisper.cpp)의 실제 파일 값입니다.
#
# =============================================================================

set -euo pipefail

# ---------------------------------------------------------------------------
# 상수 (확정 근거: 현재 운용 중인 말글 서버 구성)
# ---------------------------------------------------------------------------
WRAPPER_PORT=8000            # 래퍼가 Tailscale 주소에 바인드하는 포트
TURBO_PORT=8001              # whisper-server (Turbo, 상시) — 래퍼 내부용
REGULAR_PORT=8002            # whisper-server (Large-v3, 온디맨드) — 래퍼 내부용

INSTALL_DIR="$HOME/Library/Application Support/MalgeulServer"
MODEL_DIR="$INSTALL_DIR/models"
BIN_DIR="$INSTALL_DIR/bin"
LOG_DIR="$HOME/Library/Logs"
LAUNCH_AGENTS_DIR="$HOME/Library/LaunchAgents"

LABEL_WRAPPER="com.malgeul.whisper-wrapper"
LABEL_TURBO="com.malgeul.whisper-server"
LABEL_REGULAR="com.malgeul.whisper-server-regular"

HF_BASE="https://huggingface.co/ggerganov/whisper.cpp/resolve/main"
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
# 0-2. 사전 점검: Homebrew — 엔진 설치에 필요합니다.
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
        ;;
      *)
        die "Homebrew를 먼저 설치한 뒤 다시 실행해 주세요. 설치 안내: https://brew.sh"
        ;;
    esac
  fi
  # 이 스크립트 세션에서 brew와 그 설치 경로를 바로 쓸 수 있게 한다.
  eval "$("$BREW_BIN" shellenv)"
  say "✓ Homebrew 확인 ($BREW_BIN)"
}

# =============================================================================
# 0-3. 사전 점검: Tailscale — 설치·로그인·조인은 사용자가 직접 해야 하는 단계
#      (우리가 대신 넣어 줄 수 없습니다)
# =============================================================================
check_tailscale() {
  local ts=""
  if command -v tailscale >/dev/null 2>&1; then
    ts="tailscale"
  elif [ -x "/Applications/Tailscale.app/Contents/MacOS/Tailscale" ]; then
    ts="/Applications/Tailscale.app/Contents/MacOS/Tailscale"
  fi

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

  # MagicDNS 이름이 있으면 그쪽을 주소로 권장 (IP는 기기 재설치 시 바뀔 수 있음)
  TAILSCALE_DNS="$("$ts" status --json 2>/dev/null \
    | /usr/bin/python3 -c 'import json,sys; print(json.load(sys.stdin).get("Self",{}).get("DNSName","").rstrip("."))' \
    2>/dev/null || echo "")"

  say "✓ Tailscale 확인 (IP: $TAILSCALE_IP${TAILSCALE_DNS:+, 이름: $TAILSCALE_DNS})"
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
#    whisper-server(8001/8002)에 라우팅, Large-v3 온디맨드 기동,
#    upstream 실패 시 LaunchAgent kickstart 자가복구, m4a→WAV 트랜스코딩,
#    GET /api/v1/health 응답. 래퍼 본문은 이 스크립트 안에 들어 있어
#    따로 내려받을 필요가 없습니다.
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
- A request for the "cohere" model gets a clear error: the Cohere
  inference path is not part of this server build yet, instead of
  silently falling back to the Turbo server.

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
UPSTREAM_TIMEOUT = 180  # seconds

REGULAR_HOST = "127.0.0.1"
REGULAR_PORT = 8002
REGULAR_LABEL = os.environ.get("MALGEUL_REGULAR_LABEL",
                               "com.malgeul.whisper-server-regular")
IDLE_UNLOAD_SECONDS = 600
REGULAR_READY_TIMEOUT = 60  # seconds to wait for a cold Regular start
REAPER_INTERVAL = 30  # seconds between idle checks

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
    """Return (upstream_url, model_value) for a multipart request body.

    A "cohere" request returns upstream None: this server build has no
    Cohere inference path yet, and silently transcribing it with the
    Turbo server would hide that from the user.
    """
    parts = parse_multipart_parts(body, content_type)
    value = multipart_field_value(parts, "model")
    if value == "cohere":
        return None, value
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


def _idle_reaper():
    """Stop the Regular server after IDLE_UNLOAD_SECONDS without Regular use."""
    global _last_regular_use
    while True:
        time.sleep(REAPER_INTERVAL)
        with _regular_use_lock:
            last = _last_regular_use
        if last <= 0:
            continue
        idle = time.monotonic() - last
        if idle < IDLE_UNLOAD_SECONDS:
            continue
        if not _regular_port_open():
            with _regular_use_lock:
                _last_regular_use = 0.0
            continue
        rc, out = _launchctl("kill", "SIGTERM", _launchd_target())
        log("idle unload: regular server stopped after %ds idle (kill rc=%d %s)"
            % (int(idle), rc, out[:200]))
        with _regular_use_lock:
            _last_regular_use = 0.0


TURBO_HOST = "127.0.0.1"
TURBO_PORT = 8001
TURBO_LABEL = os.environ.get("MALGEUL_TURBO_LABEL",
                             "com.malgeul.whisper-server")
_LAUNCH_AGENTS_DIR = os.path.expanduser("~/Library/LaunchAgents")
TURBO_PLIST = os.path.join(_LAUNCH_AGENTS_DIR, TURBO_LABEL + ".plist")
REGULAR_PLIST = os.path.join(_LAUNCH_AGENTS_DIR, REGULAR_LABEL + ".plist")
HEAL_COOLDOWN_SECONDS = 60
HEAL_READY_TIMEOUT = 30  # seconds to wait for a restarted server

_heal_lock = threading.Lock()
# Init to -cooldown so the first heal after a wrapper start is never blocked,
# whatever the monotonic clock happens to read at that moment.
_last_heal = {"turbo": -HEAL_COOLDOWN_SECONDS, "regular": -HEAL_COOLDOWN_SECONDS}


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
    if _wait_serving(host, port, HEAL_READY_TIMEOUT):
        log("heal %s: server is up" % kind)
        return True
    log("heal %s: server did not come up within %ds" % (kind, HEAL_READY_TIMEOUT))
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
        if upstream is None:
            self._error(502, "the Cohere model is not available on this "
                             "server — the server was installed with a "
                             "Whisper model; pick that model in the app")
            return
        body, content_type, prep_error = prepare_upstream_body(body, content_type)
        if prep_error:
            self._error(502, prep_error)
            return
        is_regular = upstream == UPSTREAM_REGULAR
        if is_regular and not ensure_regular_ready():
            self._error(502, "regular server failed to start")
            return
        start = time.time()
        ok, data = _fetch_upstream(upstream, body, content_type)
        if not ok:
            log("upstream call failed (%s); attempting self-heal" % data)
            if is_regular:
                healed = heal_upstream("regular", REGULAR_HOST, REGULAR_PORT,
                                        REGULAR_LABEL, REGULAR_PLIST)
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
                           or _port_open(REGULAR_HOST, REGULAR_PORT))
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
    log("listening on %s:%d, turbo %s, regular %s (on-demand, idle unload %ds)"
        % (BIND_HOST, BIND_PORT, UPSTREAM_TURBO, UPSTREAM_REGULAR, IDLE_UNLOAD_SECONDS))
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
# 3. 모델 선택 + 다운로드 + 검증
#    모델은 설치 파일에 넣지 않습니다. 사용자가 고른 모델 하나를
#    이 컴퓨터가 공식 저장소에서 직접 내려받고, 용량과 SHA-256으로
#    무결성을 검증합니다.
#
#    앱의 전사 모델 선택지는 셋(Turbo / Large-v3 / Cohere)입니다.
#    이 중 Whisper 모델 둘은 whisper-server가 전사합니다. Cohere는
#    서버 쪽 전사 경로가 아직 이 설치 패키지에 들어 있지 않아
#    이번 설치에서는 고를 수 없습니다 (아래 선택 단계에서 안내).
# =============================================================================
# 카탈로그 형식: 키|표시명|파일명|예상 바이트|표시 용량|SHA256
MODEL_CATALOG=(
  "turbo|large-v3-turbo (Q5_0) ★기본·추천 — 빠름, 일상 받아쓰기에 충분|ggml-large-v3-turbo-q5_0.bin|574041195|약 574MB|394221709cd5ad1f40c46e6031ca61bce88931e6e088c188294c6d5a55ffa7e2"
  "large-v3|large-v3 (Q5_0) — 느리지만 가장 정확|ggml-large-v3-q5_0.bin|1081140203|약 1.1GB|d75795ecff3f83b5faa89d1900604ad8c780abd5739fae406de19f23ecd98ad1"
)

verify_model_file() {
  # $1=파일 경로, $2=예상 SHA-256. 맞으면 0.
  local actual
  actual="$(shasum -a 256 "$1" | awk '{print $1}')"
  [ "$actual" = "$2" ]
}

choose_and_download_model() {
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
  printf "  3) Cohere Transcribe 2.0 — 서버 경로는 아직 준비 중이라 이번 설치에서는 고를 수 없습니다\n"
  say ""
  local choice=""
  read -r -p "번호를 입력하세요 (그냥 Enter = 1번 Turbo): " choice
  choice="${choice:-1}"

  if [ "$choice" = "3" ]; then
    die "Cohere Transcribe는 앱의 선택지에는 있지만, 서버 쪽 전사 경로가 아직 이 설치 패키지에 들어 있지 않습니다. 이번에는 1번 Turbo나 2번 Large-v3로 설치해 주세요."
  fi
  local idx=$((choice-1))
  if [ "$idx" -lt 0 ] || [ "$idx" -ge "${#MODEL_CATALOG[@]}" ]; then
    die "잘못된 번호입니다: $choice"
  fi

  IFS='|' read -r SELECTED_KEY _name SELECTED_FILE SELECTED_BYTES _size SELECTED_SHA <<< "${MODEL_CATALOG[$idx]}"
  SELECTED_MODEL_PATH="$MODEL_DIR/$SELECTED_FILE"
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
  if ! curl -fL -C - --progress-bar "$url" -o "$SELECTED_MODEL_PATH.part"; then
    die "모델 내려받기가 중단됐습니다. 네트워크를 확인한 뒤 다시 실행하면 이어서 내려받습니다."
  fi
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
# 4. LaunchAgent 등록
#    - 래퍼(8000): 상시 (RunAtLoad + KeepAlive)
#    - Turbo(8001): 상시 (RunAtLoad + KeepAlive) — Turbo를 고른 경우만
#    - Large-v3(8002): 온디맨드 — RunAtLoad/KeepAlive 없이 등록만 하고,
#      래퍼가 요청이 올 때 깨우고 10분간 안 쓰면 다시 재웁니다.
# =============================================================================
register_launch_agents() {
  say ""
  say "── 자동 실행 등록 (LaunchAgent) ───────────────"
  local uid
  uid="$(id -u)"

  # 이전 설치가 있으면 먼저 내린다 (모델을 바꿔 다시 설치하는 경우 포함).
  launchctl bootout "gui/$uid/$LABEL_WRAPPER" 2>/dev/null || true
  launchctl bootout "gui/$uid/$LABEL_TURBO" 2>/dev/null || true
  launchctl bootout "gui/$uid/$LABEL_REGULAR" 2>/dev/null || true
  rm -f "$LAUNCH_AGENTS_DIR/$LABEL_TURBO.plist" "$LAUNCH_AGENTS_DIR/$LABEL_REGULAR.plist"
  mkdir -p "$LAUNCH_AGENTS_DIR"

  # --- 선택한 모델의 whisper-server ---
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
    launchctl bootstrap "gui/$uid" "$LAUNCH_AGENTS_DIR/$LABEL_TURBO.plist"
  else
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
    launchctl bootstrap "gui/$uid" "$LAUNCH_AGENTS_DIR/$LABEL_REGULAR.plist"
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
    <key>MALGEUL_MODELS</key><string>$SELECTED_KEY</string>
  </dict>
  <key>RunAtLoad</key><true/>
  <key>KeepAlive</key><true/>
  <key>StandardOutPath</key><string>$LOG_DIR/malgeul-wrapper.log</string>
  <key>StandardErrorPath</key><string>$LOG_DIR/malgeul-wrapper.log</string>
</dict>
</plist>
EOF
  launchctl bootstrap "gui/$uid" "$LAUNCH_AGENTS_DIR/$LABEL_WRAPPER.plist"
  say "✓ LaunchAgent 등록 완료 (로그인하면 자동 실행됩니다)"
}

# =============================================================================
# 5. 동작 확인 — health 응답 + 실제 전사 시험까지 통과해야 설치 완료
# =============================================================================
wait_for_health() {
  # 래퍼 health 엔드포인트 (GET /api/v1/health) — 앱의 연결 테스트와 같은 경로
  local url="http://$TAILSCALE_IP:$WRAPPER_PORT/api/v1/health"
  local i body
  for i in $(seq 1 45); do
    body="$(curl -fsS --max-time 3 "$url" 2>/dev/null || echo "")"
    if printf '%s' "$body" | grep -q '"status": "ok"'; then
      return 0
    fi
    sleep 2
  done
  return 1
}

smoke_test_transcribe() {
  # 1초 무음 WAV를 실제로 전사시켜 전 구간(래퍼→whisper-server→응답)이
  # 도는지 확인한다. Large-v3는 이 시험이 온디맨드 기동까지 함께 검증한다.
  local wav="$INSTALL_DIR/smoke_test.wav"
  "$PYTHON_BIN" - "$wav" <<'PYEOF'
import sys, wave
with wave.open(sys.argv[1], "wb") as w:
    w.setnchannels(1)
    w.setsampwidth(2)
    w.setframerate(16000)
    w.writeframes(b"\x00\x00" * 16000)
PYEOF
  local resp
  resp="$(curl -sS --max-time 240 \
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
  else
    cat <<'EOF'
  ※ 앱 설정의 전사 모델은 기본값(Turbo) 그대로 두면 됩니다.

EOF
  fi

  cat <<EOF
  ※ IP 주소($TAILSCALE_IP)로도 같은 서버에 닿습니다:
      http://$TAILSCALE_IP:$WRAPPER_PORT/api/v1/transcribe
     다만 IP는 기기 재설치 등으로 바뀔 수 있어, 위의 이름 주소를 권합니다.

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
  check_homebrew
  check_tailscale
  check_sleep_settings
  install_engine
  install_tools
  install_wrapper
  choose_and_download_model
  register_launch_agents

  say ""
  say "서버가 응답하는지 확인하고 있습니다 (모델 로딩에 시간이 걸릴 수 있습니다)…"
  if ! wait_for_health; then
    die "서버가 응답하지 않습니다. 로그를 확인해 주세요: $LOG_DIR/malgeul-wrapper.log (래퍼), $LOG_DIR/malgeul-whisper-server.log (엔진). 컴퓨터를 재시작하면 등록된 서비스가 다시 뜨니, 재시작 후에도 안 되면 로그와 함께 문의해 주세요."
  fi
  say "✓ 서버 응답 확인 완료"

  say "전사 시험 중입니다 (모델을 처음 불러와 시간이 걸릴 수 있습니다)…"
  if ! smoke_test_transcribe; then
    die "서버는 떴지만 전사 시험에 실패했습니다. 로그를 확인해 주세요: $LOG_DIR/malgeul-wrapper.log (래퍼), $LOG_DIR/malgeul-whisper-server.log (엔진). 로그와 함께 문의해 주시면 확인해 드립니다."
  fi
  say "✓ 전사 시험 통과 — 이제 폰에서 받아쓰기를 쓸 수 있습니다"

  print_final_instructions
}

main "$@"
