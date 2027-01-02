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
