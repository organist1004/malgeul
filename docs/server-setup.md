# Malgeul server setup

Malgeul's phone app does not transcribe by itself. Your voice is sent to a
transcription server on your own Mac, and this guide sets that server up.

## Before you start — two things that decide whether this works for you

1. **The server is macOS-only.** Windows and Linux are not supported yet.
   If you do not have a Mac, Malgeul will not work for you today.
2. **The Mac must stay on.** Dictation only works while the server computer
   is awake. If it sleeps, transcription fails. Plan to keep it awake during
   the hours you dictate (System Settings → Energy / Battery → prevent
   automatic sleeping while plugged in).

## What you need

- A Mac (Apple Silicon recommended for speed)
- An Android phone with Malgeul installed
- A [Tailscale](https://tailscale.com) account — free for personal use

## Step 1. Connect both devices with Tailscale

1. Install Tailscale on the Mac and sign in.
2. Install Tailscale on the phone and sign in **with the same account**.
3. Confirm both devices show as connected in the Tailscale app.

This step is yours to do — nobody can join your devices to your account for you.

## Step 2. Run the server install script

The server runs whisper.cpp's `whisper-server` behind a small routing wrapper
that the app talks to. You do not install these pieces by hand — one install
script does everything:

1. Download the server install script (`install_malgeul_server.sh`) from the
   [Malgeul releases page](https://github.com/organist1004/malgeul/releases).
2. Open Terminal, go to the folder you downloaded it to, and run:
   `bash install_malgeul_server.sh`
3. The script checks the prerequisites first — Tailscale before anything is
   installed, so a missing prerequisite stops it early. If Homebrew is
   missing it offers to install it for you (Homebrew's own installer may ask
   for your Mac password; its "Next steps" PATH notes can be ignored, the
   script finds Homebrew itself). It then asks you to pick a model, checks
   the disk has room, installs the transcription engine or runtime first,
   downloads the model and verifies it (size and SHA-256), installs the
   wrapper, and registers everything to start automatically at login.
4. At the end the script tests itself — a health check plus a real
   transcription test — and only then prints your server address with a QR
   code. If anything fails, it stops and tells you what failed and which log
   file to check.

> **Note:** The app lets you choose a transcription model, but only the model
> you select and download during server installation will work.

Pick one model to start. Turbo (`large-v3-turbo`) is the recommended default:
fast, and accurate enough for everyday dictation. The full `large-v3` model is
slower and slightly more accurate. Cohere Transcribe 2.0 can also be picked
during installation: instead of whisper-server it runs on a dedicated Python
environment (torch + transformers, plus the soundfile/soxr audio libraries)
that the script sets up for it. Have about 9 GB of disk free before starting
that option (a ~4.3 GB model, ~2–3 GB of Python packages, and room to
download them); the script checks first and stops early if there is not
enough, not counting anything it already downloaded on an earlier run. One caveat with Cohere: the first dictation after installation —
and again after each Mac reboot — can take about 45 seconds while the model
loads, and the app may report that one as failed. The recording is kept in
the app's history, so just transcribe it again; after the first success the
model stays loaded for as long as it remains the selected model, and
dictation is fast from then on.

## Step 3. Enter the server address in the app

1. The install script prints the exact address to enter when it finishes —
   the full address ending in `/api/v1/transcribe`, shown with a QR code.
   If you ever need it again, it is built from your Mac's Tailscale address
   in the Tailscale app (`100.x.x.x`) or its MagicDNS name
   (`your-mac.tail-xxxx.ts.net`). The MagicDNS name is recommended: it stays
   the same even if the IP changes.
2. In Malgeul's settings, enter the address: your Mac's Tailscale IP
   (`100.x.x.x`) or MagicDNS name (`your-mac.tail-xxxx.ts.net`). The app
   accepts a bare host, `host:port`, `http://host:8000`, or the full URL
   printed by the install script ending in `/api/v1/transcribe`. If you
   omit http:// or the port on HTTP, Malgeul automatically uses http://
   and port 8000 (and strips `/api/v1/transcribe`, `/api/v1/health`,
   `/api/v1`, or `/api`). Only Tailscale addresses (`100.64.0.0/10` or
   `*.ts.net`) are accepted by default. Port **8000** is the wrapper your
   phone talks to. (Ports 8001/8002 are the transcription engines inside
   the Mac; the phone cannot reach them.)
3. Use the connection test in settings to confirm the phone can reach the
   server.

## Step 4. First dictation

1. Grant Malgeul the microphone permission.
2. Enable the Malgeul accessibility service
   (Settings → Accessibility → Malgeul). If Android shows a "restricted
   setting" block, open Malgeul's app info page, allow restricted settings
   from its menu, then enable the service again.
3. Tap into any text field. Tap the floating microphone button once to
   start recording, say a sentence, then tap it again to stop and send.
   The text should appear in the field.

## Troubleshooting (action → situation → what to do)

- **The install script stopped with an error** → the message names the step
  that failed and the log to check (`~/Library/Logs/malgeul-wrapper.log` for
  the wrapper, `~/Library/Logs/malgeul-whisper-server.log` for the engine).
  Running the script again is safe: finished steps are skipped and an
  interrupted model download resumes.
- **You record a sentence, but transcription times out** → the server
  is unreachable. Check, in order: Mac awake → Tailscale connected on both
  devices, same account → address in the app matches the Mac's current
  Tailscale address.
- **You turn on the quick-settings tile, but the floating button does not
  appear and Malgeul's settings screen opens instead** → the accessibility
  service has been turned off (this can happen on its own). Check
  Settings → Accessibility → Malgeul and turn it back on.
- **Names come out spelled wrong** → add them to your word hints in Malgeul's
  settings. Hints are sent with each transcription request.
- **Transcription is slow** → you are probably on the full `large-v3` model,
  or the Mac is busy. Turbo is the faster default.

## Sending a log

If it still does not work, send a log so the problem can be checked. There
are two ways:

1. **Telegram log bot (fastest)** — open
   [@sulhee_log_bot](https://t.me/sulhee_log_bot), tap **Start**, then share
   the log from the app (History tab → Send log). Logs sent this way reach
   the developer directly, so they can be checked quickly.
2. **GitHub Issues** — you can also open an issue at
   [github.com/organist1004/malgeul/issues](https://github.com/organist1004/malgeul/issues)
   and attach the log there.
