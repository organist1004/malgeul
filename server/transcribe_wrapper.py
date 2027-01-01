#!/usr/bin/env python3
"""Thin proxy: POST /api/v1/transcribe (multipart WAV) -> whisper-server /inference.
Binds only to the Mac Tailscale address. Python stdlib only.

Model routing (added 2026-11-12): the multipart "model" field selects the
upstream whisper-server instance. Values containing "regular" or "large-v3"
go to the large-v3 (Regular) server on port 8002; anything else, including a
missing or unparseable field, goes to the Turbo server on port 8001 as before.

On-demand Regular (added 2026-11-12): the Regular server is NOT kept resident.
Its LaunchAgent (com.sulhee.whisper-server-regular) is registered without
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

Prompt hint (added 2026-11-13): when the client body carries no "prompt"
field, the wrapper can inject a server-side default initial prompt. The
public build ships with an EMPTY default (DEFAULT_PROMPT = ""), so
nothing is injected — word hints are a per-user setting that the client
app sends with each request. A client-supplied prompt is always
respected, never overwritten.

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

Cohere routing (added 2026-12-20): a model value containing "cohere"
goes to the Cohere Transcribe 2.0 service on port 8003 (cohere_server.py,
transformers on MPS, model loaded on demand). Like Regular, the Cohere
service is started via its LaunchAgent (com.sulhee.cohere-server) when a
Cohere request arrives and is unloaded by the same idle reaper, so the
selected model stays resident and is only swapped when the selection
changes. Cohere has no prompt input, so the injected prompt hint only
affects the Whisper paths; the language guard and the text corrections
apply to every path.

Shared custom words (added 2026-12-30, Board Row 157): server-side
persistent word list stored at $HOME/whisper_probe/custom_words.json
(override via MALGEUL_CUSTOM_WORDS_PATH). Exposes GET/POST/DELETE
/api/v1/words for cross-platform sync of exact phrase corrections and
Whisper prompt hint words.
"""
import json
import os
import re
import socket
import subprocess
import sys
import tempfile
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

BIND_HOST = os.environ.get("MALGEUL_BIND_HOST", "127.0.0.1")
BIND_PORT = int(os.environ.get("MALGEUL_PORT", "8000"))
UPSTREAM_TURBO = "http://127.0.0.1:8001/inference"
UPSTREAM_REGULAR = "http://127.0.0.1:8002/inference"
UPSTREAM_COHERE = "http://127.0.0.1:8003/inference"
UPSTREAM_TIMEOUT = 180  # seconds

REGULAR_HOST = "127.0.0.1"
REGULAR_PORT = 8002
REGULAR_LABEL = "com.sulhee.whisper-server-regular"
IDLE_UNLOAD_SECONDS = 600
REGULAR_READY_TIMEOUT = 60  # seconds to wait for a cold Regular start
REAPER_INTERVAL = 30  # seconds between idle checks

COHERE_HOST = "127.0.0.1"
COHERE_PORT = 8003
COHERE_LABEL = "com.sulhee.cohere-server"
COHERE_PLIST = os.path.join(os.path.expanduser("~"), "Library", "LaunchAgents", "com.sulhee.cohere-server.plist")
COHERE_READY_TIMEOUT = 240  # cold start loads a 4.3 GB model onto MPS

_MODEL_VALUE_RE = re.compile(r'^[a-z0-9][a-z0-9._-]{0,63}$')

_PROMPT_FIELD_RE = re.compile(rb'name="?prompt"?')

# File-part extensions / content types the wrapper treats as compressed
# audio that whisper-server cannot decode directly (see docstring).
_COMPRESSED_SUFFIXES = (".m4a", ".mp4", ".aac")
_COMPRESSED_TYPES = ("audio/mp4", "audio/aac", "audio/x-m4a")

DEFAULT_PROMPT = ""


# Output corrections (added 2026-11-18): recurring misrecognitions of
# the user's own vocabulary, fixed deterministically after transcription
# (the server-side analogue of a custom-words list). Narrow,
# context-bound pairs only. The public build ships with an empty list —
# add your own (wrong, right) pairs here.
_TEXT_CORRECTIONS = (
)


