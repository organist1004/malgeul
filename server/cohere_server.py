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