def apply_text_corrections(text):
    for wrong, right in _TEXT_CORRECTIONS:
        if wrong in text:
            log("text correction: %r -> %r" % (wrong, right))
            text = text.replace(wrong, right)
    return text

# --- Row 157: Server-shared custom word list (corrections + hint_words) ---
CUSTOM_WORDS_PATH = os.environ.get(
    "MALGEUL_CUSTOM_WORDS_PATH",
    os.path.join(os.path.expanduser("~"), "whisper_probe", "custom_words.json"),
)
MAX_WORDS_BODY_BYTES = 65536
MAX_CUSTOM_CORRECTIONS = 500
MAX_CUSTOM_HINT_WORDS = 500
MAX_CUSTOM_WORD_LEN = 200

_custom_words_lock = threading.RLock()
_custom_words_cache = {
    "path": None,
    "mtime_ns": None,
    "size": None,
    "data": {"corrections": [], "hint_words": [], "updated_at": ""},
}


def _now_iso_utc():
    return time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime())


def _empty_custom_words():
    return {"corrections": [], "hint_words": [], "updated_at": ""}


def _has_control_chars(s):
    return any(ord(ch) < 32 or ord(ch) == 127 for ch in s)


def _validate_word_str(value, field_name):
    if not isinstance(value, str):
        raise ValueError("%s must be a string" % field_name)
    cleaned = value.strip()
    if not cleaned:
        raise ValueError("%s must not be empty" % field_name)
    if len(cleaned) > MAX_CUSTOM_WORD_LEN:
        raise ValueError("%s exceeds max length (%d)" % (field_name, MAX_CUSTOM_WORD_LEN))
    if _has_control_chars(cleaned):
        raise ValueError("%s must not contain control characters" % field_name)
    return cleaned


def _normalize_custom_words_data(raw):
    if not isinstance(raw, dict):
        return _empty_custom_words()
    corrections = []
    seen_from = set()
    raw_corr = raw.get("corrections", [])
    if isinstance(raw_corr, list):
        for item in raw_corr:
            if not isinstance(item, dict):
                continue
            try:
                src_phrase = _validate_word_str(item.get("from"), "from")
                dst_phrase = _validate_word_str(item.get("to"), "to")
            except ValueError:
                continue
            if src_phrase in seen_from:
                continue
            seen_from.add(src_phrase)
            corrections.append({"from": src_phrase, "to": dst_phrase})
            if len(corrections) >= MAX_CUSTOM_CORRECTIONS:
                break
    hint_words = []
    seen_hints = set()
    raw_hints = raw.get("hint_words", [])
    if isinstance(raw_hints, list):
        for item in raw_hints:
            try:
                word = _validate_word_str(item, "hint_word")
            except ValueError:
                continue
            if word in seen_hints:
                continue
            seen_hints.add(word)
            hint_words.append(word)
            if len(hint_words) >= MAX_CUSTOM_HINT_WORDS:
                break
    updated_at = raw.get("updated_at", "")
    if not isinstance(updated_at, str):
        updated_at = ""
    return {
        "corrections": corrections,
        "hint_words": hint_words,
        "updated_at": updated_at,
    }


def load_custom_words(force_reload=False):
    """Load the shared custom word list from disk (thread-safe, mtime-cached)."""
    path = CUSTOM_WORDS_PATH
    with _custom_words_lock:
        try:
            st = os.stat(path)
            mtime_ns = st.st_mtime_ns
            size = st.st_size
        except OSError:
            empty = _empty_custom_words()
            _custom_words_cache.update({
                "path": path,
                "mtime_ns": None,
                "size": None,
                "data": empty,
            })
            return {"corrections": [], "hint_words": [], "updated_at": ""}

        if (not force_reload
                and _custom_words_cache["path"] == path
                and _custom_words_cache["mtime_ns"] == mtime_ns
                and _custom_words_cache["size"] == size):
            cached = _custom_words_cache["data"]
            return {
                "corrections": [dict(c) for c in cached["corrections"]],
                "hint_words": list(cached["hint_words"]),
                "updated_at": cached["updated_at"],
            }

        try:
            with open(path, "r", encoding="utf-8") as f:
                raw = json.load(f)
            data = _normalize_custom_words_data(raw)
        except Exception as e:
            log("custom words load error (%s): %s" % (path, e))
            data = _empty_custom_words()

        _custom_words_cache.update({
            "path": path,
            "mtime_ns": mtime_ns,
            "size": size,
            "data": data,
        })
        return {
            "corrections": [dict(c) for c in data["corrections"]],
            "hint_words": list(data["hint_words"]),
            "updated_at": data["updated_at"],
        }


def save_custom_words(data):
    """Persist custom word list atomically via temp file + os.replace."""
    path = CUSTOM_WORDS_PATH
    normalized = _normalize_custom_words_data(data)
    normalized["updated_at"] = _now_iso_utc()
    parent_dir = os.path.dirname(os.path.abspath(path))
    tmp_path = None
    with _custom_words_lock:
        os.makedirs(parent_dir, exist_ok=True)
        payload = json.dumps(normalized, ensure_ascii=False, indent=2) + "\n"
        try:
            fd, tmp_path = tempfile.mkstemp(
                prefix=".custom_words_", suffix=".tmp", dir=parent_dir
            )
            with os.fdopen(fd, "w", encoding="utf-8") as f:
                f.write(payload)
                f.flush()
                os.fsync(f.fileno())
            os.replace(tmp_path, path)
            tmp_path = None
            st = os.stat(path)
            _custom_words_cache.update({
                "path": path,
                "mtime_ns": st.st_mtime_ns,
                "size": st.st_size,
                "data": normalized,
            })
        finally:
            if tmp_path is not None:
                try:
                    os.unlink(tmp_path)
                except OSError:
                    pass
    return {
        "corrections": [dict(c) for c in normalized["corrections"]],
        "hint_words": list(normalized["hint_words"]),
        "updated_at": normalized["updated_at"],
    }


def upsert_custom_words(payload):
    """Validate and upsert correction pair(s) and/or hint word(s)."""
    if not isinstance(payload, dict):
        raise ValueError("JSON body must be an object")

    corr_updates = []
    hint_updates = []
    matched_any = False

    if "from" in payload or "to" in payload:
        matched_any = True
        src_phrase = _validate_word_str(payload.get("from"), "from")
        dst_phrase = _validate_word_str(payload.get("to"), "to")
        corr_updates.append((src_phrase, dst_phrase))

    if "correction" in payload:
        matched_any = True
        item = payload["correction"]
        if not isinstance(item, dict):
            raise ValueError("correction must be an object with 'from' and 'to'")
        src_phrase = _validate_word_str(item.get("from"), "from")
        dst_phrase = _validate_word_str(item.get("to"), "to")
        corr_updates.append((src_phrase, dst_phrase))

    if "corrections" in payload:
        matched_any = True
        items = payload["corrections"]
        if not isinstance(items, list):
            raise ValueError("corrections must be a list")
        if len(items) > MAX_CUSTOM_CORRECTIONS:
            raise ValueError("too many corrections in request (max %d)" % MAX_CUSTOM_CORRECTIONS)
        for item in items:
            if not isinstance(item, dict):
                raise ValueError("each correction must be an object with 'from' and 'to'")
            src_phrase = _validate_word_str(item.get("from"), "from")
            dst_phrase = _validate_word_str(item.get("to"), "to")
            corr_updates.append((src_phrase, dst_phrase))

    if "hint_word" in payload:
        matched_any = True
        hint_updates.append(_validate_word_str(payload["hint_word"], "hint_word"))

    if "hint_words" in payload:
        matched_any = True
        items = payload["hint_words"]
        if not isinstance(items, list):
            raise ValueError("hint_words must be a list")
        if len(items) > MAX_CUSTOM_HINT_WORDS:
            raise ValueError("too many hint_words in request (max %d)" % MAX_CUSTOM_HINT_WORDS)
        for item in items:
            hint_updates.append(_validate_word_str(item, "hint_word"))

    if not matched_any:
        raise ValueError("provide 'from'/'to', 'correction', 'corrections', 'hint_word', or 'hint_words'")

    with _custom_words_lock:
        current = load_custom_words()
        corr_map = {}
        corr_order = []
        for c in current["corrections"]:
            corr_map[c["from"]] = c["to"]
            corr_order.append(c["from"])

        for src_phrase, dst_phrase in corr_updates:
            if src_phrase not in corr_map:
                if len(corr_order) >= MAX_CUSTOM_CORRECTIONS:
                    raise ValueError("corrections limit reached (%d)" % MAX_CUSTOM_CORRECTIONS)
                corr_order.append(src_phrase)
            corr_map[src_phrase] = dst_phrase

        hint_list = list(current["hint_words"])
        hint_set = set(hint_list)
        for word in hint_updates:
            if word not in hint_set:
                if len(hint_list) >= MAX_CUSTOM_HINT_WORDS:
                    raise ValueError("hint_words limit reached (%d)" % MAX_CUSTOM_HINT_WORDS)
                hint_list.append(word)
                hint_set.add(word)

        updated = {
            "corrections": [{"from": k, "to": corr_map[k]} for k in corr_order],
            "hint_words": hint_list,
        }
        return save_custom_words(updated)


def delete_custom_word(src_phrase=None, hint_word=None):
    """Delete a correction pair by 'from' key and/or a hint word.

    Returns (updated_dict, removed_count).
    """
    if src_phrase is None and hint_word is None:
        raise ValueError("provide 'from' or 'hint_word' to delete")
    clean_from = _validate_word_str(src_phrase, "from") if src_phrase is not None else None
    clean_hint = _validate_word_str(hint_word, "hint_word") if hint_word is not None else None

    with _custom_words_lock:
        current = load_custom_words()
        removed = 0
        new_corrections = []
        for c in current["corrections"]:
            if clean_from is not None and c["from"] == clean_from:
                removed += 1
                continue
            new_corrections.append(c)
        new_hints = []
        for w in current["hint_words"]:
            if clean_hint is not None and w == clean_hint:
                removed += 1
                continue
            new_hints.append(w)
        if removed == 0:
            return current, 0
        updated = {
            "corrections": new_corrections,
            "hint_words": new_hints,
        }
        return save_custom_words(updated), removed


def apply_custom_corrections(text):
    """Apply server-shared exact phrase replacements from custom_words.json."""
    if not text:
        return text
    data = load_custom_words()
    for pair in data["corrections"]:
        wrong = pair["from"]
        right = pair["to"]
        if wrong in text:
            log("custom word correction: %r -> %r" % (wrong, right))
            text = text.replace(wrong, right)
    return text


def build_prompt_text():
    """Return DEFAULT_PROMPT enriched with any shared hint_words."""
    data = load_custom_words()
    hints = data.get("hint_words") or []
    if not hints:
        return DEFAULT_PROMPT
    return DEFAULT_PROMPT + " " + ", ".join(hints)



def inject_prompt(body, content_type):
    """Insert a "prompt" form field into a multipart body when none is present.

    whisper-server /inference accepts an initial "prompt" field; hinting the
    regular names and topics keeps the decoder from mangling proper nouns.
    A client-supplied prompt wins: the body is returned unchanged. Any parse
    problem also returns the body untouched, so the hint can never break a
    request.
    """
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
    prompt_text = build_prompt_text()
    part = (b"--" + boundary + b"\r\n"
            b"Content-Disposition: form-data; name=\"prompt\"\r\n\r\n"
            + prompt_text.encode("utf-8") + b"\r\n")
    log("prompt injected (%d chars)" % len(prompt_text))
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


# Language guard (added 2026-11-18): the user's dictation is only ever
# Korean or English, so a Whisper auto-detection landing on a third
# language is a misdetection (short mixed utterances get labelled
# Japanese or Chinese). whisper-server has no candidate-language
# restriction switch, so the wrapper re-transcribes once with the more
# plausible of ko/en forced when the first pass detects a third
# language. Korean/English detections pass through untouched.
ALLOWED_LANGUAGES = ("ko", "en")

# verbose_json responses carry the full language name, not the code.
_LANGUAGE_NAME_TO_CODE = {"korean": "ko", "english": "en"}


def _choose_forced_language(text, probs):
    """Pick ko or en for a forced re-transcription.

    The verbose_json response's language_probabilities map is the best
    evidence when it scores either candidate; otherwise fall back to
    the transcript-script heuristic.
    """
    if isinstance(probs, dict):
        try:
            ko_p = float(probs.get("ko", 0.0) or 0.0)
            en_p = float(probs.get("en", 0.0) or 0.0)
        except (TypeError, ValueError):
            ko_p = en_p = 0.0
        if ko_p > 0.0 or en_p > 0.0:
            return "ko" if ko_p >= en_p else "en"
    return _pick_fallback_language(text)


def _pick_fallback_language(text):
    """Choose ko or en for a forced re-transcription.

    Hangul in the (misdetected) transcript points to Korean speech,
    Latin letters to English; when neither appears, default to Korean,
    the user's primary dictation language.
    """
    hangul = sum(1 for ch in text if "\uac00" <= ch <= "\ud7a3")
    latin = sum(1 for ch in text if ch.isascii() and ch.isalpha())
    if latin > hangul:
        return "en"
    return "ko"


def _set_language_field(body, content_type, language):
    """Rebuild a multipart body with the "language" field set.

    Every existing part is carried over byte-for-byte (including the
    audio file part); an existing "language" text part is replaced,
    otherwise one is appended. Returns (body, content_type), or
    (None, None) when the body cannot be parsed — the caller then
    keeps the first transcription instead of failing the request.
    """
    parts = parse_multipart_parts(body, content_type)
    if not parts:
        return None, None
    boundary = "----WhisperWrapperBoundary7c1d9e52"
    out = bytearray()
    seen = False
    for part in parts:
        if part["name"] is None:
            continue
        out += b"--" + boundary.encode("ascii") + b"\r\n"
        if part["name"] == "language" and part["filename"] is None:
            seen = True
            out += b'Content-Disposition: form-data; name="language"\r\n\r\n'
            out += language.encode("ascii") + b"\r\n"
        elif part["filename"] is not None:
            out += ('Content-Disposition: form-data; name="%s"; filename="%s"\r\n'
                    % (part["name"], part["filename"])).encode("utf-8")
            if part["content_type"]:
                out += ("Content-Type: %s\r\n" % part["content_type"]).encode("utf-8")
            out += b"\r\n" + part["content"] + b"\r\n"
        else:
            out += ('Content-Disposition: form-data; name="%s"\r\n\r\n'
                    % part["name"]).encode("utf-8")
            out += part["content"] + b"\r\n"
    if not seen:
        out += b"--" + boundary.encode("ascii") + b"\r\n"
        out += b'Content-Disposition: form-data; name="language"\r\n\r\n'
        out += language.encode("ascii") + b"\r\n"
    out += b"--" + boundary.encode("ascii") + b"--\r\n"
    return bytes(out), "multipart/form-data; boundary=" + boundary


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


# --- Row 152 (v1.1): Conservative server-side silence & hallucination guard ---
SILENCE_MIN_DURATION_S = float(os.environ.get("MALGEUL_MIN_AUDIO_SEC", "0.35"))
SILENCE_MAX_PEAK = float(os.environ.get("MALGEUL_SILENCE_MAX_PEAK", "0.01"))
SILENCE_MAX_RMS_DBFS = float(os.environ.get("MALGEUL_SILENCE_MAX_RMS_DBFS", "-54.0"))
NO_SPEECH_PROB_THRESHOLD = float(os.environ.get("MALGEUL_NO_SPEECH_PROB_THRESHOLD", "0.85"))
NO_SPEECH_MAX_LOGPROB = float(os.environ.get("MALGEUL_NO_SPEECH_MAX_LOGPROB", "-0.5"))
LOW_ENERGY_HALLUCINATION_RMS_DBFS = -46.0
LOW_ENERGY_HALLUCINATION_PEAK = 0.04
KNOWN_SILENCE_HALLUCINATIONS = {
    "감사합니다",
    "감사합니다.",
    "시청해 주셔서 감사합니다",
    "시청해 주셔서 감사합니다.",
    "이 시각 세계였습니다",
    "이 시각 세계였습니다.",
    "thank you for watching",
    "thank you for watching.",
    "thanks for watching",
    "thanks for watching.",
}


def analyze_wav_silence(wav_bytes):
    """Analyze 16-bit PCM WAV bytes for digital silence or very short taps.

    Fails open (checked=False, is_silent=False) on non-WAV or unsupported formats.
    """
    import io
    import math
    import struct
    import wave

    if not wav_bytes or len(wav_bytes) < 44 or wav_bytes[:4] != b"RIFF":
        return {"checked": False, "is_silent": False, "reason": "not_wav",
                "duration_s": 0.0, "rms_dbfs": 0.0, "peak": 1.0}
    try:
        with wave.open(io.BytesIO(wav_bytes), "rb") as wf:
            n_channels = wf.getnchannels()
            sampwidth = wf.getsampwidth()
            framerate = wf.getframerate()
            n_frames = wf.getnframes()
            if sampwidth != 2 or n_channels < 1 or framerate <= 0:
                return {"checked": False, "is_silent": False, "reason": "unsupported_pcm",
                        "duration_s": 0.0, "rms_dbfs": 0.0, "peak": 1.0}
            duration_s = float(n_frames) / float(framerate)
            raw = wf.readframes(n_frames)
    except Exception:
        return {"checked": False, "is_silent": False, "reason": "decode_error",
                "duration_s": 0.0, "rms_dbfs": 0.0, "peak": 1.0}

    sample_count = len(raw) // 2
    if sample_count <= 0:
        return {"checked": True, "is_silent": True, "reason": "empty",
                "duration_s": 0.0, "rms_dbfs": -100.0, "peak": 0.0}

    samples = struct.unpack("<%dh" % sample_count, raw[:sample_count * 2])
    sum_sq = 0.0
    max_abs = 0
    for s in samples:
        v = s / 32768.0
        sum_sq += v * v
        a = -s if s < 0 else s
        if a > max_abs:
            max_abs = a
    peak = max_abs / 32768.0
    rms = math.sqrt(sum_sq / float(sample_count))
    rms_dbfs = max(-100.0, 20.0 * math.log10(rms)) if rms > 1e-10 else -100.0

    if duration_s < SILENCE_MIN_DURATION_S:
        return {"checked": True, "is_silent": True, "reason": "too_short",
                "duration_s": duration_s, "rms_dbfs": rms_dbfs, "peak": peak}
    if peak < SILENCE_MAX_PEAK and rms_dbfs < SILENCE_MAX_RMS_DBFS:
        return {"checked": True, "is_silent": True, "reason": "digital_silence",
                "duration_s": duration_s, "rms_dbfs": rms_dbfs, "peak": peak}
    return {"checked": True, "is_silent": False, "reason": "ok",
            "duration_s": duration_s, "rms_dbfs": rms_dbfs, "peak": peak}


def extract_uploaded_audio_bytes(body, content_type):
    """Extract the uploaded 'file' part bytes from a multipart body."""
    parts = parse_multipart_parts(body, content_type)
    if not parts:
        return None
    for part in parts:
        if part.get("name") == "file":
            return part.get("content")
    return None


def _extract_upstream_metrics(parsed):
    """Extract (no_speech_prob, avg_logprob) from Whisper/STT JSON if present."""
    if not isinstance(parsed, dict):
        return None, None
    no_speech_prob = parsed.get("no_speech_prob")
    avg_logprob = parsed.get("avg_logprob")
    segments = parsed.get("segments")
    if isinstance(segments, list) and segments:
        if no_speech_prob is None:
            ns_vals = [float(s["no_speech_prob"]) for s in segments
                       if isinstance(s, dict) and isinstance(s.get("no_speech_prob"), (int, float))]
            if ns_vals:
                no_speech_prob = sum(ns_vals) / len(ns_vals)
        if avg_logprob is None:
            lp_vals = [float(s["avg_logprob"]) for s in segments
                       if isinstance(s, dict) and isinstance(s.get("avg_logprob"), (int, float))]
            if lp_vals:
                avg_logprob = sum(lp_vals) / len(lp_vals)
    if no_speech_prob is not None:
        try:
            no_speech_prob = max(0.0, min(1.0, float(no_speech_prob)))
        except (TypeError, ValueError):
            no_speech_prob = None
    if avg_logprob is not None:
        try:
            avg_logprob = float(avg_logprob)
        except (TypeError, ValueError):
            avg_logprob = None
    return no_speech_prob, avg_logprob


def evaluate_upstream_transcript(parsed, audio_stats=None):
    """Return response dict fields (status, text, no_speech_prob?, reason?)."""
    text = str(parsed.get("text", "")).strip() if isinstance(parsed, dict) else ""
    no_speech_prob, avg_logprob = _extract_upstream_metrics(parsed)

    # 1) High no_speech_prob with low (or absent) avg_logprob
    if no_speech_prob is not None and no_speech_prob >= NO_SPEECH_PROB_THRESHOLD:
        if avg_logprob is None or avg_logprob < NO_SPEECH_MAX_LOGPROB:
            return {
                "status": "no_speech",
                "text": "",
                "no_speech_prob": round(no_speech_prob, 4),
                "reason": "high_no_speech_prob",
            }

    # 2) Minimal safety net for known silence hallucinations ONLY on very low energy
    if audio_stats and audio_stats.get("checked") and text:
        normalized = " ".join(text.lower().split())
        if (normalized in KNOWN_SILENCE_HALLUCINATIONS
                and audio_stats["rms_dbfs"] < LOW_ENERGY_HALLUCINATION_RMS_DBFS
                and audio_stats["peak"] < LOW_ENERGY_HALLUCINATION_PEAK):
            return {
                "status": "no_speech",
                "text": "",
                "no_speech_prob": round(max(no_speech_prob or 0.0, 0.95), 4),
                "reason": "low_energy_hallucination",
            }

    # 3) Empty transcript
    if not text:
        result = {"status": "no_speech", "text": "", "reason": "empty_text"}
        if no_speech_prob is not None:
            result["no_speech_prob"] = round(no_speech_prob, 4)
        return result

    result = {"status": "success", "text": text}
    if no_speech_prob is not None:
        result["no_speech_prob"] = round(no_speech_prob, 4)
    return result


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
TURBO_LABEL = "com.sulhee.whisper-server"
TURBO_PLIST = os.path.join(os.path.expanduser("~"), "Library", "LaunchAgents", "com.sulhee.whisper-server.plist")
REGULAR_PLIST = os.path.join(os.path.expanduser("~"), "Library", "LaunchAgents", "com.sulhee.whisper-server-regular.plist")
HEAL_COOLDOWN_SECONDS = 60
HEAL_READY_TIMEOUT = 30  # seconds to wait for a restarted server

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
    server_version = "WhisperWrapper/1.0"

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

    def _read_json_body(self, max_bytes=MAX_WORDS_BODY_BYTES):
        raw_len = self.headers.get("Content-Length")
        if raw_len is None:
            self._error(400, "missing Content-Length")
            return None
        try:
            length = int(raw_len)
        except ValueError:
            self._error(400, "invalid Content-Length")
            return None
        if length < 0:
            self._error(400, "invalid Content-Length")
            return None
        if length > max_bytes:
            self._error(413, "request body too large (max %d bytes)" % max_bytes)
            return None
        raw = self.rfile.read(length)
        if not raw:
            self._error(400, "empty JSON body")
            return None
        try:
            return json.loads(raw.decode("utf-8"))
        except Exception as e:
            self._error(400, "invalid JSON: %s" % e)
            return None

    def _handle_words_post(self):
        payload = self._read_json_body()
        if payload is None:
            return
        try:
            updated = upsert_custom_words(payload)
        except ValueError as e:
            self._error(400, str(e))
            return
        self._send_json(200, updated)

    def _handle_words_delete(self):
        query_str = self.path.split("?", 1)[1] if "?" in self.path else ""
        params = urllib.parse.parse_qs(query_str)
        src_phrase = params.get("from", [None])[0]
        hint_word = params.get("hint_word", [None])[0]
        if src_phrase is None and hint_word is None:
            raw_len = self.headers.get("Content-Length")
            if raw_len is not None:
                payload = self._read_json_body()
                if payload is None:
                    return
                if not isinstance(payload, dict):
                    self._error(400, "JSON body must be an object")
                    return
                src_phrase = payload.get("from")
                hint_word = payload.get("hint_word")
        try:
            updated, removed = delete_custom_word(src_phrase=src_phrase, hint_word=hint_word)
        except ValueError as e:
            self._error(400, str(e))
            return
        if removed == 0:
            self._error(404, "word entry not found")
            return
        self._send_json(200, updated)

    def do_DELETE(self):
        path = self.path.split("?", 1)[0]
        if path == "/api/v1/words":
            self._handle_words_delete()
            return
        self._error(404, "not found: " + path)

    def do_POST(self):
        path = self.path.split("?", 1)[0]
        if path == "/api/v1/words":
            self._handle_words_post()
            return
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
        if _extract_boundary(content_type) is None:
            self._error(400, "missing multipart boundary")
            return
        body = inject_prompt(body, content_type)
        upstream, model_value = pick_upstream(body, content_type)
        log("model=%r -> upstream %s" % (model_value, upstream))
        body, content_type, prep_error = prepare_upstream_body(body, content_type)
        if prep_error:
            self._error(502, prep_error)
            return
        audio_bytes = extract_uploaded_audio_bytes(body, content_type)
        audio_stats = analyze_wav_silence(audio_bytes) if audio_bytes is not None else None
        if audio_stats and audio_stats["is_silent"]:
            log("silence_skipped dur=%.2f rms=%.1f peak=%.4f reason=%s" % (
                audio_stats["duration_s"], audio_stats["rms_dbfs"],
                audio_stats["peak"], audio_stats["reason"]))
            self._send_json(200, {
                "status": "no_speech",
                "text": "",
                "no_speech_prob": 1.0,
                "reason": audio_stats["reason"],
                "processing_time_ms": 0,
            })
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
        final_parsed = parsed
        detected = str(parsed.get("language", "")).strip().lower()
        if not detected:
            log("language guard: upstream response carried no language field")
        elif detected not in ALLOWED_LANGUAGES:
            fallback = _pick_fallback_language(text)
            log("language guard: detected %r outside ko/en; forcing %r and re-transcribing"
                % (detected, fallback))
            forced_body, forced_type = _set_language_field(body, content_type, fallback)
            if forced_body is not None:
                ok2, data2 = _fetch_upstream(upstream, forced_body, forced_type)
                if ok2:
                    try:
                        parsed2 = json.loads(data2.decode("utf-8"))
                        final_parsed = parsed2
                        text = str(parsed2.get("text", "")).strip()
                        log("language guard: re-transcription ok (language now %r)"
                            % str(parsed2.get("language", "")).strip().lower())
                    except Exception as e:
                        log("language guard: bad re-transcription response: %s" % e)
                else:
                    log("language guard: re-transcription failed (%s); keeping first result" % data2)
        text = apply_text_corrections(text)
        text = apply_custom_corrections(text)
        final_eval_input = dict(final_parsed) if isinstance(final_parsed, dict) else {}
        final_eval_input["text"] = text
        outcome = evaluate_upstream_transcript(final_eval_input, audio_stats=audio_stats)
        if outcome["status"] == "no_speech":
            log("no_speech_suppressed reason=%s prob=%s" % (
                outcome.get("reason", "unknown"),
                outcome.get("no_speech_prob", "n/a")))
        if is_regular:
            _note_regular_use()
        if is_cohere:
            _note_cohere_use()
        _note_selected_family(
            "cohere" if is_cohere else "regular" if is_regular else "turbo")
        payload = dict(outcome)
        payload["processing_time_ms"] = elapsed_ms
        self._send_json(200, payload)

    def do_GET(self):
        path = self.path.split("?", 1)[0]
        if path == "/api/v1/health":
            # Health probe (added 2026-12-17): the phone app's
            # connection test GETs this path; without it the test
            # reported a healthy server as unreachable.
            self._send_json(200, {"status": "ok"})
            return
        if path == "/api/v1/words":
            self._send_json(200, load_custom_words())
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
